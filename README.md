# Pizco

An embeddable agent runtime for Kotlin Multiplatform.

Give a model a small set of actions from your application. Pizco runs the model–tool loop,
validates calls, enforces your execution policy, and returns control when it needs user input
or approval. Your application owns the tools, state, and UI.

Built in the spirit of [Pi](https://github.com/earendil-works/pi), with Android and iOS as the
first delivery targets and a shared Kotlin core for JVM and JavaScript too.

**Early alpha.** The core runtime and deterministic testing tools are implemented. Model-provider
adapters, a Swift facade, and example apps are still ahead. See the [roadmap](docs/roadmap.md).

## What it does

For a dinner planner, you might expose `search_recipes`, `get_recipe`, and `save_plan`. The model
chooses among those actions; Kotlin code checks the arguments and performs the work. Your policy
can require approval before saving or disable saving altogether.

Pizco provides:

- **Typed tools** with explicit argument schemas and domain validation.
- **Execution policies** that control which tools are available and when approval is required.
- **Bounded runs** with limits on turns, tool calls, payloads, and elapsed time.
- **Stateful sessions** with tool results, confirmation, and recovery for writes whose outcome
  is uncertain.
- **Deterministic testing tools** to script model responses and exercise failures and cancellation.

The aim is to make small, focused AI features practical, including those powered by local models.
Real-model reliability and on-device performance still need evaluation.

## Try it

The repository currently ships two modules:

| Module | Purpose |
| --- | --- |
| `pizco-core` | Sessions, tools, policies, and the model-adapter contract |
| `pizco-testing` | Scripted model responses and runtime test fixtures |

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

## Platforms

Both modules share the same target matrix:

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

## Inspiration

[Pi](https://github.com/earendil-works/pi) inspired the separation between the agent loop, tools,
and model integration. Erik Hellman's
[dinner planner assistant](https://github.com/ErikHellman/dinner-planner-assistant) inspired the
approach of exposing a few domain tools and keeping aggregation in application code.
Pizco is an independent implementation, with its own Kotlin API.

## License

[Apache-2.0](LICENSE).
