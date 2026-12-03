# Testing Pizco with realistic applications and models

Status: proposed strategy · 2026-09-06.

This document describes work to build next. It does not claim that the adapters, reference application, replay support, or device tests described below already exist. It complements the [product brief](product-brief.md) and [implementation guide](implementation-guide.md).

## Purpose

Prove that Pizco can operate an application's tools correctly through a real model adapter, while making execution failures reproducible without a model. The original goal remains a small, embeddable Kotlin Multiplatform agent runtime inspired by Pi, with mobile as the first delivery target.

Separate three questions:

- Does the runtime enforce its execution contracts under failures and concurrency?
- Do adapters and native consumers correctly integrate with that runtime?
- Can a selected model complete the supported application tasks reliably?

Passing scripted tests answers the first question only to the extent that those tests cover the contracts. A native compile does not establish Swift usability or on-device inference. A live model completing one demonstration does not establish runtime correctness.

## What Pi demonstrates

Pi's source uses complementary test boundaries. These observations describe the source inspected on 2026-09-06; the linked main-branch files can change.

| Boundary | Observed approach | Lesson for Pizco |
|---|---|---|
| Agent loop | Injected mock streams and assertions on messages, execution, and events | Keep fast deterministic control-flow tests. |
| Agent integration | A faux provider with scripted responses, configurable streaming, and responses that inspect conversation context | Fake inference can still exercise the real agent and real tools. |
| Provider parsing | Synthetic SSE responses passed through provider implementations | Test below the normalized model-event interface too. |
| Live providers | Credential-gated calls, including continuation after a tool call has no result | Check actual provider contracts independently from mocks. |
| Storage and recovery | Storage helpers that fail or pause a commit | Control ordering explicitly to reproduce failures. |

