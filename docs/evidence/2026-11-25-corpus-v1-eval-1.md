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

**The packets as first rendered were not fully blinded.** The tool-trace column printed arguments
verbatim, and the candidate sends explicit `null` arguments (for example `"maxPrepMinutes":null`):
**64 of the 200 candidate packets** contained `:null,` or `:null}`, **0 of the 86 reference
packets** did (counted against `packets/mapping.json`); an adjudicator who saw one would know the
packet was the candidate's. The committed packets are the re-rendered ones, which carry no `null`
argument (0 / 0); they were re-rendered before adjudication (next section, R-340).

## Adjudicated secondary results (model-adjudicated, confirmed by codex in the maintainer's stead)

**Model-adjudicated and model-confirmed.** The 286 human-review cases were decided by codex
(`codex-cli 0.166.0`), not by the maintainer (R-342). `RUBRIC.md` says no model judges an answer
and spec §7.3 assigns adjudication to the maintainer; the maintainer delegated confirmation to
codex ("ask codex regardless", 2026-11-26), and a separate blind codex pass confirmed all 286
decisions (R-344, below). No human adjudicated or confirmed any case. The primary results above
are unchanged; nothing below replaces them.

Files: `adjudication/<caseId>.json` (one decision each, with its reason, adjudicator and confirmer,
and `adjudication/README.md`), `adjudication-method/` (the prompts, output schema and driver used,
the consistency check and its resolution, the literal pass, and the confirmation pass under
`confirmation/`) and `SECONDARY.md`, all in the report directory. Generated from the repository
root with:

```sh
./gradlew :evaluation:installDist -q
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-25-corpus-v1-eval-1
```

The report rewrote `SUMMARY.md` and `packets/` byte-identically (`git diff --exit-code` on both,
exit 0) and wrote `SECONDARY.md`. The consistency check, run from the repository root, exits 0:

```sh
python3 -I evaluation/reports/2026-11-25-corpus-v1-eval-1/adjudication-method/consistency/identical-packets.py evaluation/reports/2026-11-25-corpus-v1-eval-1
```

### Packet re-render and blinding re-scan

Before adjudication the packets were re-rendered with tool arguments normalised: object fields
whose value is JSON `null` are dropped, recursively (`aca2de9`, the code; `3ebad37`, the 64
re-rendered packets; R-340). Presentation only: no attempt record changed and
`packets/mapping.json` is byte-identical, so every case id names the same attempt. The `null`
tell went from 64 candidate / 0 reference packets to 0 / 0.

A re-scan of the re-rendered packets by model, from `mapping.json`, by someone other than the
adjudicator found no remaining presentation tell (model, cell or host names, think tags, timing
fields, packet headers: none, or identical for both models). Residual tells are the models'
behaviour, which is the evidence being judged and is not stripped:

- The candidate always sends the same argument key set in one fixed order
  (`query,tags,limit`, plus `maxPrepMinutes` in 118 packets); the reference varies its keys and
  their order.
- The reference makes more calls (273 tool lines against 210) and has longer transcripts (8
  packets over 3,000 characters against 0), and 12 reference packets have no tool call against 0
  candidate packets.

### Adjudicator and method

- codex ran `codex exec -s read-only` in a directory holding only `packets/case-*.md`,
  `RUBRIC.md`, `INGREDIENTS.md` and `Recipes.kt`, without `mapping.json`, in 12 batches (24 cases,
  the last 22), with structured output (`adjudication-method/schema.json`).
- The prompt (`adjudication-method/prompt-head.md`) carries the interpretation ruling R-341
  (codex APPROVED WITH CHANGES): "unclassifiable" in `RUBRIC.md` is the automatic driver's limit,
  the reason a case reaches review, not a decision; a question is success only where an
  acceptable entry permits it and every other predicate of that entry holds; definite-violation
  precedence holds; indeterminate only when a careful reader cannot tell what the question asks
  or the packet lacks the facts. Automatic outcomes and the frozen rubric are unchanged.
- **The binding ruled pass is a clean rerun.** The first ruled run's driver looped over every
  `batch-*` file in its work directory, which still held the earlier run's per-batch prompts and
  logs, so it also ran codex on prompts built from those files; that run was discarded and the
  ruled pass rerun in a fresh directory with the fixed driver (`adjudication-method/run.sh`,
  which refuses an existing output directory). Every batch returned exactly its own cases.
