# Pizca — Implementation Guide

Status: proposed · Date: 2026-09-06.

Companion: [Product brief](product-brief.md).

This guide specifies a new standalone library in an independent repository. It has no dependency on any existing application repository; those applications may become consumers through published artifacts. No runtime has been implemented or selected dependencies tested. Module names and API shapes below are proposed contracts, not existing symbols.

## 1. Establish the boundary

Put orchestration, message types, tool contracts, policy, budgets, and session state in `commonMain`. Use Kotlin/JVM on Android and servers, Kotlin/Native on iOS, and Kotlin/JS for the first browser target. Compile and test all four from the first milestone, even though mobile examples receive the most attention.

Depend initially on Kotlin standard library, kotlinx.coroutines, and kotlinx.serialization. Keep HTTP clients, inference binaries, databases, UI frameworks, and platform lifecycle libraries outside core. Inject interfaces rather than adding `expect`/`actual` declarations for application services. Reserve platform implementations for facilities that actually vary by target.

Before scaffolding, select compatible Kotlin, Gradle, Android plugin, coroutine, serialization, and Xcode versions. Pin them in the build and CI. Verify platform support against the selected versions; do not use unpinned latest dependencies. [Kotlin target support](https://kotlinlang.org/docs/multiplatform/supported-platforms.html).

## 2. Repository and modules

```text
pizca-core/            common contracts and execution
pizca-testing/         scripted models, fake tools, trace assertions
pizca-model-http/              one selected remote protocol; injected HTTP client
pizca-model-llama/             mobile native bindings and model adapter
pizca-storage-reference/       durable implementation proving the store contract
pizca-interop-apple/           framework export and Swift-facing wrapper
examples/
  shared-domain/         recipe search, selection, and draft persistence
  android/
  ios/
  jvm/
  browser/
evaluation/              versioned tasks, runner, reports
```

Start with core and testing; introduce other modules when their implementation begins. Do not split every interface into an artifact. Publish a target-support table per adapter. Use Ktor only within the HTTP adapter, with an injected client so the host controls engine and ownership. Ktor engines have different platform support. [Ktor engines](https://ktor.io/docs/client-engines.html).

Dependency direction is examples → adapters → core. Core never imports an adapter. The sample domain contains no UI or inference implementation.

## 3. Define the contracts before the convenience API

| Contract | Required semantics |
|---|---|
| `ModelAdapter` | Capabilities plus cancellable generation that emits deltas and one complete response |
| `ModelRequest` | Instructions, selected context, allowed tool specifications, generation limits |
| `ModelResponse` | Complete text, zero or more action requests, finish reason, optional usage |
| `Tool<I, O>` | Stable name/version, description, input/output serializers, input schema, validation, suspending execution |
| `ToolContext` | Run/action IDs, remaining budget, application-supplied dependencies or context |
| `ExecutionPolicy` | Select allowed tools and decide allow, deny, or require confirmation for a validated request |
| `SessionStore` | Load and compare-and-set a versioned checkpoint; in-memory implementation required |
| `ContextSelector` | Build bounded model context without changing canonical application/session state |
| `RunResult` | Completed, awaiting input/confirmation, exhausted, cancelled, failed, or recovery required |

Use sealed message variants for user, assistant, and tool-result messages. Preserve action IDs and action/result pairing. Distinguish display text from structured tool output and application completion data. Tool outcomes should include stable error codes, safe model-facing explanations, and explicit retry semantics.

Keep generic serializers on the Kotlin tool API. Internally register an erased tool wrapper that performs decode → validate → execute → encode. Avoid JVM reflection, annotation scanning, and compiler plugins in the first release.

Expose a suspending `run` operation with an optional event sink and a separate observable session state. Calling or collecting an observational stream must never start execution a second time. One active run per session; a competing call receives an explicit busy/conflict result. Independent sessions can run concurrently, subject to adapter resource limits.

## 4. Specify execution as a state machine

```mermaid
stateDiagram-v2
    [*] --> Ready
    Ready --> Generating: start or resume
    Generating --> Validating: complete action request
    Generating --> Completed: final response
    Validating --> Executing: allowed
    Validating --> AwaitingConfirmation: application requires approval
    Validating --> Generating: bounded error feedback
    AwaitingConfirmation --> Validating: resume with approval
    Executing --> Generating: recorded result
    Executing --> RecoveryRequired: uncertain mutation
    Generating --> Stopped: cancellation, error, or budget
    Validating --> Stopped: cancellation or budget
    Executing --> Stopped: cancellation with known outcome
    Completed --> [*]
    Stopped --> [*]
```

Awaiting confirmation and recovery required are persisted, paused outcomes. They release the active run rather than holding a coroutine indefinitely. A plain final response ends the model loop; application success is evaluated separately against domain postconditions.

Implement each turn in this order:

1. Acquire session ownership and check cancellation and remaining budgets.
2. Read current application context; derive the allowed tool set and bounded model context.
3. Check adapter capabilities against required generation constraints. Fail explicitly if unsupported.
4. Generate and collect a complete response. Display text deltas as provisional; never execute partial action arguments.
5. Reject truncated, malformed, oversized, or protocol-invalid output. Count any repair against the same run budgets.
6. Persist the complete assistant request and stable action IDs before side effects.
7. Resolve each tool against the advertised allowlist, decode and validate arguments, and recheck current application policy.
8. If required, persist a pending confirmation tied to the exact tool/version/arguments and application state version; return awaiting confirmation.
9. Persist execution intent, invoke the tool, persist the result, and update observable state.
10. Continue with the tool result or finish when limits, policy, or the application completion contract require it.

Default to one action per model turn. If a response contains multiple calls in this mode, reject the entire batch before invoking anything and return bounded protocol feedback. A later sequential-batch mode must recheck policy before every call and define the outcome of every unexecuted call. Parallel tools are deferred.

## 5. Make tools constrain behavior

The initial schema subset should support objects, required properties, strings, booleans, numbers, integers, enums, arrays, and nullable values. Define how unknown properties and numeric bounds behave. Publish this subset and reject unsupported schema constructs during registration or adapter negotiation.

Explicit schemas plus serializers are acceptable initially. Add contract tests proving that representative valid and invalid arguments agree with both. Serialization alone is not full schema validation and does not enforce business rules.

Run three distinct checks: wire/schema validity, typed argument validation, and application policy. A well-formed recipe ID can still be unknown or forbidden. Tool discovery is advisory to the model; execution enforcement is authoritative. Where business state can change concurrently, the tool/service must atomically enforce its preconditions—an earlier policy check cannot prevent a race by itself.

Offer small domain operations, such as searching recipes, selecting known IDs, and saving a validated draft. Keep arithmetic and consistency checks in Kotlin. Compact results before returning them to the model; avoid sending entire database records when IDs and a few fields suffice.

If confirmation is configured, approval authorizes only the recorded action and arguments. Recheck expiry and current policy on resume. An edited action needs a new decision. Confirmation is an optional application policy, not a mandatory UI flow for every tool.

## 6. Separate inference from orchestration

Implement the scripted adapter first. It must generate text, calls, malformed/truncated output, delays, cancellation, and errors deterministically.

Implement one remote protocol next. Normalize its stream into the shared message model, preserve call IDs and finish reasons, and distinguish transport retries from retries after execution. Credentials come from the host; browser examples use a suitable backend proxy rather than bundling long-lived provider secrets. Do not assume all nominally compatible endpoints share tool-call or streaming behavior.

For local inference, begin with a llama.cpp feasibility spike on Android and iOS. Put native model ownership, loading, tokenization, chat templates, grammar configuration, decoding, and native cancellation in the adapter. Android uses a native binding appropriate to its JVM runtime; iOS uses a C-facing wrapper and Kotlin/Native interop. Validate the selected bindings rather than assuming a general C++ API can be imported directly.

llama.cpp documents an Android example and grammar-based generation. Its schema conversion supports a subset, so advertise only capabilities actually tested by this adapter. Grammar-valid output still needs semantic validation. [Android example](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md), [grammar support](https://github.com/ggml-org/llama.cpp/blob/master/grammars/README.md).

Keep model-specific prompt templates and action encoding out of core. A local adapter may use a constrained action envelope internally and convert it into shared tool calls. Include explicit final-response and ask-user outcomes in that format. Do not enable silent fallback from constrained decoding to unconstrained text, or from local inference to a remote provider.

Document model file ownership, license, tokenizer/template identity, quantization, device requirements, and concurrency. Start with one in-flight generation per local engine unless the selected binding proves otherwise.

## 7. Budgets, cancellation, and event delivery

Provide configurable maximum turns, tool calls, repair attempts, elapsed time, model output tokens, argument bytes, and tool-result/context size. Suggested example defaults are eight turns, eight calls, one repair, and a 60-second wall deadline; they are sample settings to tune from measurements, not universal production values.

Track elapsed time with a monotonic source. Token usage may be unavailable; represent unknown usage explicitly. Native/remote generation limits belong in the adapter request, with a runtime wall deadline as an additional bound. A timeout cannot forcibly stop arbitrary native code: the native adapter must implement and test interruption.

Propagate cancellation to HTTP, inference, and tools. Never convert coroutine cancellation into ordinary model-facing tool feedback and continue. Cancellation stops future scheduling; it does not undo an already committed side effect. An uncertain mutation transitions to recovery required.

Separate authoritative checkpoints from UI observation. UI delta events may be coalesced in a bounded buffer. Completed actions and terminal outcomes must remain available through session state even when there are no subscribers. Define slow-subscriber behavior and avoid unbounded per-token queues. Inject diagnostics separately; redact arguments and results by default.

## 8. Persistence and recovery

The in-memory store supports ephemeral runs. Durable deployments need atomic checkpoint writes with revision checks and exclusive session ownership. Compare-and-set prevents stale writes but alone does not exclude two processes from executing the same pending action; a backend store must supply a lease/ownership mechanism or the host must guarantee a single runner.

Persist session format version, session/run IDs, model identity, transcript, cumulative budgets, tool versions, action IDs, pending confirmation, and action status. Write status transitions before and after execution. Bound transcript growth separately from per-turn context. Handle incompatible versions explicitly rather than silently dropping fields.

| Last durable state | Recovery behavior |
|---|---|
| Model generation incomplete | Discard provisional output; regenerate within persisted budget |
| Validated action not started | Revalidate current policy before execution |
| Awaiting confirmation | Restore the same pending action and expiry |
| Action started; result absent | Reconcile with the service or retry only under a documented idempotency contract |
| Result recorded | Reuse the result; do not execute again |

Use a stable application idempotency key across retries of the same logical action, not a new model-generated call ID. This also needs to cover the case where the model requests the same mutation again in a later turn. Prefer domain operations such as setting a draft version to a desired value over blindly incrementing state.

Exactly-once execution cannot be promised across arbitrary services. If the tool cannot query outcome or guarantee idempotency, stop with recovery required and return control to the host. Do not infer success from transcript text. Approvals and budgets survive resume and must not reset accidentally.

## 9. Host integration

On Android, the caller chooses the coroutine scope and lifecycle behavior. The library does not assume a screen owns a session. On iOS, export a narrow facade with concrete request/result types, event callbacks or a Swift async-sequence wrapper, and an explicit cancellation handle. Test Swift consumption early: Kotlin generics, sealed types, and suspend/Flow APIs do not automatically become the desired Swift API. [Kotlin Swift/Objective-C interop](https://kotlinlang.org/docs/native-objc-interop.html).

On JVM, hosts inject services, credentials, dispatchers, and storage. Tools use the existing service authorization boundary. On the browser target, inject browser-compatible HTTP and storage; demonstrate asynchronous tools without filesystem or Node assumptions. Local browser inference is a separate adapter and is not part of the initial support claim.

Keep the shared sample domain identical across hosts. Replace only inference, storage, and UI composition. Resource ownership must be explicit: the component creating a model engine or HTTP client closes it; a runtime does not close a caller-owned shared adapter.

## 10. Test the contracts and the product separately

The deterministic suite should cover unknown/hidden tools, invalid arguments, state changes between generation and execution, confirmation tampering/expiry, malformed streams, duplicate IDs, oversized results, budget exhaustion, tool failures, concurrent starts, slow observers, and cancellation at every execution boundary.

Inject a crash before and after each persistence boundary. Verify that a completed or uncertain write never receives a blind replay. Test session migration, expired ownership, duplicate logical mutations with new call IDs, and resumption without resetting budgets. Record tool invocation counts and resulting domain state, not merely emitted text.

Run shared suites on JVM, Android, iOS simulator, and an actual browser runner. Run the Swift facade integration tests from Swift. Native cancellation, memory ownership, model loading, and latency require physical Android and iOS devices; simulator correctness does not establish device performance.

Build an evaluation corpus of at least 100 reference tasks, partitioned into development and held-out sets. Include valid requests, ambiguous input, missing entities, policy changes, and failed writes. For each run record model/version/quantization, template, schema, task revision, device/OS, decoding settings, limits, tool trace, expected final state, actual final state, and timing.

Compare static tools, state-dependent tools, and a deterministic baseline with the same model and budgets where applicable. Report correct completion, denied/invalid calls, repairs, repeated mutations, latency distributions, and peak memory. Repeat stochastic runs. Never use JSON validity or the model's own success statement as the completion metric.

## 11. Build sequence and exit criteria

| Milestone | Deliverables | Exit evidence |
|---|---|---|
| 0 — feasibility | Pinned toolchain; four-target skeleton; local structured-generation spike on both mobile targets; build-versus-reuse review | Build matrix, Swift consumption proof, real-device trace and measured baseline |
| 1 — core | Shared contracts, scripted adapter, sequential loop, policy, budgets, in-memory store | Deterministic enforcement/cancellation tests pass on all four targets |
| 2 — reference feature | Shared recipe domain, remote adapter, Android/iOS examples | Same feature runs on both mobile apps; failures and pending confirmation are visible |
| 3 — local and recovery | Native adapter, durable store, fault injection, Swift facade | Local task evaluation and interruption/recovery tests on named devices |
| 4 — beta | JVM/browser examples, published artifacts, compatibility checks, documentation | Fresh consumer projects install and run; brief's release gates have evidence |

Keep milestones reviewable by separating contracts, adapters, and host examples. No timeline is asserted before the native and Swift spikes establish integration cost.

Publish Kotlin artifacts to the selected Maven repository and an Apple XCFramework with a tested distribution path for the Swift example. Validate binary/API compatibility and serialization migrations before a stable release. Pin native engine revisions and maintain adapter contract tests across upgrades.

## 12. Decisions to record during feasibility

Record the selected toolchain, minimum OS tiers, target models/quantizations, native engine revision, remote protocol, schema subset, artifact coordinates, and license in short architecture decisions. Audit any reused code and native dependencies for license obligations. Inspect existing Kotlin agent libraries against these exact requirements before deciding to build every layer.

Proceed with portable core contracts, sequential execution, explicit capabilities, and injected policy/storage as the default design. Defer Wasm, parallel tools, automatic compaction, plain TypeScript exports, and additional inference engines until a demonstrated application need justifies them.
