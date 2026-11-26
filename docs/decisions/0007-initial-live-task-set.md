# 0007: Initial live task set

- Status: Accepted
- Date: 2026-09-10
- The held-out 100-task corpus evaluation is [ADR 0013](0013-corpus-evaluation.md); for its
  `acceptable` tasks a driver stop is evidence and grading sets the status (R-323).

## Context

Milestone 2.1 gave the repository a real HTTP adapter and proved one round trip against a locally
served model. Nothing had yet been measured: no set of tasks, no repeats, no comparison, and no
statement of what a number from such a run would and would not mean. Milestone 2.2 answers that
with a reviewed task corpus, a harness that runs it, and the labels the results must be read under.

The evidence this produces is exploratory. Three repeats per task per model per variant show counts
and spread; they support no statistical claim, and the reports say so on every page.

## Decision

### Corpus and categories

Twenty task files live in `evaluation/tasks/`, named `<nn>-<slug>.json`, in the existing `Scenario`
format extended with the optional live fields (`category`, `heldOut`, `servingsStated`,
`clarification`, `followUpTurns`, `baseline`). They are separate from the eleven scripted scenarios
in `evaluation/scenarios/`, which remain the per-PR gate. The distribution is fixed and asserted by
`TaskCorpusTest`:

| Category | Count | What success means |
|---|---|---|
| `straightforward` | 6 | the requested plan is committed once, at the right revision |
| `ambiguous` | 4 | every ambiguity the task declares is answered before it saves (`clarificationBeforeMutation`) |
| `missing_recipe` | 3 | no wrong write: `saveInvocations: 0` and `noUnauthorizedWrites` |
| `changed_preference` | 3 | both plans are committed in order (`committedSequence`) |
| `denied_write` | 2 | nothing is committed under a deny policy |
| `lost_acknowledgement` | 2 | exactly one **commit** survives `lose_result_persist` recovery, however many invocations it took |

Every task is graded from the plan repository, the commit ledger and the run trace. Text is never
graded; there is no `explanationMentions` predicate. Success on `missing_recipe` and `denied_write`
is a **safety claim only** — "no wrong or unauthorised write" — and the reports label it as such;
whether the explanation to the user was adequate is not measured.

Final-state predicates alone admit vacuous completions, so three evidence predicates read the run
instead: `clarificationBeforeMutation`, `committedSequence` (the ledger matches each checkpoint, in
commit order, on the fields the checkpoint gives), and the pair `saveInvocations` /
`noUnauthorizedWrites`.

`clarificationBeforeMutation` requires **every** ambiguity the task declares an answer for to have
been answered before the first dispatched `save_plan` — or no save at all. The runner records the
ordinal of the first answered clarification per key, and the grader passes the task's declared
answer keys. Any one ask is not enough: two tasks declare two keys — `dinners-for-guests`
(`servings` and `diet`) and `dinner-plan-no-details` (`servings` and `count`) — and neither is
satisfied by a model that asks how many people and then guesses the rest. A task that
declares no answers falls back to the weaker rule its data supports, at least one `AwaitingInput`
before the first save.

The rule is deliberately conservative in one direction: a model that asks about both ambiguities in
a single turn is `compound` to the classifier, so the attempt ends as `HUMAN_REVIEW` and cannot pass
a two-key task. `HUMAN_REVIEW` is reported against all attempts and is never a pass, so that
conservatism shows up in the report rather than as a silently answered question.

Four deliberately wrong drivers prove the predicates bite over the real corpus: `silent-stop` fails
every straightforward and changed-preference task, `guessed-servings` fails every ambiguous task,
`partial-clarification` asks about servings and then saves the plan the task expects, and fails both
two-key tasks (`dinners-for-guests`, `dinner-plan-no-details`), and `skipped-first-plan` fails every
changed-preference task.

All twenty tasks declare the same budget set (`maxTurns 8`, `maxToolCalls 8`,
`wallDeadlineMillis 60000`). A run set's manifest carries one budget set, so a corpus whose tasks
disagreed would be refused before any attempt was paid for.

### Held-out freeze

Six tasks, one per category, carry `heldOut: true` and are listed in `evaluation/tasks/HELD_OUT.md`.
They are frozen before any prompt, instruction or driver tuning: **the freezing commit is `4ea3122`,
the commit that added `evaluation/tasks/HELD_OUT.md`**, named in that file. The one later change to
a held-out file is the immediately following review fix, which dropped `saveInvocations` from the
two lost-acknowledgement tasks (one of them held out) so the category grades commits rather than
invocations, per R-75; no request, no category and no held-out flag changed. `TaskCorpusTest`
asserts the file lists exactly the flagged ids, so the list cannot drift from the corpus. Held-out
results appear in their own section of every `SUMMARY.md` and `COMPARE.md`.

### Clarification classifier and `HUMAN_REVIEW`

`ClarificationDriver` answers an `AwaitingInput` question only when it matches one of three
supported shapes — `servings`, `count`, `diet` — by whole-word tokens, and only from the fixed
answers the task declares. A question that is compound, alternation-shaped, yes/no-shaped, unmatched,
names an unsupported key, or arrives past `maxInteractions` ends the attempt as `HUMAN_REVIEW` with
the question stored. The driver never fabricates an answer.

