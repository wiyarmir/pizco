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
