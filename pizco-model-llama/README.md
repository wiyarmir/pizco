# pizco-model-llama

The one action protocol three hosts share when pizco runs a llama.cpp model in-process: the
JVM/Android adapter, the Apple `PizcoLlama` bridge and the desktop evaluation harness.

`commonMain` is pure Kotlin with no native dependency: it prepares a request and decodes an output,
and never talks to an engine. The `jvm` and `android` targets add the engine binding — the C shim,
its JNI library and `LlamaEngine`/`LlamaAdapter` — described under "The engine binding" below. The
Apple and `js` targets carry the protocol only.

Design: `docs/superpowers/specs/2026-09-15-m3-3-embedded-inference-design.md` §2. The pinned engine,
model, chat template, generation prefix and sampling live in `pinned.properties` (ruling R-150) and
are the engine binding's business, not this module's.

## The action envelope

One action per model turn — an adapter restriction, not a core one. The model's whole output is one
JSON object:

```json
{"action": "respond",  "text": "…"}
{"action": "call",     "tool": "<name>", "arguments": { … }}
{"action": "ask_user", "question": "…"}
```

`LlamaProtocol.decode` turns that into a `ModelResponse` with `STOP`, `TOOL_CALLS` (one
`ActionRequest`, its `ActionId` minted by the injected `actionIds`) or `ASK_USER`. Anything else is
`DecodeResult.Invalid(reason)` — the adapter reports it as `Complete(ERROR)`, which core repairs
within its own budget — or `DecodeResult.Truncated(reason)` when the engine stopped on
`maxOutputTokens` before the envelope closed, which the adapter reports as `Complete(LENGTH)`. An
engine failure is never one of these: it is a `ModelFailure`, and it is terminal.

## History

`LlamaProtocol.prepare` is stateless. The system message is core's `instructions`, then the envelope
rules, then each tool as `name`, `description` and its JSON Schema; a `repairHint` is appended for
that turn only.

Core persists an `ASK_USER` response as an actionless `Message.Assistant`, so after a reopen a
question and a plain reply are indistinguishable. **Every** actionless assistant message therefore
renders as the canonical `respond` envelope, and the system message tells the model that its earlier
questions appear in that form. No persisted metadata is added to core.

A tool result renders in the `tool` role as `{"tool", "call_id", "result"}` or
`{"tool", "call_id", "error": {"code", "message", "retry"}}`; `call_id` is the `ActionId` minted at
decode time, so a result correlates to its call.

## Grammar

`GrammarBuilder.build(tools)` produces GBNF for the envelope. The `call` branch is a disjunction over
the allowed tools, each coupling its literal name to its own arguments grammar; an empty tool set
yields an envelope with no `call` branch at all. Properties are emitted in declaration order,
required ones mandatory and optional ones as optional sequences, with no additional properties;
`Nullable` adds a `null` alternative and an enum becomes a literal disjunction.

Unconstrained mode is the same `PreparedRequest` with `grammar = null`. Nothing else differs.

**Enforced:** the kind of every node, object membership and required keys, `enum`, `Nullable`.

**Not enforced by the grammar** — every one of these is reported in `PreparedRequest.unenforced` with
the path it applies to:

| Constraint | Schema node |
|---|---|
| `minLength` | `Schema.Str` |
| `maxLength` | `Schema.Str` |
| `minimum` | `Schema.Num`, `Schema.Int` |
| `maximum` | `Schema.Num`, `Schema.Int` |
| `minItems` | `Schema.Arr` |
| `maxItems` | `Schema.Arr` |

Core's `SchemaValidator` remains the authority for all six. The grammar narrows steering, never
safety.

## Streaming

`LlamaProtocol.Extractor` extracts `respond.text` incrementally from the engine's token stream:
it matches the prefix `{"action":"respond","text":"` (whitespace tolerant), decodes JSON escapes and
surrogate pairs as they complete, and emits deltas only from inside that string. Any other envelope
yields nothing until the terminal decode; no tool is ever dispatched from a partial envelope.

**The binding owns UTF-8 reassembly.** `feed` takes a `String`, so it can only ever see whole code
points; it handles a UTF-16 surrogate pair split across two calls, and nothing below that.
llama.cpp's `llama_token_to_piece` *does* split a multi-byte character across tokens, so a binding
that decoded each token's bytes on their own would stream mojibake past this class. Every binding —
the JNI adapter, the Apple bridge, the evaluation harness — must buffer an incomplete UTF-8 byte
sequence and call `feed` only with complete code points (R-157).

## Fixtures

`fixtures/{prepare,decode,extract}/*.json`. Each file is self-describing — `name`, `description`,
`input`, `expected` — and holds nothing Kotlin-only (durations are whole milliseconds), because
Task 7's Swift bridge replays the very same files. `FixtureTest` replays them on `jvm`, `android`
(host tests), `iosSimulatorArm64`, `macosArm64` and `jsNodeTest`; the `js` target runs the protocol
tests on Node only and makes no browser claim.