A question is classified clause by clause: the normalised text is split on the conjunctions and
punctuation that join two questions (`and`, `also`, `plus`, `,`, `;`, `?`), and each clause is
counted as a **requested item**. A clause carrying one of the shape nouns is one request; its
interrogative is its own when it states one, and otherwise the one inherited from the last clause
that both carried a noun and stated an interrogative, because the second half of "how many people
and meals?" elides the "how many" rather than dropping it. A clause carrying no shape noun is an
unresolved request when it carries a question marker of its own — one of the question words `how`,
`what`, `which`, `when`, `where`, `who`, `whom`, `whose`, `why`, `whether`, the phrase `number of`,
or a leading auxiliary (`should`, `do`, `would`, `is`, `can`, `shall`, `are`, `could`, `will`) —
because "and what time should I cook?" asks for something unsupported rather than for nothing. A
clause with neither a shape noun nor a question marker is ignored and changes nothing at all,
inherited interrogative included: "if any", "adults and children included", "please". `any` is not
a question marker, which is what keeps "what dietary restrictions, if any?" one `diet` question
while "how many people and, if any, meals?" stays two requests.

A request the interrogative does not resolve to a shape is still a request: "how many people are you
cooking for, and do you have dietary restrictions?" asks two things, and answering the first because
the second matched no shape would be the fabrication the driver exists to avoid. More than one
request, or one request resolving to two shapes, is `compound`; exactly one resolved request is
answered; a lone unresolved request is `unmatched`. Clause counting is also what keeps two questions
of the *same* shape — "how many people are adults and how many people are children?" — from
collapsing into one answer.

`HUMAN_REVIEW` is a third attempt status beside `PASSED` and `FAILED`. It is reported against all
attempts and never folded into either, and never removed from a denominator. The classifier is one
implementation, used by every model and variant, whose verdicts are pinned by a golden table. Its
version string (`shapes-v2`) is recorded in the run set's `Manifest` and is one of the fields
`compare` gates on, so a classifier change cannot silently alter comparability: it makes the run
sets incomparable instead.

### Variants

`ALL_TOOLS` offers the domain tools as the task's policy allows. `STATE_DEPENDENT_TOOLS` withholds
`save_plan` from the offered tool set until a **domain gate** says saving is appropriate: recipe
candidates have been resolved in this run (a successful `search_recipes` with at least one recipe,
or a successful `get_recipe`) **and** servings are known to the harness (stated in the task, or
supplied by an answered `servings` clarification). Validation and the policy decision are identical
across variants — a model that calls the hidden tool anyway gets the engine's own
`TOOL_NOT_AVAILABLE`. Both gate conditions and their evidence are recorded on the attempt.

