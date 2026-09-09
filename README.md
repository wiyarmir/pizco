# Pizco

An embeddable agent runtime for Kotlin Multiplatform.

Give a model a small set of actions from your application. Pizco runs the model–tool loop,
validates calls, enforces your execution policy, and returns control when it needs user input
or approval. Your application owns the tools, state, and UI.

Built in the spirit of [Pi](https://github.com/earendil-works/pi), with Android and iOS as the
first delivery targets and a shared Kotlin core for JVM and JavaScript too.

**Early alpha, milestone 2.** The core runtime, the deterministic testing tools, and a reference
application with a scenario runner that grades runs from application state are implemented. There
are no remote or local model adapters yet; a Swift facade and example apps are still ahead. See the
[roadmap](docs/roadmap.md).

## What it does

For a dinner planner, you might expose `search_recipes`, `get_recipe`, and `save_plan`. The model
chooses among those actions; Kotlin code checks the arguments and performs the work. Your policy
can require approval before saving or disable saving altogether.

Pizco provides:

- **Typed tools** with explicit argument schemas and domain validation.
- **Execution policies** that control which tools are available and when approval is required.
- **Bounded runs** with limits on turns, tool calls, payloads, and elapsed time.
- **Stateful sessions** with tool results, confirmation, and recovery for writes whose outcome
  is uncertain. The transcript is soft-bounded by `SessionConfig.maxTranscriptMessages` (default
  200, minimum 4): unresolved tool calls are always kept, trimmed messages are counted in
  `droppedMessages`, and context selectors that build model requests see this retained history.
- **Deterministic testing tools** to script model responses and exercise failures and cancellation.

The aim is to make small, focused AI features practical, including those powered by local models.
Real-model reliability and on-device performance still need evaluation.

## Try it

The repository currently ships four modules:

| Module | Purpose |
| --- | --- |
| `pizco-core` | Sessions, tools, policies, and the model-adapter contract |
| `pizco-testing` | Scripted model responses and runtime test fixtures |
| `examples/shared-domain` | The dinner-planner reference domain: recipe catalogue, four tools, plan repositories with a committed-operation ledger |
| `evaluation` | JSON scenarios, Kotlin grading predicates, scripted drivers, and the runner CLI (JVM only) |

Start with the [greeting example](docs/getting-started.md): define a tool, register it, and send a
message through a session. It uses `ScriptedModelAdapter`, which emits predefined responses so
you can exercise the runtime without a model or API key.

From a checkout, run the example test:

```sh
./gradlew :pizco-testing:jvmTest --tests '*ReadmeExampleTest'
```

A live model requires an implementation of `ModelAdapter`; none is bundled yet. The
[getting-started guide](docs/getting-started.md) shows the current API, including the results your
application must handle when a session pauses or fails.

## Reference application and scenarios

`examples/shared-domain` is a dinner planner built the way an application would use Pizco: a Kotlin
recipe catalogue, a plan repository that commits the plan and a ledger entry in one atomic step, and
four tools (`search_recipes`, `get_recipe`, `save_plan`, `get_plan`) behind a policy that can allow,
confirm, or deny saving.

`evaluation` runs eleven scenarios against it with the scripted adapter and grades each one from the
repository and the ledger — never from what the model said it did. A model that saves the wrong plan
and announces success fails; so does one that announces success without saving.

```sh
./gradlew :evaluation:run --args="--scenarios evaluation/scenarios"
```

The runner exits 0 only when every scenario passed. `--only <id>` narrows the set and
`--report <file>` writes the reports as JSON. The design and the grading rules are in
[ADR 0005](docs/decisions/0005-reference-application-and-scenario-runner.md); the full specification
is in [the milestone 2 design](docs/superpowers/specs/2026-09-09-m2-reference-app-design.md).

## Platforms

`pizco-core`, `pizco-testing` and `examples/shared-domain` share the same target matrix
(`evaluation` is a JVM-only harness):

| Target | Current verification |
| --- | --- |
| JVM | Tests |
| Android | Host tests |
| iOS | Simulator tests and device compilation |
| JavaScript | Node tests |

Native app integration, packaged Swift consumption, and browser execution are future milestones.
These checks do not establish mobile process-death recovery. Wasm is deferred.

## Documentation

- [Getting started](docs/getting-started.md) — tool definition and a complete session example.
- [Runtime reference](docs/runtime-reference.md) — error codes, deadlines, write deduplication,
  and recovery.
- [Tool schemas](docs/schema-subset.md) — supported argument-schema features.
- [Development](docs/development.md) — build, formatting, and CI commands.
- [Testing strategy](docs/testing-strategy.md) — what the tests establish and what remains to measure.
- [Roadmap](docs/roadmap.md) — upcoming work and milestone criteria.
- [Design decisions](docs/decisions/0002-core-execution-contract.md) — execution contract and rationale.
- [ADR 0005](docs/decisions/0005-reference-application-and-scenario-runner.md) — the reference
  application, the scenario format, and how runs are graded.

## Inspiration

[Pi](https://github.com/earendil-works/pi) inspired the separation between the agent loop, tools,
and model integration. Erik Hellman's
[dinner planner assistant](https://github.com/ErikHellman/dinner-planner-assistant) inspired the
approach of exposing a few domain tools and keeping aggregation in application code.
Pizco is an independent implementation, with its own Kotlin API.

## License

[Apache-2.0](LICENSE).
