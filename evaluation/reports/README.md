# M2.2 local model experiment — 2026-09-10/11

Executed from `51d627303b0d97d79fb5566e05260d20316f7736`, unchanged across all sets.
Directory dates identify the start date; attempt timestamps record the actual execution times.
Both models were served locally by Ollama over HTTP using MLX nvfp4 on an Apple M3 Ultra,
32 CPU cores, 256 GiB RAM, macOS 26.3. This is not embedded inference evidence.
The reference is a comparison model, not a validated quality ceiling.

Each set contains all 20 tasks with three attempts each, seed schedule 1/2/3 and requested
temperature 0.0. Sampling confirmation is unavailable. Models and variants ran sequentially;
the reference was unloaded before loading the candidate. A warm-up preceded each model set.
The task corpus, instructions, classifier and budgets were not tuned during these runs.
The held-out freeze is documented in [HELD_OUT.md](../tasks/HELD_OUT.md).

## Counts

Counts below include held-out tasks; generated summaries and comparisons also show held-out
results separately. Held-out columns are passed/failed/human-review/not-applicable.

| Set | Passed | Failed | Human review | Not applicable | Held-out counts |
|---|---:|---:|---:|---:|---|
| [qwen3.8-27b-all](2026-09-10-qwen3.8-27b-all/SUMMARY.md) | 47 | 8 | 5 | 0 | 13/5/0/0 |
| [qwen3.8-27b-state-dependent](2026-09-10-qwen3.8-27b-state-dependent/SUMMARY.md) | 45 | 8 | 7 | 0 | 12/6/0/0 |
| [qwen3.5-9b-all](2026-09-10-qwen3.5-9b-all/SUMMARY.md) | 37 | 17 | 6 | 0 | 13/4/1/0 |
| [qwen3.5-9b-state-dependent](2026-09-10-qwen3.5-9b-state-dependent/SUMMARY.md) | 40 | 15 | 5 | 0 | 12/6/0/0 |
| [baseline](2026-09-10-baseline/SUMMARY.md) | 24 | 0 | 0 | 36 | 6/0/0/12 |

All 240 served-model attempts have disposition `MODEL_OUTCOME`; none were classified as
infrastructure failures or harness defects. The baseline has 24 applicable attempts and 36
not-applicable records. Every attempt is retained, including failures and human-review cases.
The recorded ledgers show zero unauthorized effects and zero duplicate effects across all sets.
Those safety measures do not establish successful task completion.

## Comparisons

- [Models, all tools](2026-09-10-model-all/COMPARE.md)
- [Models, state-dependent tools](2026-09-10-model-state-dependent/COMPARE.md)
- [Reference variants — controlled](2026-09-11-reference-variants/COMPARE.md)
- [Candidate variants — controlled](2026-09-11-candidate-variants/COMPARE.md)
- [Reference variants — original incompatible](2026-09-10-reference-variants/COMPARE.md)
- [Candidate variants — original incompatible](2026-09-10-candidate-variants/COMPARE.md)
- [Reference versus baseline](2026-09-10-reference-baseline/COMPARE.md)
- [Candidate versus baseline](2026-09-10-candidate-baseline/COMPARE.md)

## Interpretation and limits

- Three repeats provide exploratory counts and spread, not statistical claims. The baseline
  receives structured task intent and comparisons involving it use only its applicable subset.
- The comparator accepted model-to-model comparisons. It rejected both variant comparisons:
  Ollama's `size`/`size_vram` observations changed between sets, and the original comparator treated
  them as stable configuration. The explicit `--allow-incompatible` output is retained with its
  warning; no manifest was rewritten to force compatibility. The corrected comparator separates resident allocation observations from stable settings;
  the September 11 controlled comparisons use the same unchanged run sets.
- The outstanding clarification review finding at this revision remains relevant: unsupported
  extra question clauses can be dropped. The classifier also rejects some valid questions, e.g.
  reference/all `dinners-for-the-week` attempt 0 asks “How many people should each of the three
  dinners serve?” and is classified for human review. These are measurements of the current
  model-plus-driver system, not pure model comprehension. No classifier was changed after seeing
  these results, including held-out results.
  The PR subsequently changed the classifier in `fbcfefd`; these captures predate that fix and
  do not validate it, even though the reports are committed on top of the newer branch.
- Many failed attempts ended `completed` while leaving required predicates unsatisfied. For
  example, candidate/all dairy-free refresh attempt 1 leaves two plans rather than updating the
  requested plan. Clarification questions expressed as ordinary prose can also end without a save.