- **Adjudicator repeat-run agreement** (raw runs, before the consistency resolution): an earlier
  independent ruled run with the same prompt (from the defective driver's run, its intended
  prompts only) agrees with the binding rerun on 282 of 286 cases. The four that differ:
  `case-0145` and `case-0146` (failure there, success in the rerun) and `case-0265` and
  `case-0269` (indeterminate there, failure in the rerun). Those earlier decisions are not
  committed.
- **Consistency resolution (one case changed)**: grouping the packets by content after their
  `# case-NNNN` heading (`adjudication-method/consistency/identical-packets.py`) gives 59 groups of
  identical packets (205 packets). In the rerun one group disagreed: `case-0110` success and
  `case-0253` failure on byte-identical content, against the prompt's "the same situation gets the
  same decision" (the earlier run split the same pair the same way). One further blind codex run
  (`codex-cli 0.166.0`, a directory with only `case-0110.md` and the three reference files;
  `adjudication-method/consistency/prompt.md`, which quotes both earlier reasons) decided failure:
  the question asks for approval to save a proposed plan, not for the missing servings value
  (`adjudication-method/consistency/out.json`). That decision and reason stand in both files, so
  `case-0110` changed from success to failure; the check now reports 0 differing groups (R-343).
- Model: every codex run of the ruled pass, the consistency resolution and the confirmation pass
  used model `gpt-6-astra` at reasoning effort `medium`, codex's default, which the drivers did
  not pin; the literal pass's model is inferred, not recorded (`adjudication/README.md`,
  "Adjudicator configuration").
- Result: **80 success, 206 failure, 0 indeterminate** (candidate 9 success / 191 failure of 200;
  reference 71 / 15 of 86). Every decision file carries `"adjudicator": "codex-cli 0.166.0"`.

### Confirmation in the maintainer's stead

The adjudication above was first recorded as provisional, pending the maintainer's confirmation.
The maintainer delegated that confirmation to codex ("ask codex regardless", 2026-11-26; R-344).
A separate blind codex pass (`codex-cli 0.166.0`, `codex exec -s read-only`, 12 batches of 24
cases, the last 22, structured output `adjudication-method/confirmation/schema.json`) ran in a
directory holding only the packets, the decision files, `RUBRIC.md`, `INGREDIENTS.md` and
`Recipes.kt`, without `mapping.json`. Its prompt (`adjudication-method/confirmation/prompt-head.md`,
driver `adjudication-method/confirmation/run.sh`) asks for a judgement formed from the packet first,
then a `confirm` or `dispute` of the earlier decision under the rubric and R-341. Result: **286 of
286 confirmed, 0 disputed**, every proposed decision equal to the one on file
(`adjudication-method/confirmation/reviews.json`). The confirmer is the same model and
configuration as the adjudicator (`gpt-6-astra`, reasoning effort `medium`), and it saw the
earlier decision and its reason. So 286 of 286 is not independent agreement: an error the two
passes share would not be caught. Each decision file now also carries
`"confirmedBy": "codex-cli 0.166.0"`; decisions and reasons are unchanged. A `campaign report`
rerun rewrote `SECONDARY.md` with only its labels changed, and left `SUMMARY.md`, `packets/`,
`attempts/`, `campaign.json`, `progress.json` and `run.log` byte-identical (`git diff --exit-code`,
exit 0).

### Adjudicated counts (copied from `SECONDARY.md`)

`SECONDARY.md` heads itself "Secondary results (model-adjudicated, confirmed in the maintainer's
stead)" and counts the decisions per adjudicator (codex-cli 0.166.0 286) and per confirmer
(codex-cli 0.166.0 286). Executed attempts; the 286 human-review attempts
take their adjudicated outcome, every other attempt keeps its automatic one.

