# Pizco — Product Brief

Status: proposed · Date: 2026-09-06 · Project name: Pizco.

Companion: [Implementation guide](implementation-guide.md).

## Repository independence

Build and publish this as a fresh, independent repository. Its build, CI, examples, package identity, and release process must stand on their own. Existing applications may adopt published artifacts later; none is a required host, dependency, or source of domain conventions. The recipe example is self-contained.

## Product

Pizco is a small, embeddable Kotlin Multiplatform library for adding AI capabilities to existing applications through a controlled set of domain actions. Android and iOS are the first delivery targets. The same orchestration, tool definitions, and execution policies must also work on JVM backends and the web.

Developers supply a model adapter, ordinary Kotlin functions, and application rules. The runtime manages model turns, validates action requests, executes allowed tools, reports progress, and stops within explicit limits. It supports both an open tool loop and workflows that restrict available actions as application state changes.

Mobile constraints shape the implementation: explicit ownership, cancellation, bounded memory, optional dependencies, and recoverable execution. Mobile concepts do not appear in the core API.

## Problem and audience

Application teams want natural language features that act on existing application services. General agent frameworks can bring unnecessary dependencies and assumptions about servers, filesystems, or dynamic runtimes. Handwritten loops often omit important behavior around malformed responses, cancellation, repeated writes, and interrupted execution.

Small local models make these omissions more visible. A smaller action vocabulary may help, but dependable behavior also requires argument validation, application rules, deterministic calculations, and verified outcomes. This library makes those controls reusable without promising that a harness can compensate for every model limitation.

The primary users are Kotlin teams building embedded assistants for Android and iOS. Secondary users are backend and web teams that want to reuse the same capabilities and policy. Swift applications should have a practical consumption path even when their developers do not use Compose or write their UI in Kotlin.

## Reference experience

A user asks an assistant to plan three dinners from a local recipe collection. The model searches for candidates and selects recipe IDs. Kotlin code checks preferences, calculates quantities, and saves a draft. The application displays the actual saved plan. An optional confirmation step precedes any action the application chooses to protect.

The same tool implementation runs in an Android example, an iOS example, and a JVM test fixture. A browser example uses a browser-compatible model adapter and storage implementation. Each application chooses its UI and where inference runs.

Erik Hellman's dinner planner is an architectural reference: it disables builtin shell/file tools, supplies domain tools, and performs ingredient aggregation and cart checking in code. Its repository is not evidence that this approach reaches a particular success rate on small local models. [Reference application](https://github.com/ErikHellman/dinner-planner-assistant).

## Product principles

1. **Embed in the application.** Tools invoke existing services and repositories. No external agent service or JavaScript interpreter is required.
2. **Keep the core portable.** Platform facilities and model engines sit behind explicit interfaces. No Android, Apple, browser, or server lifecycle assumptions enter orchestration.
3. **Let applications control execution.** Tool availability, argument rules, confirmation, budgets, and completion criteria are application decisions enforced by the runtime.
4. **Make model choice independent.** Local and remote inference share a contract, with explicit capability differences. No silent cloud fallback.
5. **Keep ordinary work deterministic.** Calculations, authorization, persistence, and business invariants remain application code.
6. **Make failures inspectable.** Developers can distinguish invalid arguments, denied actions, tool errors, model failures, budget exhaustion, cancellation, and uncertain write outcomes.
7. **Stay small by composition.** Consumers install only the adapters they use. A scripted model and in-memory session store form a complete supported configuration.

Pi's separation between agent state/tool execution and model integration is the main design inspiration. Compatibility with its JavaScript API is not a requirement. [Pi agent core](https://github.com/earendil-works/pi/tree/main/packages/agent).

## First release scope

| Capability | Release expectation |
|---|---|
| Shared runtime | Common Kotlin loop, message model, typed tools, events, bounded execution |
| Policy | Filter tools before generation and recheck rules immediately before execution |
| Structured actions | Declared schema subset, argument decoding and validation, adapter capability checks |
| Model adapters | Scripted test adapter, one remote protocol adapter, one local engine family on Android and iOS |
| Execution | Sequential tools, one active run per session, explicit cancellation and terminal outcomes |
| Sessions | In-memory default; versioned checkpoint/store contract; durable reference integration |
| Developer tooling | Deterministic trace fixtures, failure injection, model evaluation runner |
| Examples | Android and iOS complete reference feature; JVM and browser portability examples |
| Distribution | Multiplatform artifacts and an Apple framework with a small Swift facade |