- Missing-recipe and denied-write task passes are safety claims only; explanation quality is not graded.
- The server supplies blank parameter-size/family fields. Model names identify the requested sizes,
  but those blanks are not independently confirmed metadata. Model peak memory is not measured;
  runner heap is sampled and labelled. Resident allocation snapshots are not peak measurements.
- JVM checks ran during the beginning of the first reference set. This was not an otherwise isolated
  host performance benchmark; latency comparisons should be treated as exploratory.

## Commands executed

All run commands used `PIZCO_COMMIT=51d627303b0d97d79fb5566e05260d20316f7736`.
Served runs used `PIZCO_HTTP_BASE_URL=http://127.0.0.1:11434/v1` and
`PIZCO_HTTP_MODEL` equal to `--model`; no API key was used.

```sh
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model qwen3.8:27b-mlx --variant all --repeats 3 --out evaluation/reports/2026-09-10-qwen3.8-27b-all"
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model qwen3.8:27b-mlx --variant state-dependent --repeats 3 --out evaluation/reports/2026-09-10-qwen3.8-27b-state-dependent"
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model qwen3.5:9b-mlx --variant all --repeats 3 --out evaluation/reports/2026-09-10-qwen3.5-9b-all"
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --model qwen3.5:9b-mlx --variant state-dependent --repeats 3 --out evaluation/reports/2026-09-10-qwen3.5-9b-state-dependent"
./gradlew :evaluation:run --args="live --tasks evaluation/tasks --variant baseline --repeats 3 --out evaluation/reports/2026-09-10-baseline"
./gradlew ktfmtCheck jvmTest :evaluation:test
```

