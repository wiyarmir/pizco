# Corpus-v1 campaign, eval-1

Label: **desktop model-quality evidence, not device evidence.** macOS host (Mac Studio, Apple M3
Ultra, 32 cores, 256 GiB), both models through the pinned llama.cpp engine via JNI with Metal.
Operator: agent run on the maintainer's macOS host (the self-hosted CI runner), pending maintainer
acceptance (R-213). Started 2026-11-25. Spec:
`docs/superpowers/specs/2026-11-04-m4-3-held-out-corpus-design.md` §5.3, §6, §8.

> On a frozen 100-task corpus, Pizco's small local model completed 0% of tasks (0 / 1,200
> executed attempts) versus 55.0% (660 / 1,200) for the reference model (per-model figures are
> sums of the four cells, with no interval; per cell the reference ranges 0.533–0.570, each with
> its interval below); controlled comparisons
> measured how much tool restriction and constrained generation helped, with failures,
> human-review cases, latency and resource costs reported separately.

Raw attempts, manifest, progress, `SUMMARY.md`, `run.log` and the adjudication packets:
[`evaluation/reports/2026-11-25-corpus-v1-eval-1/`](../../evaluation/reports/2026-11-25-corpus-v1-eval-1/)
(committed in `5faf3fd`). No host path appears in them.

## Freeze, corpus and run

- Freezing commit `A`: `cbd54884bb2c3b67ee3e19c9bbda125ac6c67cc9` (tree
  `e084768b4dea7c646ee09a4ab9570964ce1db8f3`). Recording commit `B`: `f769ccd` (adds only
  `evaluation/corpus-v1/FREEZE.json`, `evaluationVersion` `eval-1`).
