# Development prompt tuning — Mac Studio, 2026-09-22

R-226 was implemented in `415d439`: search_recipes properties describe the existing substring/title/ingredient search and AND-combined filters, and the llama ask_user action is restricted to missing information only the user can provide, matching HTTP. Neither search semantics nor grading was changed. The old development reports were preserved, and no held-out task was inspected or executed for this tuning.

## Validation and run

The following checks passed before committing the prompt change:

```sh
ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk ./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test jsNodeTest
```

From the prompt commit, the following command executed all 84 development attempts and three controlled mode comparisons and exited 0:

```sh
PIZCO_COMMIT=$(git rev-parse HEAD) PIZCO_RUN_LABEL=prompt-tuning PIZCO_PARTITION=development ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk evaluation/desktop-llama.sh
```

[Raw run sets and comparisons](../../evaluation/reports/2026-09-22-desktop-llama-prompt-tuning/development/) record the full commit, hardware, model identity, seeds, sampling, task revisions, tool traces and grades. Label: **desktop llama.cpp on macOS, model-quality evidence, not embedded**. Engine b10978, Metal, pinned Qwen3-1.7B Q4_K_M. The model ruling remains provisional pending the iPhone spike.

## Result

| Mode | Attempts | Passed | Failed | Human review | Valid response envelopes |
|---|---:|---:|---:|---:|---:|
| Constrained | 42 | 0 | 27 | 15 | 88 |
| Unconstrained | 42 | 0 | 27 | 15 | 88 |

There was **no aggregate task-success improvement** over September 18. Eighty attempts ended awaiting_input; four reached completed but still failed task predicates. Seventy-five of 84 traces still contain an empty recipe-search result. These descriptions alone did not correct the small model's search/clarification behavior. A completed run and a valid envelope do not establish a correct task outcome.

The two prompt changes were applied together, so this run does not isolate their individual effect. Reports are preserved as observed; no additional tuning or grading change was made after seeing results. No frozen commit has been selected and the 36 held-out attempts remain untouched.

## Hardware availability

During this session adb listed no Pixel and devicectl listed the iPhone 13 mini as unavailable. Pixel run4, iPhone model confirmation, and the iOS device suite were not run. The passing JVM/native-host checks are not substitutes for that device evidence.

Note 2026-10-05: Operator: run by the maintainer (commit author of `038df31`). Appended under the R-213 operator rule; nothing above is edited.