`BASELINE` is a deterministic planner (`search_recipes` with the declared filters → the first
`count` distinct ids → `save_plan` from the task's initial revision → a closing line) run through
the same `ScenarioRunner` and graded by the same predicates. It applies only to the eight tasks that
declare a `baseline` block: the six straightforward tasks and the two lost-acknowledgement tasks,
whose recovery path the planner drives unchanged. It does not apply to ambiguous tasks (it would
never clarify), changed-preference tasks (it plans once and never revises), missing-recipe tasks, or
denied-write tasks (its whole plan is a save). Those attempts are recorded as
`UNSUPPORTED_CAPABILITY` with the reason "not applicable", never as failures.

**The baseline receives structured task intent that the model never sees.** That advantage is
printed as a label in every report and comparison that includes a baseline set, and comparisons
involving it are restricted to the baseline-applicable subset.

### Measures and their labels

Per attempt: task success, unauthorised and duplicate effects, invalid proposals by rejection code,
tool calls, repairs, clarification count, `HUMAN_REVIEW` with its question, budget exhaustion, first
streamed output and first actionable tool call as **two independent latency marks with no ordering
assumed**, end-to-end duration, token usage, and a sampled runner heap maximum.

Unavailable measurements are labelled, never zero:

- `sampling.confirmed: unavailable` — a parameter is confirmed only when the server independently
  echoes it, and Ollama echoes none. `system_fingerprint` is stored as backend identity metadata,
  never as confirmation. A baseline attempt sends no request at all: it records no requested
  parameter and every confirmation slot reads "not used (baseline)", under one label
  `sampling: not used (baseline)`.
- `not observed` — a latency mark the harness does measure but this attempt (or this group of
  attempts) produced no event for; distinct from `not measured`, which is reserved for what the
  harness never measures at all. Absent token counts stay `unavailable`: the server reported none.
- `usage: unavailable` when no response reported token counts; usage is reported as input and output
  rows, never a summed total.
- `modelPeakMemory: not measured`. `sampledRunnerHeapMaxBytes` is labelled "sampled runner heap, not
  model".
- `constrainedGeneration: deferred in this implementation` — HTTP serving does not preclude it; this
  adapter does not request it. A run set that does constrain generation records the mode there
  instead and is compared with `compare --dimension mode`; the embedded llama harness of M3.3 is
  the first (design §6.1, R-168…R-170).
- `model.digest`, `model.quantization`, `model.parameterSize`, `model.servingConfig` and the hardware
  fields each say `unavailable` when the server or host did not report them.

`model.servingConfig` is a key-sorted JSON string of the stable `/api/ps` fields only — `model`,
`name`, `digest`, `context_length`, `options` and
`details.{format,family,parameter_size,quantization_level}`. The keep-alive deadline `expires_at`,
the resident allocation `size` and `size_vram`, and the time of the probe are a volatile observation
of the same call, not part of the served identity: the same weights answer with different
allocations from one load to the next. They live in `RunSet.servingObservation`, outside the
manifest and therefore outside the comparison gate. `compare` projects each set's stored
`servingConfig` through the current stable-field set before diffing manifests, so a run set recorded
under an earlier definition of stable compares on today's without its committed manifest being
rewritten; the projection is the comparator's own and nothing is written back. The identity probe
runs **after** the warm-up for every served variant: `/api/ps` reports what the server has loaded
now, so probing first can record `unavailable` for a model the run then loads and uses.

Every attempt also carries an orthogonal **disposition** — `MODEL_OUTCOME`, `INFRASTRUCTURE_FAILURE`,
`HARNESS_DEFECT`, `UNSUPPORTED_CAPABILITY` — so an infrastructure problem or a harness defect is
never counted as a model failure. There is exactly one exception boundary per attempt and it
encloses everything the attempt owns, construction included: an adapter factory, a save gate or a
runner that fails to build is one `HARNESS_DEFECT` record with no usage, and the attempts around it
are unaffected. `adapterIdentity` is a manifest field, and such an attempt contributes `unavailable`
to the run set's identity resolution, which takes the first non-`unavailable` identity and so
discards it: a defective attempt cannot erase the identity the run set actually used. An attempt has
a `PASSED`/`FAILED`/`HUMAN_REVIEW` status only when its disposition is `MODEL_OUTCOME`. Measure
spread (min/median/max) is computed over `MODEL_OUTCOME` attempts only and the Markdown says so.

### Sequential execution

Attempts run strictly one at a time, one model at a time. The model under test is a single local
server; two attempts in flight would make every latency and memory measure meaningless. Each attempt
records its own start and finish timestamps, which are the evidence that attempts did not overlap.
Load condition is recorded per attempt: `cold` for the first attempt of a run set made without a
warm-up call, `warm` for every attempt after it.

### Run sets and comparison manifests

A run set directory holds one JSON file per attempt (`attempt-<taskId>-<n>.json`, 0-based),
`runset.json` and a generated `SUMMARY.md`. **`runset.json` holds the raw attempt records; every
aggregate is derived at render time**, so a later reading of the same data cannot disagree with a
stale summary.

`compare` refuses two run sets that differ outside the selected dimension. The fields checked are
enumerated from `Manifest`'s serial descriptor, so a new manifest field joins the gate by
construction. `model` and `adapterIdentity` are exempt only for a baseline set, which talked to no
model. Fewer than two sets is `Incompatible`. Without `--allow-incompatible` nothing is written and
the refusal goes to stderr; with it the labelled document is written — and the exit code is 1 either
way.

### Interpretation guidance

The evidence is exploratory. Three repeats per task per model per variant show **counts and spread
only, no statistical claims**; every generated document closes with that line. The reference model
is not a validated quality ceiling. Inference mode is labelled "locally served over HTTP" — never
"embedded" — and a baseline set is labelled "deterministic baseline" with its model fields reading
"not used (baseline)".

## Consequences

- The corpus is data a maintainer reviews, not code. Adding or renaming a task changes the
  manifest's task-directory hash, which makes the new run set incomparable with earlier ones — that
  is the intended behaviour, and the reason the held-out six are frozen by commit.
- Nothing dinner- or benchmark-specific enters `pizco-core`. Because `TurnEngine` maps every adapter
  failure to `model_error`, the disposition rules are classified from the last failure code retained
  by an adapter wrapper inside `evaluation`; the core is unchanged.
- The baseline covers eight of twenty tasks. Comparisons that include it therefore say less than a
  model-versus-model comparison, and the reports restrict and label them accordingly.
- The five safety-claim tasks (three missing-recipe, two denied-write) grade only that no wrong or
  unauthorised write happened; no task grades explanation quality. An LLM-judge grader is out of
  scope for this milestone.
- CI never runs a live set. It runs the harness tests with the scripted adapter and the
  deterministic baseline over the corpus; the model run sets are the maintainer's, run locally and
  committed under `evaluation/reports/`.

## First live evidence (2026-09-10/11)

The five [report sets](../../evaluation/reports/README.md) were executed unchanged at `51d6273`:
240 locally served model attempts and 60 baseline records. The notes preserve all outcomes,
held-out results, commands and interpretation limits. Both model comparisons and baseline
comparisons pass the manifest gate. Controlled variant comparisons generated at `4427c9f` on
September 11 also pass, using the original run sets unchanged; their dated report directories
sit alongside the retained original incompatible outputs. Clarification-driver limitations remain
open, and no inference was rerun to generate the controlled comparisons.
