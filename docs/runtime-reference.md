# Runtime reference

Error codes, operation identity, deadlines, and recovery for hosts embedding Pizco.

## Error codes

Stable, model-facing codes produced by the runtime itself (tools may define their own additional
codes on their `ToolFailure.Failure` (raised by tools) / `ToolOutcome.Failure` (persisted in the
transcript)).

### `es.wiyarmir.pizco.ErrorCodes` — action rejections (`Message.ToolResult` failures)

| Constant | Value | Meaning |
| --- | --- | --- |
| `TOOL_NOT_AVAILABLE` | `tool_not_available` | The named tool is not registered, or not in the current turn's allowed set. |
| `SCHEMA_INVALID` | `schema_invalid` | Arguments failed wire/schema validation (`SchemaValidator`). |
| `DECODE_FAILED` | `decode_failed` | Arguments passed schema validation but failed typed deserialization. |
| `INVALID_ARGUMENTS` | `invalid_arguments` | Arguments decoded but failed `Tool.validate`. |
| `DENIED` | `denied` | `ExecutionPolicy.decide` returned `Deny`, or a confirmation's TTL expired before it was resolved. |
| `DENIED_BY_USER` | `denied_by_user` | A pending confirmation was rejected by the host/user. |
| `ARGUMENTS_TOO_LARGE` | `arguments_too_large` | Encoded arguments exceeded `Budgets.maxArgumentBytes`. |
| `RESULT_TOO_LARGE` | `result_too_large` | Encoded tool result exceeded `Budgets.maxToolResultBytes` — the WRITE tool's side effect still committed (see [Operation identity and replay safety](#operation-identity-and-replay-safety) below). |
| `TOOL_ERROR` | `tool_error` | A READ tool raised `ToolFailure.Failure(tool_error)` or threw during execution, or the host resolved a `RecoveryRequired` run with `recover(DidNotHappen(...))`. |
| `UNRESOLVED_WRITE` | `unresolved_write` | A WRITE action was rejected because a previous attempt at the same operation has an unresolved outcome (`Started`/`Uncertain`) that a host has not yet reconciled; zero tool invocations. See [Reconciling unresolved writes](#reconciling-unresolved-writes). |
| `INTERRUPTED` | `interrupted` | The runtime interrupted this action (cancellation, deadline, host failure or reopen) before it produced a result; the model may retry (`RetryHint.LATER`). |

A model response with more than one action, or any other protocol-invalid output, is not a
rejected action / `Message.ToolResult` at all — it is a *repair* (the model is regenerated with a `repairHint`, and
nothing is persisted). If repairs keep recurring, `Budgets.maxRepairs` is exhausted and the run
ends as `RunResult.Exhausted(BudgetLimit.REPAIRS)`, not a `Failure`/`Failed` code.

### `es.wiyarmir.pizco.runtime.FailureCodes` — run-level `RunResult.Failed` codes

| Constant | Value | Meaning |
| --- | --- | --- |
| `MODEL_ERROR` | `model_error` | The adapter emitted `ModelEvent.Failed` or its flow threw. |
| `ADAPTER_UNSUPPORTED` | `adapter_unsupported` | The adapter's declared capabilities don't meet what the run requires. |
| `STORE_CONFLICT` | `store_conflict` | A concurrent writer won a compare-and-set race against the session store. |
| `STORE_ERROR` | `store_error` | The session store failed unexpectedly (not a version/format issue). |
| `STORE_INCOMPATIBLE_FORMAT` | `store_incompatible_format` | The store holds a session encoded with a `formatVersion` this build doesn't understand (`StoreFailure.IncompatibleFormat`). `Session.open()` returns `Left(StoreFailure.IncompatibleFormat)` for the same condition. |
| `INVALID_RESUME` | `invalid_resume` | `send()` was called on a paused session; or `resume()`/`recover()` found no matching pending action, or was called with a decision/`actionKey` that does not target the pending action; or the Approve path's revalidation (tool version, schema, decode) failed. A tampered/stale `resume()`/`recover()` call (no pending action found, or it doesn't match the recorded one) fails closed and leaves the session paused; the Approve-path revalidation failures instead end the run and clear `activeRun`, same as any other `Failed`. |
| `RECOVERY_ABORTED` | `recovery_aborted` | The host resolved a `RecoveryRequired` run with `RecoveryResolution.Abort`. |
| `HOST_ERROR` | `host_error` | A host-supplied callback (`ExecutionPolicy`, `ContextSelector`, `EventSink`, ...) threw an unexpected non-fatal `Throwable`. If the run was still active, it is folded best-effort into session history the same as any other terminal `Failed`; if the run had already paused (`AwaitingConfirmation`/`RecoveryRequired`), the pause is preserved and `resume()`/`recover()` still work. Per Arrow's non-fatal semantics, only `CancellationException`, `InterruptedException`, `LinkageError`, and JVM `VirtualMachineError`s (`OutOfMemoryError`, `StackOverflowError`, ...) — and, on the JVM, `ThreadDeath` — propagate unchanged instead of becoming `host_error`; every other throwable is caught here. |
| `UNSUPPORTED_INPUT` | `unsupported_input` | The adapter takes no images (`ModelCapabilities.imageInput == null`), or an image's media type is outside the effective set. See [Images](#images). |
| `IMAGE_LIMIT_EXCEEDED` | `image_limit_exceeded` | A declared image size or an image count is beyond an effective limit, which is checked before any read, or the bytes read run past the effective per-image limit. |
| `IMAGE_DIGEST_MISMATCH` | `image_digest_mismatch` | An image's length or SHA-256 differs from its `ImageRef`, within the size limit. |
| `IMAGE_UNAVAILABLE` | `image_unavailable` | No `ImageSource` is configured, the source no longer has the image, `open`/`read`/`close` failed with a non-cancellation throwable, or the reader broke its contract. |