References: [agent-loop tests](https://github.com/earendil-works/pi/blob/main/packages/agent/test/agent-loop.test.ts), [faux-provider integration tests](https://github.com/earendil-works/pi/blob/main/packages/agent/test/e2e.test.ts), [SSE parsing tests](https://github.com/earendil-works/pi/blob/main/packages/ai/test/anthropic-sse-parsing.test.ts), [live orphan-tool-call tests](https://github.com/earendil-works/pi/blob/main/packages/ai/test/tool-call-without-result.test.ts), and [controlled storage helpers](https://github.com/earendil-works/pi/blob/main/packages/agent/test/harness/runtime/test-utils.ts).

The filename `e2e.test.ts` alone does not imply real inference: the inspected agent integration tests use a faux provider. Some live-provider tests use retries; model-quality reports for Pizco must retain every attempt rather than reporting only eventual success.

## One reference application

Build a small dinner planner with a fixed recipe catalogue and real Kotlin domain logic. Keep it independent of any existing application repository, shopping service, or production account.

Expose four tools initially:

| Tool | Behavior |
|---|---|
| `search_recipes` | Return compact candidates matching explicit filters. |
| `get_recipe` | Resolve a known recipe ID and return relevant details. |
| `save_plan` | Validate and persist a plan using an application-owned operation identity. |
| `get_plan` | Read the actual persisted plan. |

Tools use actual serializers, schemas, validation, policy, and domain services. The application owns recipe eligibility, servings, plan revisions, and mutation identity. Do not put dinner-planning concepts into the generic runtime API.

Provide an in-memory domain repository for fast tests and a persistent reference repository for restart tests. Maintain a separate record of committed domain operations. Runtime action records alone cannot prove whether a write happened: those records are exactly what may be lost in a failure.

The reference application should also be runnable interactively. Android and SwiftUI examples consume the shared domain; a JVM runner executes the same scenarios without a UI. A browser consumer follows once its transport is available.

## Scenarios describe outcomes, not a preferred conversation

A scenario contains initial domain state, user input, relevant user follow-ups, policy, optional fault schedule, budgets, and assertions. Model choice and host platform are execution parameters.

The following YAML is an illustrative data format, not an implemented loader or public API:

```yaml
id: three-vegetarian-dinners
version: 1
catalogue: recipes-v1
initialState:
  plans: []
conversation:
  - user: Plan three vegetarian dinners for two people, each under 30 minutes.
policy:
  saveRequiresConfirmation: false
expected:
  outcome: completed
  planCount: 1
  recipeCount: 3
  distinctRecipes: true
  servings: 2
  vegetarian: true
  maximumPreparationMinutesExclusive: 30
  committedSaveOperations: 1
```

Use predicates over domain state so multiple correct recipe combinations and tool sequences can pass. Exact transcript matching is reserved for protocol and regression fixtures. Do not grade task completion from the assistant saying it succeeded.

For clarification tasks, define which ambiguity must be resolved, a fixed answer to a valid clarification, and a maximum interaction count. Use a deterministic user driver with explicit rules. If a question cannot be classified reliably, record it for human assessment rather than inventing an answer or counting the task as passed.

Keep expected answers and grading metadata outside model-visible context. Every execution gets fresh domain state, session storage, and operation IDs.

## Layer 1: deterministic runtime scenarios

Run these on every PR. Execute the real runtime, tool registry, policies, and domain services with a scripted adapter.

Make scripted responses request-aware. Before producing its next call, a step verifies that the request contains the expected prior tool result, allowed tool set, and conversation context. An unconditional queue of answers can pass even when context assembly is broken.

Use explicit barriers around important operations:

```text
write execution starts
domain write commits
tool returns
runtime result persistence begins
runtime result persistence commits
result event is delivered
```

Pause at a barrier, apply cancellation or a fault, and then release it. Use virtual time for deadline tests and an outer test timeout as a watchdog. The watchdog firing is a test failure, not evidence that the runtime enforced its own deadline. Avoid arbitrary sleeps to create races.

Required sequence coverage includes:

| Scenario | Required invariant |
|---|---|
| Disallowed or invalid action | No tool invocation and no domain mutation. |
| Cancel after domain commit, before result persistence | Preserve known completion or require reconciliation; never blindly repeat the write. |
| Lose persistence acknowledgement after commit | Reopen and discover the durable result without repeating the operation. |
| Resolve an uncertain write as not committed | Permit an otherwise valid, explicitly retryable operation to execute. |
| Abort a run with an uncertain write, then request it again | Aborting orchestration does not establish that the write never committed. |
| Deliver approval A twice after confirmation B appears | The second delivery cannot approve B. |
| Reuse a provider call ID in another run | Model call-ID reuse does not alter application operation identity or replay safety. |
| Exceed deadline during generation, policy, or a tool | Stop scheduling work and handle any possibly committed write correctly. |
| Cancel while a completed result is being observed | Preserve the recorded completion. |
| Change policy or domain revision during confirmation | Recheck preconditions before a mutation. |
| Reopen after interrupted tool execution | Construct valid model context with no unresolved protocol pairing errors. |
| Two callers address the same stored session | Respect the documented ownership boundary; CAS alone must not be mistaken for execution exclusion. |

Test both store failures represented as typed errors and unexpected exceptions. Test genuine coroutine cancellation separately from typed failure unwinding. Assert tool invocations, committed effects, recovery state, and resulting model context—not only event counts.

After the hand-written scenarios work, add generated operation sequences using a small independent reference state machine. Generate send, approve, reject, cancel, recover, and reopen operations with explicit preconditions. Shrink a failing sequence into a minimal regression. Keep that reference model focused on observable invariants; copying the engine implementation would reproduce its mistakes. This layer is `pizco-testing`'s `GeneratedSequenceTest`, designed in [ADR 0011](decisions/0011-generated-sequences-and-reference-model.md) and run on JVM with `./gradlew :pizco-testing:jvmTest --tests '*GeneratedSequenceTest*'`.

## Layer 2: adapter protocol replay

Introduce this with the first real remote adapter. Run it on every PR affecting that adapter, and before releases.

Replay sanitized provider responses through the actual transport decoder and adapter. Inject below the normalized `ModelEvent` interface so tests cover request encoding, SSE parsing, tool-call assembly, finish reasons, and usage handling. A small local HTTP server can additionally test real disconnect behavior on supported hosts.

A fixture records the relevant outbound request contract and inbound raw response bytes. Assert instructions, message roles, tool-result pairing, schemas, and adapter settings before returning a response. Normalize only incidental values such as timestamps or request IDs. A request mismatch must fail the fixture rather than silently accepting an obsolete conversation.

Exercise different byte chunk boundaries, split UTF-8 characters, partial JSON arguments, missing or duplicate terminal events, HTTP failures, disconnects, and cancellation. Keep response timing configurable rather than reproducing wall-clock delays literally.

Capture failures found in live tests as minimal fixtures. Remove credentials and private data before committing them, then run them without network access. Recorded transport validates a previous provider interaction; it does not establish that the provider still behaves that way today. Retain live compatibility checks.

## Layer 3: real-model task evaluations

Start with approximately 20 reviewed tasks covering straightforward requests, ambiguity, missing recipes, changed preferences, denied writes, and lost acknowledgements. Expand toward the product brief's 100-task gate as the application and adapters mature.

The 100-task gate is met by the frozen corpora `evaluation/corpus-v1/` and `evaluation/corpus-v2/`, each run by the resumable `campaign` runner over both models and the four tool × grammar cells with family-bootstrap intervals ([ADR 0013](decisions/0013-corpus-evaluation.md); evidence [eval-1](evidence/2026-11-25-corpus-v1-eval-1.md) and [eval-2](evidence/2026-11-27-corpus-v2-eval-2.md), the current corpus and the viability gate); the twenty tasks of `evaluation/tasks/` stay for development and the pre-freeze benchmark, and their corpus-graded copy `evaluation/development-v2/` for development experiments.

Run a capable reference model and a candidate small local model against the same catalogue, task definitions, budgets, and domain validators. A locally served model accessed over HTTP is a useful first step, but label it as such: it does not exercise embedded native inference.

Evaluate the product hypothesis with controlled comparisons:

- All domain tools available versus tools selected by application state.
- Constrained generation versus unconstrained generation, where the chosen adapter supports both.
- The agent workflow versus a simple deterministic implementation for tasks that do not require model reasoning.

Change one factor at a time. Keep model revision, quantization, templates, task data, generation settings, and limits fixed within a comparison. Record adapter-specific differences when exact equivalence is impossible.

Report per-task outcomes and aggregate results:

| Measure | Definition |
|---|---|
| Correct completion | Final domain state satisfies every required predicate. |
| Unauthorized effects | Actual committed mutations outside the scenario's authorization. |
| Duplicate effects | Repeated commits of one application-defined logical operation. |
| Invalid proposals | Model requests rejected by schema, argument validation, or policy; report separately from executed violations. |
| Clarification | Required ambiguity resolved before mutation. |
| Repair and execution cost | Model requests, repair attempts, tool invocations, and available token usage. |
| Performance | Time to first output, end-to-end latency, and peak memory on a named host. |

Distinguish model task failures from provider unavailability, transport failures, harness defects, and unsupported capabilities. Missing credentials or an unavailable engine produce a visible skip, not a pass. Unknown usage is unknown, not zero.

Repeat model runs and report attempt counts and variability. A seed and low temperature may improve repeatability but are not a guarantee of identical execution across engines and hardware. Never hide unsuccessful attempts behind retries. Keep a held-out task set and avoid tuning prompts against it.

Use deterministic state predicates as the main grading mechanism. Human review can assess clarification and explanation quality. An LLM judge may assist that review later but must not be the only authority for mutation correctness.

## Layer 4: native and browser consumers

Use the same domain and a small subset of scenarios through packaged consumer artifacts. Verify installation and consumption outside the library's own source modules.

The first native checks are:

- A Swift application creates a session, supplies a Swift-authored tool through the facade, receives streaming updates, and cancels a run.
- An Android application performs the same operations with caller-owned coroutine scope.
- Both restore a persisted session after application recreation and preserve operation identity.
- Both execute a real model/tool round trip. Embedded inference then adds engine loading, cancellation, ownership, and memory checks on physical devices.

Process-kill recovery tests must actually discard in-process state. Recreating a Session object against an in-memory store proves a narrower contract. Keep separate labels for session recreation, application restart, and device process death.

Run browser scenarios in an actual browser with browser-compatible transport and storage. Node tests do not establish browser behavior. Simulator tests do not establish physical-device latency or native inference memory use. Milestone 4.2 runs the library suites in Karma headless Chrome and the consumer's lifecycle scenarios in Playwright's Chromium; the two are labelled separately (ADR 0012).

## CI and reporting

| Run | Recommended scope |
|---|---|
| Every PR | Deterministic runtime/domain scenarios and offline protocol replay; shared target suites as supported. |
| Adapter or facade changes | Relevant consumer compilation/integration checks and explicit live smoke checks when configured. |
| Scheduled evaluation (optional, host-run) | Repeated real-model tasks with fixed versions, per-run resource/cost limits, and retained reports. |
| Release candidate | All contract checks, fresh external consumers, browser coverage, and selected physical-device tasks. |

Invariant violations fail deterministic CI immediately. Live task quality is reported against a versioned baseline. Pizco sets no model-quality release threshold (R-444): a host choosing a model sets its own, and the completed eval-1 and eval-2 records stay as measurements. No model-quality claim can be made from scripted tests.

Each report records scenario and dataset revision, Pizco commit, adapter revision, model identity and quantization, prompt/template/schema versions, generation settings, host/OS, budgets, attempts, terminal outcome, domain assertions, and timing. Store the redacted request/response/tool trace needed to diagnose failures. Separate cold model-load time from warm execution measurements.

These suites and their command names are not implemented yet. Add exact Gradle/runner commands and artifact locations alongside each implementation; do not publish placeholder commands as working instructions.

## Implementation order and acceptance

1. **Turn core regressions into sequence tests.** Reproduce the review's failures using controlled barriers and verify fixes against independent domain effects. This is a prerequisite for claiming recovery or deadline guarantees.
2. **Build the shared dinner-planner domain and scenario runner.** Run an initial set with the scripted adapter. Demonstrate that a wrong final plan fails even when the model claims success.
3. **Add one real model adapter and protocol fixtures.** Complete a genuine model → tool → model interaction and replay a captured interaction offline. Demonstrate that malformed outbound context fails replay assertions.
4. **Run the initial live task set.** Publish successes, failures, and resource measurements for the selected models. Record whether inference is remote, locally served, or embedded.
5. **Prove Swift and Android consumption.** Exercise a host-authored tool, cancellation, and restart behavior through packaged artifacts. Follow with embedded inference on named physical devices.
6. **Broaden evidence.** Add generated sequences, browser consumption, and the larger held-out evaluation corpus as the supporting integrations become available.

Keep the reusable testing primitives in `pizco-testing`. Keep recipe data, domain rules, and task grading in the reference application/evaluation code. Prefer a small runner and versioned fixtures over a new general-purpose testing framework.

This sequence advances the original embedded-harness goal: each additional abstraction must earn its place through a real adapter, application tool, or native consumer.