`prepare/ask-user-reopen-send.json` is recorded rather than written: `AskUserReopenFixtureTest`
drives a real core `Session` through ASK_USER, a reopen and a send, and asserts the committed
fixture is still the `ModelRequest` core produces.

To re-record the fixtures after a deliberate protocol change, drop the `@Ignore` on
`FixtureAuthoringTest.regenerateFixtures`, run `./gradlew :pizco-model-llama:jvmTest`, restore the
`@Ignore` and read the diff.

## The engine binding (`jvm` and `android`)

`native/pizco_llama.{h,c}` implements one whole generation over llama.cpp: model and context
lifecycle, `llama_chat_apply_template`, tokenisation, the optional grammar sampler, the pinned
sampler chain (grammar, top-p, temperature, dist), the decode loop and its four termination rules
(end of turn, output-token limit, deadline, cancellation), and process footprint. `native/jni.c` is
marshalling only. One CMake project builds both JNI libraries — macOS arm64 for the `jvm` target's
resources, Android `arm64-v8a` for the AAR's `jniLibs` — fetching llama.cpp at the pinned tag with a
URL hash (R-158, R-159).

### Ownership

| Thing | Owner | Freed by |
|---|---|---|
| `pl_engine` (model + context) | `LlamaEngine` | `LlamaEngine.close()`, refused while a generation is admitted |
| `pl_gen` (one generation) | the adapter's decode loop | the loop's own `finally`, always, cancellation included |
| the admission slot | `LlamaEngine`'s `AtomicReference` | the flow's `finally`, after the loop has exited |

Admission is non-queuing: one slot, claimed by compare-and-set. A second concurrent `generate`
fails immediately with `llama_busy` (retryable) rather than waiting. `close()` claims the same slot
with a terminal marker, so it throws `IllegalStateException` while a generation holds it, is
idempotent, and no generation starts after it.

### Threads

Every native call blocks, and every one of them runs on `Dispatchers.IO`. The decode loop runs in a
coroutine of its own and hands events to the collector through an unlimited channel, so a slow
collector never stalls the engine and a cancelled collector never leaves the loop running:
cancellation raises the shim's atomic cancel flag and then **awaits the loop's exit** before the
flow completes. The generation's three lifecycle transitions — publish the handle, cancel, free —
are serialised by a coroutine `Mutex` held only for those transitions, never across the loop, so a
cancel arriving before `pl_gen_start` has returned is applied the moment the handle exists (R-161).

### UTF-8

`llama_token_to_piece` returns raw bytes and does split a multi-byte character across tokens. The
binding buffers an incomplete trailing sequence and calls `Extractor.feed` with whole code points
only (R-157), and every string crosses JNI as a byte array so JNI's modified UTF-8 never touches a
prompt (R-163).

### Diagnostics

`LlamaAdapter.diagnostics.rejections()` lists `(reason, output)` for every completion the adapter
reported as `LENGTH` or `ERROR` — the decode reason design §2.1 asks for, which `ModelResponse` has
nowhere to carry (R-164).

`diagnostics.generations()` and `diagnostics.lastGeneration` carry one `GenerationStats` per
generation: `promptTokens` (from `pl_gen_prompt_tokens`), `tokensGenerated` (one returned
`pl_gen_step` is one sampled token), `firstTokenNanos` (generate start — the adapter's entry,
before the request is prepared or the prompt rendered — to the first step's return, so prompt
processing is inside it), `decodeNanos` (that first return to the loop's exit, excluding prompt
processing) and `cancelled`. These are the
design §6.4 terms a host cannot derive from the `ModelAdapter` contract, which carries `TextDelta`,
`Complete` and `Failed` and nothing about tokens; `promptTokens` with `LlamaConfig.nCtx` is the
context occupancy a device record states (R-174). A generation is recorded on every exit from the
decode loop, cancelled and failed ones included.

### Building and testing

`./gradlew :pizco-model-llama:jvmTest` builds the macOS library on the way (the first build fetches
and compiles llama.cpp; see R-158 for the cost) and runs everything that needs no weights.
`:pizco-model-llama:assembleAndroidMain` builds the AAR with the stripped `arm64-v8a` library.

`NativeGrammarTest` and `LlamaSmokeTest` need the pinned GGUF and are **skipped**, visibly, when
`PIZCO_LLAMA_MODEL` is unset:

```
PIZCO_LLAMA_MODEL=~/models/Qwen3-1.7B-Q4_K_M.gguf ./gradlew :pizco-model-llama:jvmTest
```

`NativeGrammarTest` loads the model vocabulary-only and pushes every committed grammar through
llama.cpp's own parser, then checks what the grammar must accept and must reject token by token.
`LlamaSmokeTest` loads the weights for one constrained round trip, a cancellation mid-decode and a
footprint comparison across `close()`.
