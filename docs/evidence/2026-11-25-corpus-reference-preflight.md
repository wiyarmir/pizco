# Corpus reference pre-flight and development benchmark (eval-1)

Label: **macOS host (Mac Studio, Apple M3 Ultra, 32 cores, 256 GiB), desktop llama.cpp via JNI with
Metal, model-quality evidence, not embedded.** Operator: agent run on the maintainer's macOS host
(the self-hosted CI runner), pending maintainer acceptance (R-213). Date 2026-11-25. Revision
`5798655fa59b4664603e2f092f0d72d13a4b0e95` (both campaign manifests' `headCommit`). Spec:
`docs/superpowers/specs/2026-11-04-m4-3-held-out-corpus-design.md` §2 and §5.1.

The reference is a **new reference configuration**: related to September's `qwen3.8:27b-mlx`
Ollama reference (same published weights) but a different engine and quantization. It is **not a
reproduction of the September Ollama run** and is never described as one.

Raw logs and supporting files are in [`2026-11-25-corpus-reference-preflight/`](2026-11-25-corpus-reference-preflight/).
Host paths in the saved logs are sanitised: the home directory is `~`, the repository root
`<repo>`.

## Engine and machine

- Engine: llama.cpp `LlamaPinned.ENGINE_BUILD = "b10978"`
  (`pizco-model-llama/src/commonMain/kotlin/es/wiyarmir/pizco/model/llama/Pinned.kt`), recorded
  as `engineBuild` in both manifests.
- `PIZCO_LAUNCHER` unset. Before every model run the CI worker check `pgrep -f Runner.Worker`
  printed nothing (via [`waitidle.sh`](2026-11-25-corpus-reference-preflight/waitidle.sh), a
  bounded wait of 60 s × 60); no wait was needed: candidate smoke 14:22:21Z, reference smoke
  14:22:49Z, open-both candidate 14:24:53Z, reference 14:25:01Z, scoping benchmark 14:25:45Z,
  final benchmark 14:43:22Z, each "waited 0 min". The script's output for each run is
  [`waitidle.log`](2026-11-25-corpus-reference-preflight/waitidle.log).
- The machine was free of CI jobs but **not otherwise idle**: after the runs, `ps -Ao
  pcpu,pid,etime,comm -r` showed a Gradle daemon and a Kotlin compile daemon from other work
  (started 13:04 and 13:39 local, before these runs) at about 2 cores each, plus Firefox, Xcode
  source-control helpers and an iOS Simulator runtime; `uptime` reported load averages
  62.23 / 57.04 / 43.38. The timings below are therefore not from a quiet machine; contention
  would lengthen them, not shorten them.

## 1. Provenance (Hub API, 2026-11-25)

```sh
curl -s https://huggingface.co/api/models/Qwen/Qwen3.8-27B -o base.json
curl -s 'https://huggingface.co/api/models/lmstudio-community/Qwen3.8-27B-GGUF?blobs=true' -o gguf.json
curl -s "https://huggingface.co/api/models/Qwen/Qwen3.8-27B/commits/main" -o commits.json
```

The three responses were then copied unchanged and renamed: `base.json` →
`hub-Qwen-Qwen3.8-27B.json`, `gguf.json` → `hub-lmstudio-community-Qwen3.8-27B-GGUF.json`,
`commits.json` → `hub-Qwen-Qwen3.8-27B-commits-main.json`.

| value | spec §2.2 | read 2026-11-25 | |
|---|---|---|---|
| `lmstudio-community/Qwen3.8-27B-GGUF` sha | `5a7da681f60570ab5b439a587e912d2e5eddb582` | `5a7da681f60570ab5b439a587e912d2e5eddb582` | same |
| `Qwen3.8-27B-Q4_K_M.gguf` size | 16810714336 | 16810714336 | same |
| its LFS sha256 | `e00082f7…e520` | `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520` | same |
| GGUF card `base_model` | `Qwen/Qwen3.8-27B` | tags `base_model:Qwen/Qwen3.8-27B`, `base_model:quantized:Qwen/Qwen3.8-27B` | same |
| `Qwen/Qwen3.8-27B` sha | `1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0` | `37561816e66b5b9153b1b64c10968c18c1e6f4a0` | **moved** |
| base `model_type`, architecture, license | `qwen3_5`, `Qwen3_5ForConditionalGeneration`, Apache 2.0 | `qwen3_5`, `Qwen3_5ForConditionalGeneration`, `apache-2.0` | same |

The base repository moved through two commits after `1d4bf0f2…` (2026-08-14):
`8c0b3d30f3ae96f5c7f774de704bf0ada83e422a` "fix(model-card): make benchmark table colors
theme-aware for dark mode" (2026-11-05) and `37561816e66b5b9153b1b64c10968c18c1e6f4a0` "Add a
response template and generation tags (#236)" (2026-11-07). **Ruling R-330: proceed.** The
artefact that executes is the GGUF, whose repository, size and hash are unchanged; its chat
template is the one embedded in the file and read from it by `identity` below, so a template
added upstream after the conversion does not reach the run.

Local file hashes (`cd ~/models`):

```sh
shasum -a 256 Qwen3.8-27B-Q4_K_M.gguf Qwen3-1.7B-Q4_K_M.gguf
```
```
e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520  Qwen3.8-27B-Q4_K_M.gguf
b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897  Qwen3-1.7B-Q4_K_M.gguf
```

Both match (reference: spec §2.2; candidate: the pinned `b139949c…`). The reference was
downloaded by the controller from `lmstudio-community/Qwen3.8-27B-GGUF` at revision
`5a7da681f60570ab5b439a587e912d2e5eddb582` on 2026-11-25; it was not re-downloaded.

## 2. Identity

```sh
./gradlew -q :evaluation:installDist
evaluation/build/install/evaluation/bin/evaluation identity --model $HOME/models/Qwen3.8-27B-Q4_K_M.gguf
evaluation/build/install/evaluation/bin/evaluation identity --model $HOME/models/Qwen3-1.7B-Q4_K_M.gguf
```

Both exit 0.

Reference:
```json
{"architecture":"qwen35","basename":"Qwen_Qwen3.8","bytes":16810714336,"fileType":15,"finetune":null,"name":"Qwen_Qwen3.8 27B","path":"~/models/Qwen3.8-27B-Q4_K_M.gguf","quantizedBy":null,"sha256":"e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520","sizeLabel":"27B","templateContainsImStart":true,"templateSha256":"c3cf9e34abf4f9e36c2d72165aa9c132d3e2a725b6c2586aaa3a8af9d7a81041"}
```

Candidate:
```json
{"architecture":"qwen3","basename":"Qwen3-1.7B","bytes":1107409472,"fileType":15,"finetune":null,"name":"Qwen3-1.7B","path":"~/models/Qwen3-1.7B-Q4_K_M.gguf","quantizedBy":"Unsloth","sha256":"b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897","sizeLabel":"1.7B","templateContainsImStart":true,"templateSha256":"8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab"}
```

The reference satisfies spec §2.2: `architecture == qwen35`, `fileType == 15`, `finetune == null`,
name `Qwen_Qwen3.8 27B` / size label `27B`, `templateContainsImStart == true`.
`identity` does not print `general.source.*` or the other conversion keys (a finding in the spec's
findings log; follow-up in `docs/roadmap.md`), so every `general.*` key of both headers was read
with [`gguf-general-keys.py`](2026-11-25-corpus-reference-preflight/gguf-general-keys.py):

```sh
python3 -I docs/evidence/2026-11-25-corpus-reference-preflight/gguf-general-keys.py ~/models/Qwen3.8-27B-Q4_K_M.gguf
python3 -I docs/evidence/2026-11-25-corpus-reference-preflight/gguf-general-keys.py ~/models/Qwen3-1.7B-Q4_K_M.gguf
```
```
== Qwen3.8-27B-Q4_K_M
gguf version 3 kv count 39
general.architecture = 'qwen35'
general.type = 'model'
general.sampling.top_k = 20
general.sampling.top_p = 0.949999988079071
general.sampling.temp = 1.0
general.name = 'Qwen_Qwen3.8 27B'
general.basename = 'Qwen_Qwen3.8'
general.size_label = '27B'
general.quantization_version = 2
general.file_type = 15
== Qwen3-1.7B-Q4_K_M
gguf version 3 kv count 32
general.architecture = 'qwen3'
general.type = 'model'
general.name = 'Qwen3-1.7B'
general.basename = 'Qwen3-1.7B'
general.quantized_by = 'Unsloth'
general.size_label = '1.7B'
general.repo_url = 'https://huggingface.co/unsloth'
general.quantization_version = 2
general.file_type = 15
```

(Output saved as `gguf-general-keys.log`; the `== <name>` lines come from the loop that ran the
two commands.) Conversion details: reference — `general.source.*` **not present in header**,
`general.quantized_by` **not present in header**, `general.quantization_version` 2, and
`general.sampling.*` hints (top-k 20, top-p 0.95, temperature 1.0) which the campaign does not
use: it runs the pinned temperature 0.2 and top-p 0.95 (§2.5, `servingConfig`). Candidate —
`general.source.*` **not present in header**, `general.quantized_by` `Unsloth`,
`general.repo_url` `https://huggingface.co/unsloth`, `general.quantization_version` 2.
The two models' templates differ (`c3cf9e34…1041` vs `8428c815…cab`), as expected: each model keeps
its own embedded template (§2.5); both are ChatML (`templateFamily: chatml` in `servingConfig`).

## 3. Smoke gates

```sh
PIZCO_LLAMA_MODEL=$HOME/models/Qwen3-1.7B-Q4_K_M.gguf ./gradlew :pizco-model-llama:jvmTest --tests '*LlamaSmokeTest*' --rerun -i
PIZCO_LLAMA_MODEL=$HOME/models/Qwen3.8-27B-Q4_K_M.gguf ./gradlew :pizco-model-llama:jvmTest --tests '*LlamaSmokeTest*' --rerun -i
PIZCO_LLAMA_MODEL=$HOME/models/Qwen3-1.7B-Q4_K_M.gguf ./gradlew :evaluation:test --tests '*LlamaLiveOpenBothTest*' --rerun -i
PIZCO_LLAMA_MODEL=$HOME/models/Qwen3.8-27B-Q4_K_M.gguf ./gradlew :evaluation:test --tests '*LlamaLiveOpenBothTest*' --rerun -i
```

(`--rerun` forces execution, `-i` shows test stdout.) All four `BUILD SUCCESSFUL`. Raw console
logs: `smoke-candidate.log`, `smoke-reference.log`, `openboth-candidate.log`,
`openboth-reference.log`; the JUnit XML of each run beside it (`.xml`).

| `LlamaSmokeTest[jvm]` test | candidate (s) | reference (s) |
|---|---:|---:|
| anUnconstrainedRoundTripCallsTheToolAndThenAnswersWithoutThinkingContent | 1.579 | 12.437 |
| cancellingMidDecodeStopsWithinTheBoundAndTheEngineAnswersAgain | 1.321 | 13.347 |
| closingReleasesWhatTheGenerationHeld | 0.984 | 9.992 |
| aConstrainedRoundTripAnswersAfterTheToolResult | 1.459 | 11.827 |
| theRenderedPromptEndsWithTheAssistantOpenerAndTheSuppressionPrefix | 0.758 | 8.698 |
| theIdentityNamesTheModelFileThatAnswered | 0.713 | 8.679 |
| theOutputOfAnUnconstrainedPlainAnswerContainsNoThinkTags | 0.857 | 9.688 |
| cancellingMidDecodeStopsTheNativeLoopAndReleasesTheSlot | 1.082 | 10.900 |
| aGenerationStoppedByTheRunsWallDeadlineLeavesTheEngineReusable | 3.923 | 12.800 |
| aConstrainedRoundTripCallsTheToolWithTheArgumentsTheUserGave | 1.001 | 10.538 |
| **suite**: tests 10, skipped 0, failures 0, errors 0 | 13.679 (`BUILD SUCCESSFUL in 14s`) | 108.908 (`BUILD SUCCESSFUL in 1m 49s`) |

Test stdout:

| | candidate | reference |
|---|---|---|
| constrained cancel to `join()` (bound 5000 ms) | 18.167083 ms | 55.591 ms |
| unconstrained cancel to `join()` (bound 5000 ms) | 4.910541 ms | 31.638 ms |
| footprint (whole process `phys_footprint`, excludes mmapped weights) | peak 1055 MiB, after close 601 MiB | peak 1134 MiB, after close 685 MiB |

| `LlamaLiveOpenBothTest` test | candidate (s) | reference (s) |
|---|---:|---:|
| closingOneClosesTheSharedEngineOnce() | 1.708 | 17.222 |
| openBothYieldsOppositeModesOverOneEngine() | 1.637 | 18.765 |
| **suite**: tests 2, skipped 0, failures 0, errors 0 | 3.357 (`BUILD SUCCESSFUL in 7s`) | 35.998 (`BUILD SUCCESSFUL in 37s`) |

The reference passes the smoke gate, including the no-thinking-content tests, so no fallback
(§2.4) and no thinking-suppression ruling is needed.

`load: control-looking token: 128247 '</s>' was not control-type; this is probably a bug in the
model. its type will be overridden` appears in the **candidate's** logs (10 times in
`smoke-candidate.log`, twice in `openboth-candidate.log`, once per engine load), not the
reference's. It is a llama.cpp tokenizer-metadata warning about the candidate GGUF and does not
affect the gate. The reference's loads print `model has unused tensor blk.64.nextn.* … --
ignoring` (the multi-token-prediction layer, which this engine path does not use).

## 4. Scoping benchmark (task budgets 8 / 8 / 60000)

```sh
evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/tasks --partition development --skip-freeze --repeats 1 --seed-base 1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out evaluation/reports/2026-11-25-development-benchmark-eval-1-scoping
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-25-development-benchmark-eval-1-scoping
```

Exit 0: `112 completed, 0 interrupted, 0 unrun`; wall clock **15:12.28** (14:25:45Z to
14:40:58Z). Console log `scoping-campaign.log`. Report:
[`evaluation/reports/2026-11-25-development-benchmark-eval-1-scoping/SUMMARY.md`](../../evaluation/reports/2026-11-25-development-benchmark-eval-1-scoping/SUMMARY.md).
Its timings are used only to choose the budgets; they are not the accepted estimate.

Turn, tool-call and per-request figures come from the committed attempt records and event logs,
computed by [`budget-stats.py`](2026-11-25-corpus-reference-preflight/budget-stats.py)
(`python3 -I docs/evidence/2026-11-25-corpus-reference-preflight/budget-stats.py <report dir>`,
output in `budget-stats-scoping.log`). A model request is the time from `TurnStarted` to the next
`AssistantMessage`.

| scoping | candidate | reference |
|---|---|---|
| terminals | 52 `awaiting_input`, 4 `completed` | 34 `completed`, 19 `awaiting_input`, 2 `exhausted(REPAIRS)`, 1 `exhausted(TURNS)` |
| max turns / max tool calls | 4 / 3 | 8 / 8 |
| model request p50 / p90 / max (ms) | 425 / 669 / 1216 (n 120) | 4646 / 6291 / 7847 (n 179) |
| end-to-end p90 per cell (ms), from `SUMMARY.md` | 686 – 2109 | 28616 – 34948 (max cell all/constrained) |

All three reference exhaustions are `denied-vegetarian-save`; the `exhausted(TURNS)` attempt
(all/constrained) used 8 turns and 8 tool calls, inspecting candidates one `get_recipe` at a
time after the denied save.

## 5. Budgets (R-331)

| budget | value | why |
|---|---:|---|
| `maxToolCalls` | 12 | one `search_recipes` + one `get_recipe` for each of the at most 10 candidates a search returns (`DinnerService` caps `limit` at 10) + one `save_plan`; `exclusion` count + search + save is at most 7 for counts 2 to 5, and the brief's floor is 8 |
| `maxTurns` | 13 | one tool call per turn for the whole tool budget, plus the final answer |
| `wallDeadlineMillis` | 90000 | ≥ reference p90 end-to-end 34948 + one model request 7847 = 42795, and ≥ 13 requests at the reference p90 request latency (13 × 6291 = 81783), so the deadline does not cut a run before its turn budget |

Identical for both models; written to `docs/decisions/rulings.md` (R-331) and
`evaluation/corpus-v1/CORPUS.md` "Budgets".

## 6. Final benchmark (ruled budgets 13 / 12 / 90000)

```sh
evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/tasks --partition development --skip-freeze --repeats 1 --seed-base 1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --budgets maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000 --out evaluation/reports/2026-11-25-development-benchmark-eval-1
evaluation/build/install/evaluation/bin/evaluation campaign report --out evaluation/reports/2026-11-25-development-benchmark-eval-1 --estimate tasks=100,repeats=3
```

Exit 0: `112 completed, 0 interrupted, 0 unrun`; wall clock **16:10.77** (14:43:22Z to
14:59:33Z). Console log `final-campaign.log`. Report:
[`evaluation/reports/2026-11-25-development-benchmark-eval-1/SUMMARY.md`](../../evaluation/reports/2026-11-25-development-benchmark-eval-1/SUMMARY.md).
Manifest `budgets` block: `{"maxTurns": 13, "maxToolCalls": 12, "wallDeadlineMillis": 90000}`.
Sampling and engine settings are the campaign's (`servingConfig`: `nCtx` 4096, `nBatch` 512,
temperature 0.2, top-p 0.95, Metal, seed base 1).

Completion (passed / executed): overall 0.277 (31 / 112); candidate 0.000 in all four cells
(9 failed, 5 human review each, as in the September desktop development run
`evaluation/reports/2026-09-18-desktop-llama`). The mechanism, read from the attempt records:
the candidate's first `search_recipes` adds a free-text `query` (for example `"query":
"vegetarian"` with `tags` and `maxPrepMinutes`) that matches no recipe, the tool returns
`{"recipes":[]}`, and the candidate then asks a question and the run stops `awaiting_input`
(50 of 56 attempts; 2 more ask a question without searching, and the 4 that complete still fail
their predicates); reference 0.571 all/constrained, 0.571
all/unconstrained, 0.500 state_dependent/constrained, 0.571 state_dependent/unconstrained.

Latency, end-to-end, mean / p50 / p90 / max ms (n 14 each):

| model | tools | grammar | end-to-end |
|---|---|---|---|
| candidate | all | constrained | 1540.1 / 1283 / 1887 / 3686 |
| candidate | all | unconstrained | 746.9 / 653 / 841 / 1572 |
| candidate | state_dependent | constrained | 1378.6 / 1204 / 1880 / 2870 |
| candidate | state_dependent | unconstrained | 671.3 / 605 / 712 / 1450 |
| reference | all | constrained | 20817.6 / 15651 / 35054 / 80775 |
| reference | all | unconstrained | 13694.4 / 12500 / 29364 / 30163 |
| reference | state_dependent | constrained | 16338.3 / 13918 / 34120 / 41721 |
| reference | state_dependent | unconstrained | 12223.2 / 12001 / 28510 / 29473 |

Model switch cost: not applicable: both engines resident.

Exhaustion (`budget-stats-final.log`): candidate **0 / 56**; reference **3 / 56 (0.054)**, all
`denied-vegetarian-save`: one `exhausted(TOOL_CALLS)` (all/constrained, 13 turns, 12 tool calls,
80770 ms, under the 90000 ms deadline) and two `exhausted(REPAIRS)` (both unconstrained cells).
No attempt of either model reached the wall deadline (timeout fraction 0.000 in every cell).

## 7. Estimate (final benchmark, 100 tasks × 3 repeats per model×cell)

From `SUMMARY.md` "Estimate" (wall deadline 90000 ms):

- **expected: 5.62 h** (Σ n × mean)
- **upper: 11.03 h** (Σ n × ((1 − t) × p90 of the non-timeouts + t × wall deadline))

| model / tools / grammar | n | mean ms | p90 ms (non-timeout) | timeout fraction |
|---|---|---|---|---|
| candidate/all/constrained | 300 | 1540.1 | 1887 | 0.000 |
| candidate/all/unconstrained | 300 | 746.9 | 841 | 0.000 |
| candidate/state_dependent/constrained | 300 | 1378.6 | 1880 | 0.000 |
| candidate/state_dependent/unconstrained | 300 | 671.3 | 712 | 0.000 |
| reference/all/constrained | 300 | 20817.6 | 35054 | 0.000 |
| reference/all/unconstrained | 300 | 13694.4 | 29364 | 0.000 |
| reference/state_dependent/constrained | 300 | 16338.3 | 34120 | 0.000 |
| reference/state_dependent/unconstrained | 300 | 12223.2 | 28510 | 0.000 |

The upper bound is under the 48-hour ceiling of spec §5.1, so neither lever (fewer repeats, the
fallback reference) is needed and three repeats stand. The figure assumes the development
tasks' latency is representative of the corpus; corpus tasks with per-candidate `get_recipe`
will run longer than the development mean, which the 4× margin to the ceiling covers.