### Action record status codes

`FailureCodes.CONFIRMATION_EXPIRED` is not a `RunResult.Failed` code: it is used as the `code` on
an `ActionStatus.Rejected` action record when a pending confirmation's TTL elapses before it is
resolved. That rejection feeds the model a `Message.ToolResult` `Failure(ErrorCodes.DENIED,
"confirmation expired", RetryHint.LATER)`, and the loop continues — the run does not stop.
Rejecting a resumed confirmation via policy re-check (`policy.decide` returning `Deny` on
`Approve`) similarly records `ActionStatus.Rejected(ErrorCodes.DENIED, ...)` and feeds back
`Failure(ErrorCodes.DENIED, ..., RetryHint.NEVER)` without stopping the run.

## Error model

Tools report expected failures through `Raise<ToolFailure>`. Use `ToolFailure.Uncertain` when a
WRITE may have committed but its outcome cannot be verified. The runtime converts unexpected
non-fatal tool exceptions into a failure for READ tools or an uncertain outcome for WRITE tools;
coroutine cancellation propagates to the caller.

See [ADR 0003](decisions/0003-typed-errors-with-arrow.md) for the error-handling conventions
and implementation rationale.

## Operation identity and replay safety

A WRITE tool's idempotency key is `"$toolName@$toolVersion:" + key`, where `key` is
`Tool.operationKey(input)` when the tool supplies one, else the canonical arguments JSON. Model
call ids never participate in identity. A record is only reused for dedupe once it is `committed`
(the tool returned normally); an unresolved outcome (`Started`/`Uncertain`, e.g. left behind by a
crash, an abort, or a deadline mid-execution) is a **replay barrier**: a later request for the same
operation is rejected with `ErrorCodes.UNRESOLVED_WRITE` rather than either replaying the mutation
or running it again. See
[`docs/decisions/0004-operation-identity-and-replay-barriers.md`](decisions/0004-operation-identity-and-replay-barriers.md)
for the full identity rules and the dedupe/barrier decision table.

