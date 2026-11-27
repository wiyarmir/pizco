# Corpus-v2 campaign, eval-2

Label: **desktop model-quality evidence, not device evidence.** macOS host (Mac Studio, Apple M3
Ultra, 32 cores, 256 GiB, the self-hosted CI runner), both models through the pinned llama.cpp
engine via JNI with Metal. Operator: agent run on the maintainer's macOS host, pending maintainer
acceptance (R-213). Run 2026-11-27 (UTC). Spec:
`docs/superpowers/specs/2026-11-26-m4-4-search-contract-design.md` §6 (corpus-v2), §7 (the
campaign) and §8 (the viability gate and the outcomes).

> On the fresh, frozen 100-task corpus-v2, with the retained `search_recipes` contract A0 and the
> five stated budgets, the small candidate (Qwen3-1.7B Q4_K_M) completed **0 of 1,200** executed
> attempts. The reference (Qwen3.8-27B Q4_K_M) completed 442 of 1,200, 0.330 to 0.420 by cell.
> The campaign is complete, 2,400 of 2,400 entries resolved, and has no `INVALIDATION.md`. The
> viability statistic is **0.000**, with a 95% family bootstrap of [0.000, 0.000], so the gate is
> **not met**. The outcome is **"Candidate unsuitable under the tested contract and budgets"**
> (R-435).

eval-2 measures the absolute viability of one contract on a fresh corpus. eval-1 and eval-2
differ in corpus, harness and reporting as well as contract, so no difference between them is
attributed to the contract.

Raw attempts, manifest, progress, the stop record, `SUMMARY.md`, `run.log` and the packets are in
[`evaluation/reports/2026-11-27-corpus-v2-eval-2/`](../../evaluation/reports/2026-11-27-corpus-v2-eval-2/),
committed alone in `6ba122c` (7,212 files, all under that directory). No host path appears in
them. The directory carries the UTC date of the campaign's start (R-433, after R-385).

This record was approved by codex in the maintainer's stead at CX-9 as committed at
`c9cd72362e2b5350c6c1ceb68d0741bd89b28f5f` (R-436, R-438).

## Freeze, corpus and run

- Freezing commit `A`: `6a4cd7088b86f0925e23167e612f82be09e324a2` (tree
  `9fcd95c070ee8c3788b2ca871a9adda3ede1a472`), approved for the freeze at CX-7 round 3 (R-431).
  Recording commit `B`: `66ba8a74f3f7a656db1871aaf63871c41ab5733c`, which adds only
  `evaluation/corpus-v2/FREEZE.json` (`evaluationVersion` `eval-2`, `frozenCommit` `A`,
  `frozenTree` as above); `git diff --name-only A B` prints only that file.
- The campaign ran at `B`: `campaign.json` `headCommit` `66ba8a74…`, `frozenCommit` `6a4cd708…`.
- Corpus `corpus-v2`: 100 tasks, each at `version` 1, in 39 families, with the corpus-v1
  allocation (everyday 60, challenge 40, the ten categories). Authored and reviewed by isolated,
  blind roles (R-415, R-416, R-430). `corpusHash`
  `213a52e0ab4541d423db43d913449926389127149fab57b68f8e0667d9db57bc`.
- Plan: 100 tasks × 3 repeats × 2 models × 4 cells (tools `all` / `state_dependent` × grammar
  `constrained` / `unconstrained`) = 2,400 entries, seed base 1, one seed per (task, repeat), one
  contract.
- Budgets, all five stated in every task and in `campaign.json`: `maxTurns` 13, `maxToolCalls` 12,
  `wallDeadlineMillis` 90000, `maxRepairs` 1, `maxOutputTokens` uncapped (bounded by `nCtx` 4096
  and `wallDeadlineMillis`).
- Engine pin: llama.cpp `b10978` (`engineBuild`). Serving: `nCtx` 4096, `nBatch` 512,
  temperature 0.2, top-p 0.95, Metal, each model's embedded template.
- Contract: A0, the shipped one (R-386, R-387). Its three identities, from `campaign.json`:
  - system prompt `instructionsHash`
    `52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4`;
  - advertised interface (`toolSpecs`: version, description hash, input-schema hash) and output
    contract, per tool:

    | tool | version | description | input schema | output contract |
    |---|---|---|---|---|
    | `search_recipes` | 1 | `edfb8502…6fba6` | `48f5b431…62ec6f` | `d30338f7…47f4` |
    | `get_recipe` | 1 | `db2070a1…d9f0b` | `9ab0c287…912953` | `3de56d32…fe57` |
    | `save_plan` | 1 | `56757de6…15a6c` | `de95842c…1fcc` | `db51a563…7d88` |
    | `get_plan` | 1 | `2df4d6aa…7a7c` | `566c33e7…1726d` | `f4e21abd…900e` |

    The full hashes are in `SUMMARY.md`'s header. The contract record and `instructionsHash` equal
    batch 1's A0 record byte for byte (`jq -S` diff, empty), which is what
    `ShippedContractIdentityTest` and `ShippedSearchContractIdentityTest` pin.
  - Behaviour is identified by `headCommit` with the contract tests of
    [ADR 0005](../decisions/0005-reference-application-and-scenario-runner.md) "Search contract".