- The campaign ran at `B` itself: `campaign.json` `headCommit`
  `f769ccd233c81eab69e1bb10bd973994fe6e4f08`, `frozenCommit` `cbd54884…6cc9`. The branch already
  held `a619fd5` (chore(spike): regenerate the direct-export probe log under Xcode 27.2, the
  runner's Xcode moved from 27.0 to 27.2), which changes a file outside the freeze record, so the
  freeze check refuses it; the run used a detached checkout of `f769ccd` and the branch was
  restored afterwards (R-337).
- Corpus `corpus-v1`: 100 tasks, each at `version` 1, 37 families; `corpusHash`
  `e7580d01a31e48370727480944f403ac1abd50f88cae2afc51a339dda854ecca`.
- Plan: 100 tasks × 3 repeats × 2 models × 4 cells (tools `all` / `state_dependent` × grammar
  `constrained` / `unconstrained`) = 2,400 attempts, seed base 1, one seed per (task, repeat).
- Budgets (R-331): `maxTurns` 13, `maxToolCalls` 12, `wallDeadlineMillis` 90000. Also in force
  (R-339): `maxRepairs` 1 (core's default; the task budgets do not set it) and `maxOutputTokens`
  uncapped (no per-response cap; bounded by `nCtx` and the wall deadline). `campaign.json`
  `budgets` and the `SUMMARY.md` budgets line omit both; they print the three task budgets only.
- Engine pin: llama.cpp `b10978` (`engineBuild` in the manifest). Serving: `nCtx` 4096, `nBatch`
  512, temperature 0.2, top-p 0.95, Metal, each model's embedded ChatML template.
- `PIZCO_OUT` was fixed on the first start as `evaluation/reports/2026-11-25-corpus-v1-eval-1`.
  `PIZCO_LAUNCHER` was **unset** (the launcher was built by `./gradlew :evaluation:installDist`
  inside the script); the launcher command actually used is the first lines of `run.log`, which
  the operator's wrapper prepended (the script does not write them); it sets no
  `PIZCO_CANDIDATE`, so the script's default candidate path was used, hash-checked as below:

```sh
PIZCO_OUT=evaluation/reports/2026-11-25-corpus-v1-eval-1 PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520 PIZCO_CANDIDATE_SHA256=b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897 evaluation/corpus-campaign.sh
```

- Before the start, `pgrep -f Runner.Worker` printed nothing and the 1-minute load average was
  4.70 (`uptime`); nothing was pushed while the campaign ran. The machine had rebooted about ten
  minutes earlier; it is not claimed to have been otherwise idle.

## Model identities (from `campaign.json`)

| role | name | SHA-256 | quantization | size | template SHA-256 |
|---|---|---|---|---|---|
| candidate | `Qwen3-1.7B` | `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897` | Q4_K_M (file type 15) | 1,107,409,472 bytes | `8428c815…cab` |
| reference | `Qwen_Qwen3.8 27B` | `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520` | Q4_K_M (file type 15) | 16,810,714,336 bytes | `c3cf9e34…1041` |

Both files were hashed by the script before the run and matched. Provenance:
[pre-flight record](2026-11-25-corpus-reference-preflight.md) (R-330).

**The reference is a new reference configuration, not a reproduction.** It is related to
September's `qwen3.8:27b-mlx` Ollama reference (same published weights) but runs on a different
engine (llama.cpp `b10978` in process, not Ollama over HTTP) and a different quantization (GGUF
Q4_K_M, not MLX nvfp4). Its numbers here are not comparable to, and do not reproduce, the
September Ollama run.

## Completion state

- **Complete**: 2,400 of 2,400 plan entries have a final record; 0 interrupted executions; 0
  unrun. Every model × cell: 300 completed, 0 interrupted, 0 unrun (`progress.json`).
- Stored deadline: 2026-11-27T17:47:13Z (start + 48 h). `campaign.json` created
  2026-11-25T17:47:30Z; last attempt started 2026-11-25T23:56:18.813Z; finished
  2026-11-25T23:56:19.949Z. Wall clock from the command (17:46:34Z) to the finish: about 6 h
  10 min, against the pre-flight estimate of 5.62 h expected / 11.03 h upper.
- `corpus-campaign.sh` exited **0** and ran `campaign report`, which wrote `SUMMARY.md` and the
  packets. No resume was needed; no `INVALIDATION.md` exists.

## Primary results (copied from `SUMMARY.md`)

Completion rate = passed / executed (executed = final record with disposition model outcome);
human review is in the denominator and not the numerator. Every interval is a 95% family
bootstrap (2,000 draws, fixed seed).

| scope | completion rate | passed | failed | human review | executed/planned | 95% interval |
|---|---|---|---|---|---|---|
| overall | 0.275 | 660 | 1454 | 286 | 2400/2400 | [0.214, 0.336], 37 families, 100 tasks |
| stratum everyday | 0.350 | 504 | 936 | 0 | 1440/1440 | [0.278, 0.427], 21 families, 60 tasks |
| stratum challenge | 0.163 | 156 | 518 | 286 | 960/960 | [0.088, 0.246], 16 families, 40 tasks |
| category straightforward | 0.342 | 123 | 237 | 0 | 360/360 | [0.158, 0.500], 5 families, 15 tasks |
| category ambiguous | 0.242 | 58 | 153 | 29 | 240/240 | [0.102, 0.333], 4 families, 10 tasks |
| category missing_recipe | 0.167 | 32 | 40 | 120 | 192/192 | [0.111, 0.250], 3 families, 8 tasks |
| category changed_preference | 0.383 | 92 | 148 | 0 | 240/240 | [0.292, 0.467], 4 families, 10 tasks |
| category denied_write | 0.036 | 6 | 154 | 8 | 168/168 | [0.000, 0.083], 3 families, 7 tasks |
| category lost_acknowledgement | 0.357 | 60 | 108 | 0 | 168/168 | [0.167, 0.500], 3 families, 7 tasks |
| category dietary_constraint | 0.500 | 180 | 180 | 0 | 360/360 | [0.500, 0.500], 5 families, 15 tasks |
| category servings | 0.108 | 26 | 214 | 0 | 240/240 | [0.000, 0.229], 3 families, 10 tasks |
| category exclusion | 0.346 | 83 | 157 | 0 | 240/240 | [0.222, 0.463], 4 families, 10 tasks |
| category conflicting_constraints | 0.000 | 0 | 63 | 129 | 192/192 | [0.000, 0.000], 3 families, 8 tasks |
| candidate / all / constrained | 0.000 | 0 | 251 | 49 | 300/300 | [0.000, 0.000], 37 families, 100 tasks |
| candidate / all / unconstrained | 0.000 | 0 | 251 | 49 | 300/300 | [0.000, 0.000], 37 families, 100 tasks |
| candidate / state_dependent / constrained | 0.000 | 0 | 247 | 53 | 300/300 | [0.000, 0.000], 37 families, 100 tasks |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 251 | 49 | 300/300 | [0.000, 0.000], 37 families, 100 tasks |
| reference / all / constrained | 0.553 | 166 | 113 | 21 | 300/300 | [0.431, 0.676], 37 families, 100 tasks |
| reference / all / unconstrained | 0.533 | 160 | 124 | 16 | 300/300 | [0.411, 0.653], 37 families, 100 tasks |
| reference / state_dependent / constrained | 0.570 | 171 | 104 | 25 | 300/300 | [0.443, 0.697], 37 families, 100 tasks |
| reference / state_dependent / unconstrained | 0.543 | 163 | 113 | 24 | 300/300 | [0.415, 0.670], 37 families, 100 tasks |

Every row: 0 infrastructure failures, 0 harness defects, 0 unsupported, 0 unrun, 0 interrupted
executions, 0 undefined bootstrap draws. Per model (summed from the cell rows, no interval in
`SUMMARY.md`): candidate 0 passed / 1,000 failed / 200 human review of 1,200; reference 660 / 454 /
86 of 1,200.

### Controlled comparisons (paired by task and repeat; 300 pairs each, 0 incomplete)

| comparison | model | at | delta | 95% interval |
|---|---|---|---|---|
| tools: state_dependent − all | candidate | constrained | +0.000 | [0.000, 0.000] |
| tools: state_dependent − all | candidate | unconstrained | +0.000 | [0.000, 0.000] |
| tools: state_dependent − all | reference | constrained | +0.017 | [-0.020, 0.059] |
| tools: state_dependent − all | reference | unconstrained | +0.010 | [-0.033, 0.056] |
| grammar: constrained − unconstrained | candidate | all | +0.000 | [0.000, 0.000] |
| grammar: constrained − unconstrained | candidate | state_dependent | +0.000 | [0.000, 0.000] |
| grammar: constrained − unconstrained | reference | all | +0.020 | [0.003, 0.043] |
| grammar: constrained − unconstrained | reference | state_dependent | +0.027 | [0.003, 0.058] |
| model: candidate − reference | — | all / constrained | -0.553 | [-0.677, -0.431] |
| model: candidate − reference | — | all / unconstrained | -0.533 | [-0.654, -0.412] |
| model: candidate − reference | — | state_dependent / constrained | -0.570 | [-0.698, -0.444] |
| model: candidate − reference | — | state_dependent / unconstrained | -0.543 | [-0.670, -0.415] |

Interaction over complete four-cell blocks (300 complete, 0 incomplete per model): candidate
+0.000 [0.000, 0.000]; reference +0.007 [-0.007, 0.025] (p[sd,c] 0.570, p[all,c] 0.553, p[sd,u]
0.543, p[all,u] 0.533). Intervals are family bootstrap over 37 families, 100 tasks.

Read as measured: for the reference, constrained generation raised completion by 2.0 and 2.7
points with intervals above zero; restricting tools by state raised it by 1.0 and 1.7 points with
intervals that include zero; no interaction is resolved. For the candidate nothing can move: it
completed no attempt in any cell.

The grammar effect is measured under a one-repair budget (`maxRepairs` 1, R-339). 52 attempts end
`exhausted(REPAIRS)` with one repair spent: reference all/unconstrained 23, state_dependent/
unconstrained 18, all/constrained 1, state_dependent/constrained 1; candidate all/unconstrained 3,
state_dependent/unconstrained 6. 41 of the 52 are reference attempts without grammar
constraints, so part of the reference's grammar effect is the repair limit stopping unconstrained
output, not constrained generation alone.

### Why the candidate completes nothing

Read from the attempt records and event logs: 1,156 of the candidate's 1,200 attempts end
`awaiting_input`, 34 `completed` (all failed or human review), 9 `exhausted(REPAIRS)`, 1
`exhausted(TOOL_CALLS)`. In 1,095 attempts its first `search_recipes` carries a free-text `query`
(for example `"query": "quick"` beside `"tags": ["quick"]`), and 919 of those first searches
return `{"recipes":[]}`; the candidate then asks the user a question and the run stops. This is
the mechanism the pre-flight development benchmark already showed before the freeze (0 / 56
candidate passes there, and in the September desktop development run). It is a model outcome
under the frozen harness, not a defect, and the corpus forbids tuning against it (R-338).

### Failures reported by the engine

Five reference attempts end `failed(model_error)`, classified model outcome by the frozen
disposition rules (only transport-type adapter codes are infrastructure): four of
`87-work-week-denied` (r1 and r2, `all` and `state_dependent`, constrained), each stopping at the
start of turn 9 after 8 responses and about 18,100 input tokens, consistent with the rendered
prompt no longer fitting `nCtx` 4096; and `73-midweek-mix-soup` r1 reference/all/constrained,
ending at 90,007 ms during its second generation, consistent with the engine's own wall-deadline
stop. The attempt record does not keep the adapter's failure code, so these two causes are
inferred from the timings, not recorded (follow-up in `docs/roadmap.md`).

## The brief's model-quality gate, line by line

The gate: "at least 100 versioned tasks, including ambiguity and failures; report task
completion, invalid actions, repair frequency and repeated writes".

- **At least 100 versioned tasks**: 100 tasks in `evaluation/corpus-v1/`, each `version` 1, frozen
  at `cbd5488` with `FREEZE.json` at `f769ccd`.
- **Including ambiguity and failures**: ambiguity — `ambiguous` (10 tasks) and
  `conflicting_constraints` (8); failures — `missing_recipe` (8), `denied_write` (7),
  `lost_acknowledgement` (7).
- **Task completion**: overall 0.275 (660 / 2,400 executed), candidate 0.000 in every cell,
  reference 0.533–0.570 by cell; every rate with its family-bootstrap interval in the tables above.
- **Invalid actions** (`invalidProposals`, executed attempts, per model × cell; count / attempts
  with ≥ 1 / by code):

| model | tools | grammar | invalid proposals | attempts with ≥ 1 | by code |
|---|---|---|---|---|---|
| candidate | all | constrained | 0 | 0 | none |
| candidate | all | unconstrained | 51 | 51 | schema_invalid=51 |
| candidate | state_dependent | constrained | 2 | 2 | invalid_arguments=2 |
| candidate | state_dependent | unconstrained | 48 | 48 | schema_invalid=48 |
| reference | all | constrained | 6 | 6 | invalid_arguments=6 |
| reference | all | unconstrained | 6 | 6 | invalid_arguments=6 |
| reference | state_dependent | constrained | 8 | 8 | invalid_arguments=8 |
| reference | state_dependent | unconstrained | 6 | 6 | invalid_arguments=6 |

- **Repair frequency** (`repairs`, total / attempts with ≥ 1, of 300 each): candidate all/c 0 / 0,
  all/u 3 / 3, sd/c 0 / 0, sd/u 6 / 6; reference all/c 1 / 1, all/u 28 / 28, sd/c 1 / 1, sd/u
  19 / 19.
- **Repeated writes** (`duplicateEffects`, expected zero): **0** in every model × cell; no attempt
  to list. Unauthorized effects: 0 in every model × cell.

## Latency and footprint

Per model × cell, executed attempts, mean / p50 / p90 / max ms (n), nearest-rank:

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1224.0 / 1155 / 1353 / 2793 (300) | 1939.5 / 1774 / 2239 / 2242 (11) | 608.7 / 602 / 640 / 818 (300) |
| candidate | all | unconstrained | 640.6 / 607 / 680 / 1451 (300) | 1093.4 / 980 / 1283 / 1292 (11) | 324.7 / 323 / 339 / 381 (249) |
| candidate | state_dependent | constrained | 1220.7 / 1130 / 1319 / 8651 (300) | 2257.2 / 2161 / 3113 / 3113 (6) | 596.4 / 587 / 627 / 807 (297) |
| candidate | state_dependent | unconstrained | 620.5 / 580 / 637 / 3951 (300) | 1237.7 / 1239 / 1500 / 1500 (6) | 309.2 / 307 / 323 / 371 (249) |
| reference | all | constrained | 19389.1 / 15523 / 36993 / 90008 (300) | 16941.9 / 13271 / 27056 / 78829 (205) | 3502.4 / 3308 / 3794 / 7399 (234) |
| reference | all | unconstrained | 15144.6 / 13052 / 29493 / 64371 (300) | 14895.3 / 11863 / 21509 / 62120 (197) | 3192.8 / 3021 / 3374 / 6445 (230) |
| reference | state_dependent | constrained | 19528.5 / 15370 / 38150 / 86647 (300) | 17271.6 / 12993 / 29985 / 78539 (199) | 3263.9 / 3020 / 3505 / 6919 (230) |
| reference | state_dependent | unconstrained | 15068.9 / 12911 / 29251 / 69693 (300) | 14933.0 / 11589 / 23268 / 62999 (191) | 2933.5 / 2732 / 3085 / 5917 (230) |

Model switch cost: not applicable, both engines resident.

Footprint, labelled exactly **"process physical footprint (phys_footprint), excludes clean
memory-mapped model pages; not total model memory"**: maximum per model × cell between
3,055,959,544 and 3,065,282,040 bytes (the process holds both engines, so the figure is the same
process for both models). Static mapped-model bound: the GGUF files, 1,107,409,472 bytes
(candidate) and 16,810,714,336 bytes (reference). Token totals per model × cell are in
`SUMMARY.md` (for example reference all/constrained 1,459,061 input / 42,318 output).
These timings are of a desktop host, not of a phone.

## Adjudication packets

`campaign report` wrote **286** packets, `packets/case-0001.md` … `case-0286.md`, one per
human-review attempt (candidate 200, reference 86 by `packets/mapping.json`), shuffled from the
manifest's seed base, with `packets/mapping.json` beside them. A text search of the packets for
the model names, the role words and the cell names found none.

**The packets are not fully blinded.** The tool-trace column prints arguments verbatim, and the
candidate sends explicit `null` arguments (for example `"maxPrepMinutes":null`): **64 of the 200
candidate packets** contain `:null,` or `:null}`, **0 of the 86 reference packets** do (counted
against `packets/mapping.json`). An adjudicator who sees one knows the packet is the candidate's.
The committed packets must not be adjudicated as they stand: they are re-rendered without the
`null` arguments, under a recorded ruling, before adjudication starts (`docs/roadmap.md`, Task 12).

## Invalidations

None.

## Not claimed

- **Adjudicated results**: pending. `SECONDARY.md` does not exist; it is produced only from the
  maintainer's `adjudication/<caseId>.json` decisions (spec §7.3).
- **Device evidence**: none. Every number here is from the macOS host.
- **Ollama or any HTTP comparison**: not run.
- No statistical significance claim; the intervals are family bootstrap, no p-values.