This idempotency key is separate from `ActionKey`, the runtime-owned durable identity every
`ActionRecord` carries so a host's approvals, recoveries and reconciliations address one
unambiguous record even across runs and provider call-id reuse. A host reads the key it needs to
act on off the pausing result — `RunResult.AwaitingConfirmation.pending.actionKey` for
`Approve`/`Reject`, `RunResult.RecoveryRequired.action.key` for `recover()` — never from the model's
own call id. See
[Durable action identity](decisions/0004-operation-identity-and-replay-barriers.md#durable-action-identity)
in ADR 0004.

## Deadlines

`Budgets.wallDeadline` bounds the whole run, not just the gaps between engine steps: every
suspending host boundary (model generation, `ExecutionPolicy`, `EventSink.emit`, tool execution, and
the image reads before each model request) is individually wrapped so a single hanging call cannot
hold the run lock past the deadline. A timeout during generation, policy, a sink, an image read, or
a READ tool ends the run as `RunResult.Exhausted(BudgetLimit.WALL_DEADLINE)`. A timeout **during a
WRITE tool's execution** does not: because the mutation may or may not have committed, it is treated
exactly like an uncertain tool failure — the action is recorded `Uncertain`, and the run becomes
`RunResult.RecoveryRequired`, requiring an explicit `recover()`/`reconcile()` before the barrier
lifts. `Budgets.cleanupDeadline` separately bounds every terminal or best-effort boundary that runs
after the run has already decided its outcome, so a hung store or sink cannot block your own
cancellation (or a terminal result) from completing: the best-effort cleanup persist
(`persistBestEffort`, used on cancellation and host failure), the terminal archive CAS in
`persistFinalOrFail`, and the two terminal `RunFinished` event emissions. Resolving that barrier —
`recover(Succeeded/DidNotHappen)` — is persisted under `cleanupDeadline` too, regardless of how much
wall budget remains: it is only *further* model/tool work that the wall deadline still governs. A
confirmation rejection on `resume()` (expiry, `Reject`, or a `Deny` from the resume-time policy
recheck) is persisted the same way, for the same reason.

## Reconciling unresolved writes

A WRITE left `Started`/`Uncertain` by a run that already finished — one your own `recover()` call
never got a chance to resolve, for example because the process restarted first — stays a replay
barrier in `SessionState.completedActions` until a host reconciles it, even with no active run:

```kotlin
session.reconcile(actionKey, RecoveryResolution.Succeeded(verifiedOutput))
// or: session.reconcile(actionKey, RecoveryResolution.DidNotHappen("verified: nothing committed"))
```

This returns `Either<ReconcileFailure, SessionSnapshot>` (`NotFound`, `NotUnresolved`, `Busy`, or
`Store`), rewrites only the one record whose durable `ActionKey` matches — never a lookalike record
that merely shares a provider call id — without touching the transcript, and unblocks any later
request for the same operation. Use `Session.recover(actionKey, resolution)` instead while the
owning run is still active or paused; `reconcile()` is for a barrier left behind after the run
itself is gone.

`SessionState.lastRun: RunSummary?` retains the outcome (`RunOutcome`, usage, failure code/message)
of the most recently finished run after `activeRun` is cleared, so a host can read what happened
without subscribing to events.

Both `recover()` and `reconcile()` durably record a resolution even when the run's wall budget is
already exhausted (R-46): a WRITE that timed out has, by definition, no remaining wall time left, so
resolving it must not depend on any being left.

## Images

A user message can hold images: `Session.send(parts)` takes ordered `UserPart.Text` and
`UserPart.Image(ImageRef(id, mediaType, byteCount, sha256))` parts. The transcript stores only
the reference. `byteCount` is the size of the compressed file and `sha256` its lowercase hex
SHA-256; core checks both against the bytes it reads. The design is in
[ADR 0014](decisions/0014-publication-and-image-input.md#image-input).

### The bounded reader

Core reads image bytes through `SessionConfig.imageSource`. With no source configured, any image
that passes validation fails `IMAGE_UNAVAILABLE`. The contract for the host:

- `ImageSource.open(id)` returns an `ImageReader`, or null when the host no longer has the image.
- Core decides the buffer and every read size. It allocates `byteCount + 1` bytes, and only after
  the declared size has passed the per-image limit. Each `read(buffer, offset, maxBytes)` asks for
  at most 65 536 bytes and never past the buffer.
- `read` copies 1 to `maxBytes` bytes into `buffer` at `offset`, and returns that count. At the end
  of the image it returns -1. It suspends until at least one byte is available and honours
  cancellation. Any other count breaks the contract and fails `IMAGE_UNAVAILABLE`.
- Core stops after `byteCount + 1` bytes, so an image longer than declared is never read to its
  end.
- Core calls `close()` exactly once, also after a failure or a cancellation. A `close()` that throws
  after a good read fails the image `IMAGE_UNAVAILABLE`.
- A failure of `open`, `read` or `close` with a non-cancellation throwable is `IMAGE_UNAVAILABLE`.
  Cancellation propagates unchanged.

The bytes go only into the transient `ModelRequest.images`, which is never persisted or logged.

### Limits and capability

`SessionConfig.imageLimits` (`ImageLimits`) holds core's limits. Its defaults are also its
ceilings, so a host can only lower them:

- media types `image/jpeg`, `image/png` and `image/webp`;
- 4 images per user message;
- 5 242 880 bytes per image;
- 8 images and 20 971 520 bytes per request.

Sizes are compressed file bytes before base64, and every occurrence of an image counts toward the
per-request limits. They bound images only, not text input or process memory.

An adapter states what it accepts in `ModelCapabilities.imageInput`. Null, the default, means it
takes no images. The effective limits are these:

- the two sets of media types, intersected;
- for each per-image and per-request limit, the smaller of core's and the adapter's value;
- the per-message count from core alone.

`OpenAiChatAdapter` reports `OpenAiChatConfig.imageInput`. It defaults to null, because the
endpoint cannot be asked whether the model has vision: declare what you know the model accepts.
`LlamaAdapter` takes no images.

### When images are checked

**At `send(parts)`, before any store access.** Core checks, in order:

1. the image capability and the media types (`UNSUPPORTED_INPUT`);
2. the per-message count, the per-request count, each declared size and the message's summed
   declared size (`IMAGE_LIMIT_EXCEEDED`);
3. the bytes of each image part, read once per occurrence with their length and SHA-256 checked.

A rejection returns `RunResult.Failed` under a fresh run id that is never persisted. It loads
nothing, writes nothing, emits no event and makes no model call. Only your cancellation of `send`
bounds these reads; the wall deadline does not, because no run exists yet. An empty `parts` list
throws `IllegalArgumentException`.

**Before every model request**, the first and every repair, in every turn. Core checks the images
in the selected context again under the current limits. Every occurrence counts toward the
per-request limits. Core then reads each distinct image again, with nothing cached. These reads
count against `Budgets.wallDeadline` (see [Deadlines](#deadlines)). A failure ends the run as
`RunResult.Failed` with one of the image codes before that request, and leaves the transcript as it
is. Images outside the selected context are neither read nor required.

### Retention and deletion belong to the host

Core never copies image bytes into a session, so the host decides how long each image lives.
**Restoring a transcript does not restore its images.** If the host deletes an image that a
retained message still refers to, every request whose context holds that message fails
`IMAGE_UNAVAILABLE` until the message leaves the context.

Image handling never discards history, and it never strips, rewrites or drops an image part. The
retention you configure is unchanged:

- `SessionConfig.maxTranscriptMessages` (default 200) trims the oldest unprotected groups;
- the `ContextSelector` (`TailContextSelector`, default 40 messages) bounds what each request sees.

The runtime does not keep all history forever.

### A context over the image limits

Each message is checked alone at send. Several accepted messages can still add up, in the
selected context, to more images or bytes than one request allows. When they do, every request
built from that context fails `IMAGE_LIMIT_EXCEEDED`. The default selector does not skip images
for you. A context holding an image the current adapter does not take fails `UNSUPPORTED_INPUT`
the same way.

Recovery is your choice of context. Pass a `ContextSelector` that keeps message and tool groups
intact and selects less, for example `TailContextSelector(maxMessages = 2)` as
`ImageHistoryTest.hostContextSelectionRecoversFromAnOverLimitContext` does. With the default finite
tail, the failure ends by itself once the offending messages leave the window.

### Session format 2

Sessions are stored in format 2 (`SESSION_FORMAT_VERSION`). Every write carries
`"formatVersion":2` explicitly, so a build that reads only format 1 refuses it as
`STORE_INCOMPATIBLE_FORMAT`.

A stored record **without** `formatVersion` is format 1, and that meaning is permanent. Format 1
migrates on read: each `{"type":"user","text":t}` becomes a one-part `content` list, with the text
carried over byte for byte. Any other version is `StoreFailure.IncompatibleFormat`.

Decode stored state only through `SessionStateCodec`, as every store in this repository does.
Decoding never writes: a migrated record is rewritten at the store's next compare-and-set.