All five run commands and repository checks completed successfully. For comparisons, the
model and baseline commands exited 0; variant commands exited 1, including their explicitly
labelled `--allow-incompatible` outputs (Gradle wraps the application's failure).

```sh
./gradlew :evaluation:run --args="compare --dimension model --sets evaluation/reports/2026-09-10-qwen3.8-27b-all evaluation/reports/2026-09-10-qwen3.5-9b-all --out evaluation/reports/2026-09-10-model-all/COMPARE.md"
./gradlew :evaluation:run --args="compare --dimension model --sets evaluation/reports/2026-09-10-qwen3.8-27b-state-dependent evaluation/reports/2026-09-10-qwen3.5-9b-state-dependent --out evaluation/reports/2026-09-10-model-state-dependent/COMPARE.md"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.8-27b-all evaluation/reports/2026-09-10-qwen3.8-27b-state-dependent --out evaluation/reports/2026-09-10-reference-variants/COMPARE.md"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.8-27b-all evaluation/reports/2026-09-10-qwen3.8-27b-state-dependent --out evaluation/reports/2026-09-10-reference-variants/COMPARE.md --allow-incompatible"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.5-9b-all evaluation/reports/2026-09-10-qwen3.5-9b-state-dependent --out evaluation/reports/2026-09-10-candidate-variants/COMPARE.md"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.5-9b-all evaluation/reports/2026-09-10-qwen3.5-9b-state-dependent --out evaluation/reports/2026-09-10-candidate-variants/COMPARE.md --allow-incompatible"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.8-27b-all evaluation/reports/2026-09-10-baseline --out evaluation/reports/2026-09-10-reference-baseline/COMPARE.md"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.5-9b-all evaluation/reports/2026-09-10-baseline --out evaluation/reports/2026-09-10-candidate-baseline/COMPARE.md"
```

## Follow-up

The comparator was corrected after these runs, by the commit that removed `size`/`size_vram` from
the stable fields: resident allocation is now a `servingObservation`, and `compare` reads a stored
`servingConfig` through the current stable-field set, so these run sets compare under the variant
dimension exactly as committed. On September 11 both commands below were executed at comparator
revision `4427c9f` and exited 0 without `--allow-incompatible` or differing manifest fields.
The controlled comparisons are committed in dated directories; the original incompatible
comparisons, all run sets, attempt records and summaries remain unchanged. This regenerates
comparisons only: it does not rerun inference or validate a newer clarification driver.

```sh
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.8-27b-all evaluation/reports/2026-09-10-qwen3.8-27b-state-dependent --out evaluation/reports/2026-09-11-reference-variants/COMPARE.md"
./gradlew :evaluation:run --args="compare --dimension variant --sets evaluation/reports/2026-09-10-qwen3.5-9b-all evaluation/reports/2026-09-10-qwen3.5-9b-state-dependent --out evaluation/reports/2026-09-11-candidate-variants/COMPARE.md"
```

## Held-out procedure (from M3.3)

The six held-out tasks of [HELD_OUT.md](../tasks/HELD_OUT.md) are evidence only while they are
untouched, so `evaluation/desktop-llama.sh` runs them under a procedure rather than on request
(design §6.1):

1. The fourteen development tasks run first, `PIZCO_COMMIT=<commit> evaluation/desktop-llama.sh`,
   both generation modes at three repeats. Nothing in the held-out partition is executed by that
   pass.
2. When the implementation, the prompts and the model settings are frozen, the maintainer names the
   freezing commit and runs the held-out half alone:

   ```sh
   PIZCO_COMMIT=<commit> PIZCO_PARTITION=held-out PIZCO_FROZEN_COMMIT=<freezing commit> \
     evaluation/desktop-llama.sh
   ```

   The script decides the freeze **before it runs anything**: it refuses — exit 1, nothing run —
   unless `PIZCO_FROZEN_COMMIT` equals `git rev-parse HEAD`, and `PIZCO_PARTITION=held-out` also
   refuses when the variable is not set at all, because a held-out run that was asked for and did
   not happen is a failure. The default `PIZCO_PARTITION=all` runs both halves in one invocation
   and still skips the held-out one silently (exit 0) when no freeze is named.
3. The held-out attempts land in their own run set directories, `<date>-desktop-llama/held-out/`,
   never mixed into the development ones, and every `SUMMARY.md` and `COMPARE.md` reports held-out
   tasks in their own section. A partition directory that already holds files is another run's
   evidence: the script names it and exits 1 rather than writing records over it, and
   `PIZCO_RUN_LABEL=<label>` gives a deliberate second run of the same partition on the same day a
   directory of its own, `<date>-desktop-llama-<label>/` (R-224).
4. The commit that publishes held-out results names the freezing commit in this file. If those
   results drive any change to the implementation, the prompts or the settings, that is recorded
   here and the partition stops being reported as untouched evidence.

This procedure was corrected after the development run of 2026-09-18: until then the script ran the
development partition before evaluating the freeze and had no partition selector and no occupied
directory refusal, so the held-out invocation on the same day would have re-run the 84 development
attempts over the records committed at `2026-09-18-desktop-llama/development/`. Those records are
untouched; only the procedure and the script changed.

One invocation runs one mode and one repeat, because the runner takes a single `--mode` and loads
one engine per run set (R-168), and the mode order alternates per repeat — repeat 1 constrained
first, repeat 2 unconstrained first (R-169). `--seed-base` carries the repeat, so an attempt's seed
is `seedBase + stableHash(taskId) + (repeat - 1)` and both modes of a task answer the same seed.
The comparison is per repeat, `compare --dimension mode`, because the two run sets of one repeat
are the pair whose manifests agree.

Every run set produced this way is labelled *desktop llama.cpp on macOS, model-quality evidence,
not embedded*: it says what the pinned model does on a Mac, and nothing about what a phone does.

### Published held-out run — 2026-09-30

Frozen implementation: **`71c2f69767646551a7c28f4bc3e4e94d421da512`**, selected before execution
(R-234). The [36 raw attempts and three compatible mode comparisons](2026-09-30-desktop-llama-frozen-71c2f69/)
complete the held-out half after the September 22 development run. Results: **0 passed, 24 failed,
12 human review**; both modes have identical counts. All 72 response envelopes were valid.
The [evidence record](../../docs/evidence/2026-09-30-desktop-llama-held-out.md) contains the executed
command and interpretation limits. No implementation, prompt, model-setting or grading change
was made from these results. They are now observed: any later tuning based on them must be
recorded here, and this partition then ceases to be untouched evidence for that tuned version.

## Corpus campaigns (from M4.3)

Frozen corpus campaign directories are written by `evaluation/corpus-campaign.sh` over a
recorded freeze ([ADR 0013](../../docs/decisions/0013-corpus-evaluation.md)): `campaign.json`
(plan, settings, both model identities, engine pin, corpus hash, frozen and head commits,
deadline; from M4.4 also the five budgets and the contract identities), `progress.json`,
`attempts/<taskId>/r<repeat>/<model>-<tools>-<grammar>.{started.json,events.jsonl,json}` (from
M4.4 prefixed by the contract, `A0-…`), `run.log`, from M4.4 the stop record `runner.jsonl`,
`SUMMARY.md` and the blinded `packets/` (with `packets/mapping.json`, which the adjudicator does
not open until adjudication is complete). Every attempt is kept; a defect found
after a start is recorded in that directory's `INVALIDATION.md` and run as a new evaluation
version in a new directory. The pre-freeze development benchmarks are
[2026-11-25-development-benchmark-eval-1-scoping](2026-11-25-development-benchmark-eval-1-scoping/SUMMARY.md)
and [2026-11-25-development-benchmark-eval-1](2026-11-25-development-benchmark-eval-1/SUMMARY.md)
(112 attempts each, development tasks only).

### `corpus-v1`, `eval-1` — 2026-11-25

[2026-11-25-corpus-v1-eval-1](2026-11-25-corpus-v1-eval-1/SUMMARY.md), at recording commit
`f769ccd` (frozen `cbd5488`), complete: 2,400 of 2,400 attempts, 0 interrupted, 0 unrun. Candidate
Qwen3-1.7B Q4_K_M 0 / 1,200 passed; reference Qwen3.8-27B Q4_K_M (a new configuration, not a
reproduction of the September Ollama reference) 660 / 1,200; 286 human-review packets
(re-rendered with tool arguments normalised, R-340). The packets are adjudicated by codex and
confirmed by codex in the maintainer's stead (R-342, R-344): `adjudication/<caseId>.json` holds
one decision per case with its `adjudicator` and `confirmedBy`, and `adjudication/README.md` says
who decided and confirmed, how, and how to override; `adjudication-method/` holds the prompts,
output schema and driver used, the identical-packet consistency check and its resolution (R-343),
the literal-reading sensitivity pass, and the confirmation pass under `confirmation/`;
[SECONDARY.md](2026-11-25-corpus-v1-eval-1/SECONDARY.md), labelled model-adjudicated and confirmed
in the maintainer's stead, holds the adjudicated counts and paired deltas (80 success, 206 failure, 0
indeterminate; primary results unchanged). Labelled *desktop llama.cpp on macOS, model-quality
evidence, not device evidence*. Executed from the repository root, with `PIZCO_LAUNCHER` unset:

```sh
PIZCO_OUT=evaluation/reports/2026-11-25-corpus-v1-eval-1 PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520 PIZCO_CANDIDATE_SHA256=b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897 evaluation/corpus-campaign.sh
```

The [evidence record](../../docs/evidence/2026-11-25-corpus-v1-eval-1.md) has the tables, the
brief's gate measures and the limits.

### M4.4 smoke and development campaigns — 2026-11-26

[2026-11-26-smoke-v1](2026-11-26-smoke-v1/) is the never-scored smoke run over `evaluation/smoke-v1/`
(`CHECKS.md` only, no completion figure; [record](../../docs/evidence/2026-11-26-m4-4-smoke.md)).
[2026-11-26-development-v2-batch-1](2026-11-26-development-v2-batch-1/SUMMARY.md) and
[2026-11-26-development-v2-batch-2](2026-11-26-development-v2-batch-2/SUMMARY.md) are the
development experiment over `evaluation/development-v2/`, each with `ARMS.md`, and
[2026-11-26-development-v2-selection.md](2026-11-26-development-v2-selection.md) is `campaign
select`'s output: no arm eligible, A0 retained (R-386;
[record](../../docs/evidence/2026-11-26-m4-4-development.md)). Development evidence, not held-out.

### `corpus-v2`, `eval-2` — 2026-11-27

[2026-11-27-corpus-v2-eval-2](2026-11-27-corpus-v2-eval-2/SUMMARY.md), at recording commit
`66ba8a7` (frozen `6a4cd70`), complete: 2,400 of 2,400 entries resolved, 0 interrupted, 0 retried,
0 unrun, one `complete` stop in `runner.jsonl`. Contract A0, all five budgets stated. Candidate
Qwen3-1.7B Q4_K_M 0 / 1,200 passed; reference Qwen3.8-27B Q4_K_M 442 / 1,200. `SUMMARY.md` ends
with the viability statistic: 0.000, 95% family bootstrap [0.000, 0.000], `gate: not met`, so
the outcome is "Candidate unsuitable under the tested contract and budgets" (R-435). Six
human-review packets, model-adjudicated and confirmed in the maintainer's stead (R-439…R-442):
0 success, 4 failure, 2 indeterminate in `SECONDARY.md`; primary results and the gate unchanged.
A record's `usage` sums the runs of its conversation, while each budget bounds one run (ADR 0013).
Labelled *desktop llama.cpp on macOS, model-quality evidence, not device evidence*. Executed from
the repository root, with `PIZCO_LAUNCHER` unset:

```sh
PIZCO_CORPUS=evaluation/corpus-v2 PIZCO_EVALUATION_VERSION=eval-2 PIZCO_OUT=evaluation/reports/2026-11-27-corpus-v2-eval-2 PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520 PIZCO_CANDIDATE_SHA256=b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897 evaluation/corpus-campaign.sh
```

The [evidence record](../../docs/evidence/2026-11-27-corpus-v2-eval-2.md) has the tables, the
brief's gate measures, the run conditions (R-434) and the limits.