The local engine is a replaceable integration. llama.cpp is the initial candidate, subject to validating model formatting, structured generation, cancellation, packaging, and device performance. Its grammar support does not imply all JSON Schema features are available. [llama.cpp grammars](https://github.com/ggml-org/llama.cpp/blob/master/grammars/README.md).

## Portability promise

| Target | Initial commitment |
|---|---|
| Android / Kotlin JVM | Complete example, device validation, local and remote inference |
| iOS / Kotlin Native | Complete SwiftUI example, device validation, local and remote inference |
| Backend / JVM | Shared contract tests and runnable server or command-line example |
| Browser / Kotlin JS | Shared contract tests and remote/proxy inference example |
| Kotlin Wasm | Deferred until selected dependencies and adapters pass a dedicated compatibility spike |

Portability means shared orchestration and domain logic. It does not mean every model engine, storage adapter, or host API exists on every target. A Kotlin/JS artifact also does not automatically provide an ergonomic SDK for plain TypeScript consumers; a dedicated facade is later scope.

Kotlin documents Android, iOS, JVM, and Kotlin/JS as stable targets and Kotlin/Wasm as beta at the time of this brief. Support for this library must be established through its own tests. [Kotlin platform support](https://kotlinlang.org/docs/multiplatform/supported-platforms.html).

## Outside the first release

- Coding-agent features: shell, filesystem exploration, plugin loading, terminal UI.
- Agent teams, distributed scheduling, or a general workflow engine.
- Model training, model marketplace, automatic model downloads, or universal provider coverage.
- Builtin application authentication, UI components, or a hosted control plane.
- Full JSON Schema, unrestricted multimodal inputs, automatic conversation summarization.
- Guaranteed exactly-once side effects or guaranteed semantic correctness from model output.

## Acceptance and evaluation

These are proposed release gates, not measured results.

| Area | Gate |
|---|---|
| Enforcement | Every rejected action in contract tests causes zero tool invocations |
| Bounds | Every run in fault tests reaches a terminal outcome or explicit recovery state within its configured limits, subject to the documented native cancellation contract |
| Recovery | A lost write acknowledgement never triggers a blind replay; idempotency or reconciliation is required |
| Portability | The same shared tool fixture and loop suite pass on Android, iOS simulator, JVM, and browser JS |
| Integration | A developer can run the reference feature from published artifacts following the guide without modifying core code |
| Model quality | At least 100 versioned tasks, including ambiguity and failures; report task completion, invalid actions, repair frequency, and repeated writes |
| Performance | Publish added artifact size, harness overhead, time to first output, end-to-end latency, and peak memory on named devices |

Compare an unrestricted tool list with state-dependent tools using the same model, quantization, task set, decoding settings, and budgets. Also compare with the simplest deterministic workflow that can solve the task. Repeat model runs and report variability; a valid JSON response is not a completed task.

For the reference feature, target at least 90% correct completion on the held-out, explicitly supported task set and zero forbidden or duplicate writes in evaluation. Treat these as provisional targets to validate in the first device spike. *Update 2026-12-03 (R-444): the completion target is withdrawn as a Pizco release gate; model choice and its quality are the host application's responsibility, and the model-quality gate above is met by reporting.* Do not generalize results to other domains or models. Set numerical latency and size gates after that spike, before expanding scope.

## Delivery and decision gates

1. **Feasibility:** prove shared execution on four targets and local structured actions on both mobile targets. Record the model/device baseline and inspect competing KMP libraries before committing to a new public API.
2. **Core alpha:** ship typed tools, sequential execution, policy, budgets, and scripted tests. Complete one feature with a remote adapter.
3. **Mobile alpha:** package the local adapter, Swift facade, cancellation, and recovery examples. Run real-device evaluations.
4. **Portable beta:** publish artifacts, browser/JVM examples, durable storage contracts, compatibility tests, and measured limits.

A phase advances on its acceptance evidence, not on a calendar estimate. If a small model cannot select actions reliably, narrow the reference task or improve its tool/context design before expanding the framework. *Superseded 2026-12-03 by R-444: framework progression no longer depends on a small model's reliability.*

## Open decisions

The architecture is decided in favor of a portable core with mobile-first delivery. Implementation must resolve the initial model and quantization, minimum OS/device tiers, remote protocol, artifact coordinates, and license. Treat all as explicit feasibility outputs. Browser-local inference, plain TypeScript ergonomics, and additional providers are later decisions, not dependencies of the first mobile release.
