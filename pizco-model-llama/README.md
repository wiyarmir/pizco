# pizco-model-llama

The one action protocol three hosts share when pizco runs a llama.cpp model in-process: the
JVM/Android adapter, the Apple `PizcoLlama` bridge and the desktop evaluation harness. Pure Kotlin,
no native dependency: this module prepares a request and decodes an output, and never talks to an
engine.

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