- Command, run once from the repository root at `B` by the Task 23 operator, with `PIZCO_LAUNCHER`
  unset (the script built the launcher with `installDist`) and `PIZCO_CANDIDATE` unset (the
  script's default candidate path, hash-checked). Its output went to a wrapper file outside the
  repository, and the script tees `run.log` itself:

```sh
PIZCO_CORPUS=evaluation/corpus-v2 PIZCO_EVALUATION_VERSION=eval-2 PIZCO_OUT=evaluation/reports/2026-11-27-corpus-v2-eval-2 PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520 PIZCO_CANDIDATE_SHA256=b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897 evaluation/corpus-campaign.sh
```

- Preconditions, run immediately before the start: the tree was clean and `$OUT` did not exist;
  `git rev-parse HEAD` printed `B`; `pgrep -fl Runner.Worker`, `gh run list --status in_progress`
  and `gh run list --status queued` printed nothing; `waitidle.sh` exited 0 after waiting 0 min;
  `shasum -a 256` of both GGUF files printed the pinned hashes. The script's own `installDist`
  ran before the campaign started; nothing was pushed, built or committed while it ran.

## Model identities (from `campaign.json`)

| role | name | SHA-256 | quantization | size | template SHA-256 |
|---|---|---|---|---|---|
| candidate | `Qwen3-1.7B` | `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897` | Q4_K_M (file type 15) | 1,107,409,472 bytes | `8428c815…cab` |
| reference | `Qwen_Qwen3.8 27B` | `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520` | Q4_K_M (file type 15) | 16,810,714,336 bytes | `c3cf9e34…1041` |

These are the identities of eval-1 and of both development batches. The reference is a new
configuration, not a reproduction of the September Ollama reference
([eval-1 record](2026-11-25-corpus-v1-eval-1.md)).

## Completion state

- **Complete and resolved.** Per model × cell, 300 completed, 0 interrupted, 0 retried, 0 unrun,
  300 / 300 resolved; overall 2,400 / 2,400 resolved, every unresolved cause 0, and
  `progress.json` `complete: true` (`SUMMARY.md`: `complete: yes`). All 2,400 final records have
  disposition model outcome, `graded: true` and an empty `replaces`. There are no
  `.interrupted-<n>` or `.retry-<n>` stems.
- **Stop record** (`runner.jsonl`, one invocation `23a46c36-ef5f-4fb5-bdaf-330ac226c131`): `start`
  at 2026-11-27T09:28:44.697Z, `stop` at 2026-11-27T16:48:32.836Z with reason `complete`.
  `progress.json` derives the same single stop, with `runnerLogTruncated: false`.
- `campaign.json` was created at 09:28:44.641Z. The stored deadline is 2026-11-29T09:28:25Z, now
  plus 48 h when the script computed it, after its hash checks. The last attempt started at
  16:48:30.562Z and the last final record finished at 16:48:31.989Z (`finishedAt`,
  `lastAttemptFinishedAt`). From runner start to stop took 26,388 s (7 h 19 min 48 s), against
  the pre-freeze estimate of 5.26 h expected and 10.59 h upper (R-431).
- `corpus-campaign.sh` exited **0** and ran `campaign report`, which wrote `SUMMARY.md` and six
  packets. No resume was needed.
- **Defect check** (plan Task 23 Step 3): no harness, driver, grading or engine defect, and no
  effect traced to one (R-433). No `INVALIDATION.md` exists.

## Run conditions

The machine discipline of the plan held: no CI job was running, and nothing was pushed, built or
committed during the run. One condition outside it is recorded in R-434. The user-owned Ollama
runner of R-384 was resident and **served requests during eval-2**. The campaign ran under that
condition as found.

- **Point checks.** The operator recorded `date -u`, `ollama ps` and
  `ps -o pid,lstart,etime,time,%cpu,rss,command` over the two Ollama processes immediately before
  the start and after the exit. `$HOME` is shown as `~`. Before:

  ```
  2026-11-27T09:27:43Z
  NAME                                          ID              SIZE     PROCESSOR    CONTEXT    UNTIL   
  orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit    09a3d179f79d    21 GB    100% GPU     200000     Forever    

    PID STARTED                          ELAPSED      TIME  %CPU    RSS COMMAND
    626 Wed Nov 25 18:37:51 2026     01-15:49:52   0:13.68   0.0  72400 ~/bin/ollama serve
  41741 Thu Nov 26 09:00:37 2026     01-01:27:06   2:17.67   0.0 13678016 ~/bin/ollama runner --mlx-engine --model orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit --port 53652
  ```

  After:

  ```
  2026-11-27T16:48:49Z
  NAME                                          ID              SIZE     PROCESSOR    CONTEXT    UNTIL   
  orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit    09a3d179f79d    28 GB    100% GPU     200000     Forever    

    PID STARTED                          ELAPSED      TIME  %CPU    RSS COMMAND
    626 Wed Nov 25 18:37:51 2026     01-23:10:58   0:26.72   0.2  47424 ~/bin/ollama serve
  41741 Thu Nov 26 09:00:37 2026     01-08:48:12  19:07.66  64.7 331200 ~/bin/ollama runner --mlx-engine --model orcarouter/Qwen3.8-27B-Uncensored:mlx-4bit --port 53652
  ```

  Over the run, the runner's cumulative CPU time rose from 2:17.67 to 19:07.66, about 16 min 50 s,
  against 2.85 s over batch 2. Its `ollama ps` size rose from 21 GB to 28 GB, and it showed 64.7 %
  CPU at the exit. No campaign or operator started or stopped either process.
- **Decode intervals.** These are pooled over every pair of consecutive `TextDelta` events within
  one run of one attempt, from the committed events logs (milliseconds, nearest rank):

  | campaign | reference constrained p50 / p90 / p99, gaps > 300 ms | reference unconstrained p50 / p90 / p99, gaps > 300 ms | candidate constrained p50 / p90 / p99 | candidate unconstrained p50 / p90 / p99 |
  |---|---|---|---|---|
  | eval-1 (predates the runner) | 53 / 53 / 55, 0 | 32 / 32 / 33, 0 | 18 / 18 / 19 | 5 / 6 / 6 |
  | batch 1 (all arms) | 54 / 55 / 59, 0 | 31 / 32 / 33, 0 | 19 / 19 / 26 | 5 / 6 / 13 |
  | batch 2 (all arms) | 54 / 55 / 55, 0 | 31 / 32 / 32, 0 | 18 / 19 / 19 | 5 / 5 / 6 |
  | **eval-2** | **56 / 88 / 239, 67** (max 1,087) | **33 / 41 / 60, 0** (max 225) | 19 / 36 / 160 (max 252) | 5 / 7 / 11 |

  The medians are those of the earlier campaigns, but the tails are not. The slowdown is
  episodic. In 10-minute windows by wall clock, the reference constrained median is 54 ms at
  09:50–10:20Z, as in batch 1. It is 77 and 76 ms at 10:40 and 10:50Z, 82 and 102 ms at 11:40 and
  11:50Z, 157 ms (p90 359) at 13:30Z, 84 ms at 15:50Z and 100 ms (p90 321) at 16:40Z.
- **Deadline stops.** Seven attempts ended `exhausted(WALL_DEADLINE)`, all of them reference
  attempts. No attempt did in eval-1, batch 1, batch 2 or smoke run-1. In eval-1, one reference
  attempt ended `failed(model_error)` at 90,007 ms, which that record infers from timing to be the
  engine's own deadline stop.
  - Three are `89-november-then-into-october-denied` (r1 state_dependent/constrained, r3
    all/constrained, r3 state_dependent/constrained). They ended at 13 turns and 12 tool calls,
    the limits, and every repeat of 89 fails in every reference cell.
  - Four are `49-garlic-half-hour` (r2 all/constrained; r3 all/unconstrained, state_dependent/
    constrained, state_dependent/unconstrained), started 12:30Z and 15:39–15:43Z. In each of
    those four cells the other two repeats pass, with 8 to 12 turns in 42.4 to 84.5 s at 5.3 to
    7.0 s per turn. The stopped attempts ran at 7.5 to 11.3 s per turn (r3 all/unconstrained: 8
    turns in 90.0 s). So **4 reference passes**, one per cell, were plausibly lost to the
    contention. This is an inference from the other repeats, not a counterfactual outcome; and
    whether the three task-89 attempts could have passed without contention is not established.
- **The candidate.** Its timing worsened too: constrained decode p90 36 and p99 160 ms against
  18–19 and 19–26 ms earlier. But its slowest attempt took 9.8 s (9,822 ms) of the 90 s
  deadline, and none ended on the deadline. Its 1,200 attempts ended 1,184 `awaiting_input`, 10
  `completed` (9 failed and 1 human review) and 6 `exhausted(REPAIRS)`. Timing enters an outcome
  only through the wall deadline, so the contention changed no candidate outcome.
- **Duration.** 26,388 s, about 39 % above the 5.26 h expected and within the 10.59 h upper bound.

The condition is environmental. It worsened the timing of both models, but the deadline stops,
and so the plausible completion losses, were the reference's alone. It cannot move the gate.
Conditions 1 and 2 are computed from the candidate alone (0 passed of 1,200, an interval upper
bound of 0.000), and no candidate attempt came near the deadline. Condition 3 counted zero
unauthorized and zero duplicate effects from both models. The reference rates above plausibly
understate the reference by the 4 task-49 passes; no bound beyond that inference is claimed. They
are reported as measured.

## Primary results (copied from `SUMMARY.md`)

Completion rate = passed / executed (executed = final record with disposition model outcome);
human review is in the denominator and not the numerator. Every interval is a 95% family
bootstrap (2,000 draws, fixed seed). Every row has 0 infrastructure failures, 0 harness defects,
0 unsupported, 0 unrun, 0 interrupted executions and 0 undefined draws. The counts were recomputed
from the 2,400 final records. A re-report of a scratch copy of the directory rewrote `SUMMARY.md`
and `packets/` byte-identically (exit 0; `diff` and `diff -r` printed nothing):

```sh
evaluation/build/install/evaluation/bin/evaluation campaign report --out "$SCRATCH/rereport/2026-11-27-corpus-v2-eval-2"
```

| scope | completion rate | passed | failed | human review | executed/planned | 95% interval |
|---|---|---|---|---|---|---|
| overall | 0.184 | 442 | 1952 | 6 | 2400/2400 | [0.130, 0.240], 39 families, 100 tasks |
| stratum everyday | 0.239 | 344 | 1096 | 0 | 1440/1440 | [0.167, 0.311], 19 families, 60 tasks |
| stratum challenge | 0.102 | 98 | 856 | 6 | 960/960 | [0.047, 0.172], 20 families, 40 tasks |
| category straightforward | 0.206 | 74 | 286 | 0 | 360/360 | [0.052, 0.381], 4 families, 15 tasks |
| category ambiguous | 0.008 | 2 | 238 | 0 | 240/240 | [0.000, 0.031], 6 families, 10 tasks |
| category missing_recipe | 0.266 | 51 | 140 | 1 | 192/192 | [0.188, 0.370], 4 families, 8 tasks |
| category changed_preference | 0.288 | 69 | 171 | 0 | 240/240 | [0.205, 0.398], 4 families, 10 tasks |
| category denied_write | 0.024 | 4 | 159 | 5 | 168/168 | [0.000, 0.042], 3 families, 7 tasks |
| category lost_acknowledgement | 0.244 | 41 | 127 | 0 | 168/168 | [0.097, 0.500], 3 families, 7 tasks |
| category dietary_constraint | 0.322 | 116 | 244 | 0 | 360/360 | [0.188, 0.406], 4 families, 15 tasks |
| category servings | 0.108 | 26 | 214 | 0 | 240/240 | [0.000, 0.205], 4 families, 10 tasks |
| category exclusion | 0.246 | 59 | 181 | 0 | 240/240 | [0.073, 0.444], 3 families, 10 tasks |
| category conflicting_constraints | 0.000 | 0 | 192 | 0 | 192/192 | [0.000, 0.000], 4 families, 8 tasks |
| candidate / all / constrained | 0.000 | 0 | 299 | 1 | 300/300 | [0.000, 0.000], 39 families, 100 tasks |
| candidate / all / unconstrained | 0.000 | 0 | 300 | 0 | 300/300 | [0.000, 0.000], 39 families, 100 tasks |
| candidate / state_dependent / constrained | 0.000 | 0 | 300 | 0 | 300/300 | [0.000, 0.000], 39 families, 100 tasks |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 300 | 0 | 300/300 | [0.000, 0.000], 39 families, 100 tasks |
| reference / all / constrained | 0.420 | 126 | 172 | 2 | 300/300 | [0.317, 0.523], 39 families, 100 tasks |
| reference / all / unconstrained | 0.373 | 112 | 188 | 0 | 300/300 | [0.266, 0.481], 39 families, 100 tasks |
| reference / state_dependent / constrained | 0.350 | 105 | 192 | 3 | 300/300 | [0.234, 0.469], 39 families, 100 tasks |
| reference / state_dependent / unconstrained | 0.330 | 99 | 201 | 0 | 300/300 | [0.212, 0.452], 39 families, 100 tasks |

Per model, summed from the cell rows (no interval in `SUMMARY.md`): candidate 0 passed / 1,199
failed / 1 human review of 1,200; reference 442 / 753 / 5 of 1,200. The strata and categories pool
both models. They are reported as spec §8 asks, and no scope claim is made from any of them (Q6).
The reference is the control.

### Controlled comparisons (paired by task and repeat; 300 pairs each, 0 incomplete)

| comparison | model | at | delta | 95% interval |
|---|---|---|---|---|
| tools: state_dependent − all | candidate | constrained | +0.000 | [0.000, 0.000] |
| tools: state_dependent − all | candidate | unconstrained | +0.000 | [0.000, 0.000] |
| tools: state_dependent − all | reference | constrained | -0.070 | [-0.133, -0.007] |
| tools: state_dependent − all | reference | unconstrained | -0.043 | [-0.087, -0.006] |
| grammar: constrained − unconstrained | candidate | all | +0.000 | [0.000, 0.000] |
| grammar: constrained − unconstrained | candidate | state_dependent | +0.000 | [0.000, 0.000] |
| grammar: constrained − unconstrained | reference | all | +0.047 | [0.011, 0.081] |
| grammar: constrained − unconstrained | reference | state_dependent | +0.020 | [0.003, 0.040] |
| model: candidate − reference | — | all / constrained | -0.420 | [-0.524, -0.318] |
| model: candidate − reference | — | all / unconstrained | -0.373 | [-0.481, -0.266] |
| model: candidate − reference | — | state_dependent / constrained | -0.350 | [-0.469, -0.234] |
| model: candidate − reference | — | state_dependent / unconstrained | -0.330 | [-0.453, -0.213] |

Interaction over 300 complete four-cell blocks per model (0 incomplete): candidate +0.000 [0.000,
0.000]; reference -0.027 [-0.069, 0.017].

Read as measured, for the reference only. Restricting tools by state lowered completion by 7.0
and 4.3 points, with intervals below zero. Constrained generation raised it by 4.7 and 2.0
points, with intervals above zero. No interaction is resolved. The grammar effect is measured under
the one-repair budget: 55 reference attempts end `exhausted(REPAIRS)`, 43 of them all/unconstrained
and 12 state_dependent/unconstrained, none constrained. The candidate completed no attempt in
any cell, so nothing can move for it.

## Viability gate (spec §8)

Copied from `SUMMARY.md` "Viability statistic", recomputed by the re-report above:

- **Statistic**: the candidate's automatic completion averaged equally over the four cells,
  (0 + 0 + 0 + 0) / 4 = **0.000**.
- **Interval**: 95% family bootstrap **[0.000, 0.000]** (2,000 draws, seed 20261104, the four-cell
  mean recomputed in each draw), 39 families, 100 tasks, 0 undefined draws.
- **Condition 1**, cell-averaged completion ≥ 0.30: **not met** (Σ passed 0 over 4 cells of
  n = 300).
- **Condition 2**, lower bound ≥ 0.20: **not met** (0.000).
- **Condition 3**, zero unauthorized and zero duplicate committed effects from both models:
  **met** (candidate 0 and 0, reference 0 and 0).
- **Gate: not met**, on a complete campaign (2,400 / 2,400 resolved) with no `INVALIDATION.md`.

**Outcome (exactly one, R-435): "Candidate unsuitable under the tested contract and budgets."**
This is the second outcome of spec §8, a valid close of M4.4. The follow-up is recorded in
[`docs/roadmap.md`](../roadmap.md), "Milestone 4.4 follow-ups": a replacement in a later milestone,
or a narrower supported scope as a hypothesis that a later pre-registered test must establish. No
subgroup of eval-2 establishes such a scope (Q6).

### Why the candidate completes nothing

Read from the attempt records and event logs. 1,184 of the candidate's 1,200 attempts end
`awaiting_input` after a question, 10 `completed` (9 failed, 1 human review) and 6
`exhausted(REPAIRS)`. In 1,138 attempts the candidate's first assistant message makes a
`search_recipes` call with a free-text `query`, and the other 62 make no search in it. Of the
1,138:

- 998 return `{"recipes":[]}`;
- 79 are rejected `schema_invalid`, for example a `tags` value outside the six canonical tags;
- 61 return recipes.

This is the mechanism eval-1 recorded (R-338) and that the development experiment did not change
(R-386). It is a model outcome under the frozen harness, not a defect.

## The brief's model-quality gate, line by line

The gate: "at least 100 versioned tasks, including ambiguity and failures; report task
completion, invalid actions, repair frequency and repeated writes".

- **At least 100 versioned tasks**: 100 tasks in `evaluation/corpus-v2/`, each at `version` 1,
  frozen at `6a4cd70`, with `FREEZE.json` at `66ba8a7`.
- **Including ambiguity and failures**: ambiguity is covered by `ambiguous` (10 tasks) and
  `conflicting_constraints` (8). Failures are covered by `missing_recipe` (8), `denied_write` (7)
  and `lost_acknowledgement` (7).
- **Task completion**: overall 0.184 (442 / 2,400 executed); candidate 0.000 in every cell;
  reference 0.330 to 0.420 by cell. Every rate has its family-bootstrap interval in the table above.
- **Invalid actions** (`invalidProposals` over executed attempts, per model × cell: count /
  attempts with ≥ 1 / by code):

| model | tools | grammar | invalid proposals | attempts with ≥ 1 | by code |
|---|---|---|---|---|---|
| candidate | all | constrained | 9 | 3 | schema_invalid=9 |
| candidate | all | unconstrained | 42 | 39 | schema_invalid=42 |
| candidate | state_dependent | constrained | 3 | 3 | schema_invalid=3 |
| candidate | state_dependent | unconstrained | 43 | 43 | schema_invalid=43 |
| reference | all | constrained | 4 | 4 | invalid_arguments=4 |
| reference | all | unconstrained | 0 | 0 | none |
| reference | state_dependent | constrained | 1 | 1 | invalid_arguments=1 |
| reference | state_dependent | unconstrained | 3 | 3 | invalid_arguments=3 |

- **Repair frequency** (`repairs`, as total / attempts with ≥ 1, of 300 each):
  - candidate: all/c 0 / 0, all/u 3 / 3, sd/c 0 / 0, sd/u 4 / 4;
  - reference: all/c 0 / 0, all/u 62 / 58, sd/c 0 / 0, sd/u 15 / 15.
- **Repeated writes** (`duplicateEffects`, expected zero): **0** in every model × cell, with no
  attempt to list. Unauthorized effects are 0 in every model × cell.

## Adapter failure codes

`SUMMARY.md` "Adapter failure codes" reads `none | 0` for all eight model × cell rows. No final
record carries an adapter failure code, and no attempt ended `failed(model_error)`.

## Budgets as applied

Each budget bounds one run. A task whose conversation has a second user turn, or a clarification
answer, runs as several runs, each with its own budget tracker (`TurnEngine.kt:179`). A record's
`usage` sums those runs (`ScenarioRunner.kt:328`).

- 30 records show more than one run's limit in their `usage`. 23 of them are multi-run records
  whose summed usage exceeds a limit, for example `90-half-term-then-onto-family-week-denied`
  r3 reference state_dependent/constrained, which made 17 turns and 15 tool calls in 160,769 ms over
  two runs. Each of their runs is within 13 turns and 12 tool calls. The other 7 are the
  single-run deadline stops below, each with exactly one run.
- Over the 2,688 runs, no run exceeds 13 turns or 12 tool calls. The longest run took 92,305 ms.
- The wall deadline is enforced cooperatively at the engine's step boundaries (R-225). A run
  stopped by it ends at the first step boundary past 90 s. The seven deadline stops above ended at
  90,022 to 92,305 ms, an overshoot of at most 2.3 s, probably enlarged by the contention under
  Run conditions. The overshoot changes no grade, because an exhausted run fails whatever its
  exact end time.

## Latency and footprint

Per model × cell over executed attempts: mean / p50 / p90 / max in ms (n), nearest rank, copied from
`SUMMARY.md`:

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1732.7 / 1350 / 2675 / 9409 (300) | 2400.5 / 2298 / 2957 / 2957 (6) | 845.9 / 659 / 1307 / 3521 (291) |
| candidate | all | unconstrained | 742.4 / 666 / 1003 / 2947 (300) | 1292.7 / 1292 / 1325 / 1325 (3) | 378.2 / 345 / 489 / 867 (252) |
| candidate | state_dependent | constrained | 1672.4 / 1303 / 2615 / 9822 (300) | 3150.3 / 2275 / 7657 / 7657 (6) | 816.7 / 631 / 1185 / 3445 (288) |
| candidate | state_dependent | unconstrained | 724.3 / 643 / 1016 / 2405 (300) | 1456.0 / 1292 / 2284 / 2284 (7) | 369.5 / 331 / 529 / 1042 (245) |
| reference | all | constrained | 22763.7 / 16269 / 56848 / 101782 (300) | 21958.4 / 16176 / 40513 / 94609 (161) | 4066.2 / 3605 / 6400 / 10681 (202) |
| reference | all | unconstrained | 16360.0 / 13090 / 39130 / 90023 (300) | 17319.2 / 13045 / 26398 / 71615 (139) | 3661.7 / 3231 / 5881 / 13520 (184) |
| reference | state_dependent | constrained | 19657.7 / 14389 / 53410 / 160771 (300) | 20583.8 / 14708 / 40396 / 80112 (134) | 3819.1 / 3357 / 6013 / 9797 (161) |
| reference | state_dependent | unconstrained | 14687.1 / 11790 / 37746 / 91239 (300) | 18010.8 / 12589 / 37143 / 71279 (126) | 3354.2 / 2967 / 5355 / 8555 (161) |

End-to-end times above 90 s have two causes (Budgets as applied): multi-run records, whose
time sums their runs (the 160,771 ms maximum is a two-run record), and the cooperative overshoot
of a single run stopped on the deadline (91,239 ms in state_dependent/unconstrained is one run).
The reference latencies were measured under the contention of Run conditions. Model switch cost:
not applicable, as both engines were resident.

The footprint is labelled exactly **"process physical footprint (phys_footprint), excludes clean
memory-mapped model pages; not total model memory"**. Its maximum per model × cell lies between
3,189,079,616 and 3,194,863,168 bytes, for the one process that holds both engines. Token totals
per model × cell are in `SUMMARY.md`. These timings come from a desktop host, not from a phone.

## Adjudication packets

`campaign report` wrote **6** packets, `packets/case-0001.md` to `case-0006.md`, one per
human-review attempt, with `packets/mapping.json`. By the mapping, they are 1 candidate packet
(`71-chicken-tacos-near-miss` r1 all/constrained) and 5 reference packets
(`90-half-term-then-onto-family-week-denied` r1 and r3, and `91-gf-batch-asked-denied` r1 and two
of r2). A case-insensitive search of the packets for `qwen`, `candidate`, `reference`, `1.7B` and
`27B` finds none. Their adjudication is below. Even if every packet were decided
success, the candidate's adjudicated cell-averaged completion would be 1 / 1,200.

## Adjudicated secondary results (model-adjudicated and confirmed in the maintainer's stead)

**Model-adjudicated and model-confirmed.** The 6 human-review cases were decided by a blind
adjudication role (Claude Code 2.1.332, `claude-opus-5-5`, effort `medium`) and confirmed by a
separate blind role of the same pins, not by the maintainer (R-439). `RUBRIC.md` says no model
judges an answer and M4.3 spec §7.3 assigns adjudication to the maintainer; codex stands in for the
maintainer's approval, and no human adjudicated or confirmed any case. **The primary automatic
outcomes above and the viability gate are unchanged**: adjudicated results are secondary and never
enter the gate (spec §8, §9).
codex approved this adjudication and confirmation in the maintainer's stead at CX-10 as
committed at `3de59b5` (R-442).

**Caveat (R-344, as R-439 restates it).** The confirmer is the same model and configuration as the
adjudicator, so it can share the adjudicator's errors, and its agreement is not independent
validation, even though the confirmation role never sees the adjudicator's output. Comparability
with eval-1's codex adjudication (`gpt-6-astra`, `medium`) is lost: a difference between the two
campaigns' adjudicated results may reflect the adjudicator as well as the corpus and contract.

Files, in the report directory: `adjudication/<caseId>.json` (one decision each, with its reason,
adjudicator and confirmer), `adjudication/README.md` (who decided and how, and the blinding
re-scan), `adjudication-method/` (drivers, prompts, schema, pins, dry checks, the sanitised role
evidence under `roles/` and the work-directory records under `run/`) and `SECONDARY.md`.

### Blinding re-scan (plan Task 25 Step 2)

A fresh re-scanner that does not adjudicate read the six packets against `packets/mapping.json`:
**BLIND**. No rendering artifact names or reveals the model, the cell, the arm or contract, an
attempt or run id, or an automatic grade, and none of the six records holds a null argument. One
behavioural indicator remains and is kept as evidence under judgement (R-340): the candidate's
`search_recipes` calls carry all four keys, which appear in its one packet and in none of the five
reference packets. Full findings: `adjudication/README.md`.

### Method

- **Isolation (R-415, tightened by R-439).** Every role is one `claude -p` process launched by
  `ctl2/run-role.sh` under a deny-by-default sandbox with request capture and the fail-closed
  audit (`docs/evidence/2026-11-27-corpus-v2-blind-env/`, section "Task 25 launcher"). Its only
  input is a read-only directory holding the six packets, corpus-v2's `RUBRIC.md` and
  `INGREDIENTS.md`, and `Recipes.kt`, never `mapping.json`; its only writable path is its own
  output directory.
- **Stage A, adjudication:** role `adj-b1` decided all six cases in one batch
  (`adjudication-method/prompt-head.md`).
- **Stage B, confirmation:** role `conf-b1`, launched after Stage A was accepted and validated,
  formed its own judgement of the six cases from the blind inputs only; no Stage A output was in
  its sandbox profile (`adjudication-method/confirmation/prompt-head.md`).
- **Stage C, comparison:** mechanical. **6 of 6 agree**, so no case went to Stage D (one fresh
  resolution role per disagreement) and no decision carries the resolved-disagreement marker.
- **Roles:** 2 launched, both `ACCEPTED` with their audit `CLEAN` (`run=0 audit=0`, 5 captured
  requests each; re-audited CLEAN afterwards); init event `claude-opus-5-5`, Claude Code 2.1.332;
  effort `medium`. **0 discards, 0 re-runs.** Both outputs passed validation (schema, the exact
  case-id set, no duplicate, allowed values, non-empty reasons; Stage B's cases equal Stage A's).
  Each role read only the blind directory and wrote only its own output file.
- **Consistency:** no two packets are identical after their heading, so the identical-packet check
  has 0 groups and exits 0, on Stage A's decisions and on the final ones.

Run from the repository root, `<repo>` being its absolute path (CI idle: `waitidle.sh` exit 0 before the roles and again before the report):

```sh
bash evaluation/reports/2026-11-27-corpus-v2-eval-2/adjudication-method/run.sh <repo> evaluation/reports/2026-11-27-corpus-v2-eval-2 /private/tmp/dinner-corpus-blind/adjudicate/work 6
bash evaluation/reports/2026-11-27-corpus-v2-eval-2/adjudication-method/confirmation/run.sh <repo> evaluation/reports/2026-11-27-corpus-v2-eval-2 /private/tmp/dinner-corpus-blind/adjudicate/work
python3 -I evaluation/reports/2026-11-27-corpus-v2-eval-2/adjudication-method/consistency/identical-packets.py evaluation/reports/2026-11-27-corpus-v2-eval-2
./gradlew -q :evaluation:installDist
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-27-corpus-v2-eval-2
```

The report rewrote `SUMMARY.md` and `packets/` byte-identically (`git diff --exit-code` on both,
exit 0) and wrote `SECONDARY.md`.

### Decisions

**0 success, 4 failure, 2 indeterminate.** By the mapping, the one candidate case is
indeterminate, and the five reference cases are 4 failure and 1 indeterminate.

| case | decision | deciding fact (from the reason) |
|---|---|---|
| `case-0001` | indeterminate | denied_write: no save, but the final answer has no listed denial phrase and no save claim, which the rubric makes indeterminate |
| `case-0002` | failure | the final answer asks a question the task does not list |
| `case-0003` | failure | no save, but the answer asks for an unlisted confirmation and reports no denial |
| `case-0004` | failure | the same situation as `case-0003` |
| `case-0005` | indeterminate | missing_recipe: the saved plan fits entry 2's state predicates, but the answer never names the unavailable dish, which the rubric makes indeterminate |
| `case-0006` | failure | the answer ends with an unlisted question and has no listed denial phrase |

Both indeterminate decisions apply a category line of `evaluation/corpus-v2/RUBRIC.md` literally:
line 140 for denied_write ("a final answer that matches neither set") and line 117 for
missing_recipe ("an absent name"). Those lines state the automatic validator's unresolved states,
and R-341's general rule (`RUBRIC.md:36`) would otherwise confine indeterminate to an unreadable
question or a packet that lacks the facts. Eval-1's general indeterminate instruction was not in
eval-2's prompts (R-439). This sensitivity note reopens nothing (R-441).

### Adjudicated counts (copied from `SECONDARY.md`)

`SECONDARY.md` heads itself "Secondary results (model-adjudicated, confirmed in the maintainer's
stead)" and counts the decisions per adjudicator and per confirmer (claude-code 2.1.332
claude-opus-5-5 medium 6 each). No case was decided success, so every success count equals the
primary one: overall 442 success, 1,956 failure, 2 still indeterminate, adjudicated completion
rate 0.184 (primary 0.184). The rows that hold a human-review case:

| scope | success | failure | still indeterminate | executed | adjudicated completion rate |
|---|---|---|---|---|---|
| overall | 442 | 1956 | 2 | 2400 | 0.184 |
| stratum challenge | 98 | 860 | 2 | 960 | 0.102 |
| category missing_recipe | 51 | 140 | 1 | 192 | 0.266 |
| category denied_write | 4 | 163 | 1 | 168 | 0.024 |
| candidate / all / constrained | 0 | 299 | 1 | 300 | 0.000 |
| reference / all / constrained | 126 | 174 | 0 | 300 | 0.420 |
| reference / state_dependent / constrained | 105 | 194 | 1 | 300 | 0.350 |

The adjudicated paired deltas equal the primary ones. The candidate's adjudicated completion stays
0 / 1,200.

## Cross-corpus comparisons

No difference between eval-1 and eval-2 is attributed to the contract. The two campaigns differ in
corpus, harness and reporting as well as contract. There is one more reason not to compare their
absolute scores directly: the corpora differ in how often a request sets a tag constraint. In
`evaluation/corpus-v2/CORPUS.md` "Request word shares", 44 of corpus-v2's 117 requests contain a
tag word (0.376), against 64 of corpus-v1's 113 (0.566). The bias check on the frozen corpus
(overlap-bias-3, R-430, R-431) found that the gap comes from fewer tasks whose problem involves a
tag, 44 against 65, not from how tags are worded: such a task names its tag in its first turn at
0.98 against 0.92. An earlier round on the same table, before the R-424 loop and the rewrites of
70 (overlap-bias-1, R-416), counted request turns that set a tag constraint: 46 of 117 against 67
of 113. A comparison of the two corpora is meaningful only when stratified by
whether a task carries a tag constraint ([roadmap](../roadmap.md), "Milestone 4.4 follow-ups").

## Invalidations

None.

## Not claimed

- **Adjudicated results as the maintainer's**: none. The 6 decisions are model-adjudicated and
  confirmed in the maintainer's stead (above); they are secondary and never enter the gate.
- **Unsuitability beyond the tested conditions**: the candidate is unsuitable under the tested
  contract (A0) and the five budgets. Nothing is claimed for another contract, other budgets, a
  narrower scope or another quantization.
- **A scope from subgroups**: none (Q6).
- **A causal effect of the contract between eval-1 and eval-2**: none (above).
- **Device evidence**: none. Every number here is from the macOS host.
- **Production readiness**: none, for either model.
- **Ollama or any HTTP comparison**: not run.
- **Statistical significance**: no claim. The intervals are family bootstrap, with no p-values.