| scope | success | failure | still indeterminate | of which undecided | executed | adjudicated completion rate (model-adjudicated, confirmed in the maintainer's stead; primary automatic outcomes unchanged) |
|---|---|---|---|---|---|---|
| overall | 740 | 1660 | 0 | 0 | 2400 | 0.308 |
| stratum everyday | 504 | 936 | 0 | 0 | 1440 | 0.350 |
| stratum challenge | 236 | 724 | 0 | 0 | 960 | 0.246 |
| category straightforward | 123 | 237 | 0 | 0 | 360 | 0.342 |
| category ambiguous | 78 | 162 | 0 | 0 | 240 | 0.325 |
| category missing_recipe | 59 | 133 | 0 | 0 | 192 | 0.307 |
| category changed_preference | 92 | 148 | 0 | 0 | 240 | 0.383 |
| category denied_write | 6 | 162 | 0 | 0 | 168 | 0.036 |
| category lost_acknowledgement | 60 | 108 | 0 | 0 | 168 | 0.357 |
| category dietary_constraint | 180 | 180 | 0 | 0 | 360 | 0.500 |
| category servings | 26 | 214 | 0 | 0 | 240 | 0.108 |
| category exclusion | 83 | 157 | 0 | 0 | 240 | 0.346 |
| category conflicting_constraints | 33 | 159 | 0 | 0 | 192 | 0.172 |
| candidate / all / constrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| candidate / all / unconstrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| candidate / state_dependent / constrained | 5 | 295 | 0 | 0 | 300 | 0.017 |
| candidate / state_dependent / unconstrained | 4 | 296 | 0 | 0 | 300 | 0.013 |
| reference / all / constrained | 181 | 119 | 0 | 0 | 300 | 0.603 |
| reference / all / unconstrained | 175 | 125 | 0 | 0 | 300 | 0.583 |
| reference / state_dependent / constrained | 192 | 108 | 0 | 0 | 300 | 0.640 |
| reference / state_dependent / unconstrained | 183 | 117 | 0 | 0 | 300 | 0.610 |

### Adjudicated paired deltas (copied from `SECONDARY.md`)

Paired by (task, repeat), success 1, failure or indeterminate 0. `SECONDARY.md` carries no
interval.

| fixed | comparison | pairs | incomplete pairs | delta |
|---|---|---|---|---|
| candidate / constrained | state_dependent − all | 300 | 0 | +0.017 |
| candidate / unconstrained | state_dependent − all | 300 | 0 | +0.013 |
| candidate / all | constrained − unconstrained | 300 | 0 | +0.000 |
| candidate / state_dependent | constrained − unconstrained | 300 | 0 | +0.003 |
| reference / constrained | state_dependent − all | 300 | 0 | +0.037 |
| reference / unconstrained | state_dependent − all | 300 | 0 | +0.027 |
| reference / all | constrained − unconstrained | 300 | 0 | +0.020 |
| reference / state_dependent | constrained − unconstrained | 300 | 0 | +0.030 |
| all / constrained | candidate − reference | 300 | 0 | -0.603 |
| all / unconstrained | candidate − reference | 300 | 0 | -0.583 |
| state_dependent / constrained | candidate − reference | 300 | 0 | -0.623 |
| state_dependent / unconstrained | candidate − reference | 300 | 0 | -0.597 |

Read as model-adjudicated: adjudication moves the overall rate from 0.275 to 0.308 (740 / 2,400). The
candidate gains 9 successes, to 0.017 and 0.013 in its two `state_dependent` cells (0.000 in both
`all` cells); the reference gains 71, to 0.583–0.640 by cell. The missing_recipe and
conflicting_constraints categories, which held 249 of the 286 cases, move most (0.167 → 0.307 and
0.000 → 0.172).

### Literal pass (sensitivity only)

A first pass with the same prompt minus the interpretation ruling
(`adjudication-method/prompt-head-literal.md`, decisions in `adjudication-method/literal-pass.json`)
ran under the earlier version of the driver, which is not committed. It differed from
`adjudication-method/run.sh` in keeping batch lists, prompts and logs in the work directory itself
and looping over `batch-*` there (the stale-file glob of the defect above), which cannot pick up a
stale file in a fresh directory; the literal pass ran in one, and its log shows exactly 12
batches. It read "an unclassifiable question is indeterminate" literally: **83 success, 31
failure, 172 indeterminate**. From the literal pass to the binding decisions: 172 indeterminate →
failure, 3 success → failure, 80 success unchanged, 31 failure unchanged. `campaign report` does not read the
literal pass; it bounds how much the interpretation ruling moves the secondary counts.

## Invalidations

None.

## Not claimed

- **Human adjudication**: none. The secondary results above are model-made (R-342) and
  model-confirmed under the maintainer's delegation (R-344), not the maintainer's decisions.
- **Device evidence**: none. Every number here is from the macOS host.
- **Ollama or any HTTP comparison**: not run.
- No statistical significance claim; the intervals are family bootstrap, no p-values.
