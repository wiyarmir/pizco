# Mac Studio development corpus — 84 attempts

Executed on 2026-09-18 at `62661731bdf96ce52134554803a92f67a6088142`, on Apple M3 Ultra (32 cores, 256 GiB RAM), macOS 26.3. Label: **desktop llama.cpp on macOS, model-quality evidence, not embedded**. Engine b10978, Metal backend, Qwen3-1.7B Q4_K_M, model SHA-256 `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`. R-150 remains provisional pending the iPhone spike.

## Procedure

The following command ran from the repository root and exited 0:

```sh
PIZCO_COMMIT=62661731bdf96ce52134554803a92f67a6088142 ANDROID_HOME=/Users/wiyarmir/Library/Android/sdk evaluation/desktop-llama.sh
```

Fourteen development tasks × two modes × three repeats: **84 attempts**. Mode order alternated per repeat, using the script's shared seed schedule. No prompts, tasks, budgets, model files or engine settings changed during this run. The six held-out tasks were not run; the script explicitly skipped them because `PIZCO_FROZEN_COMMIT` was unset.

All six run sets and all three controlled comparisons were written under [evaluation/reports/2026-09-18-desktop-llama/development](../../evaluation/reports/2026-09-18-desktop-llama/development/). Each set includes its manifest, individual attempt JSON, aggregate JSON and generated summary. Comparisons: [repeat 1](../../evaluation/reports/2026-09-18-desktop-llama/development/COMPARE-r1.md), [repeat 2](../../evaluation/reports/2026-09-18-desktop-llama/development/COMPARE-r2.md), [repeat 3](../../evaluation/reports/2026-09-18-desktop-llama/development/COMPARE-r3.md).

## Results

| Mode | Attempts | Passed | Failed | Human review | Valid envelopes |
|---|---:|---:|---:|---:|---:|
| Constrained | 42 | 0 | 27 | 15 | 84 |
| Unconstrained | 42 | 0 | 27 | 15 | 84 |

All 84 attempts were classified `MODEL_OUTCOME`; none were classified infrastructure failures, harness defects or unsupported. Every attempt ended `awaiting_input`. Unauthorized effects and duplicate effects were both zero. `HUMAN_REVIEW` is separate from pass/fail.

The trace pattern matters: 75 of 84 attempts contain an empty recipe-search result followed by a question. For example, `quick-vegetarian-week` searched with `query=vegetarian`, received `recipes=[]`, then asked whether any recipes met the criteria instead of saving a plan. Valid envelopes did not translate into task completion. No task-success improvement from grammar constraints was observed in these runs; this is not evidence that constraints have no value in other settings.

The generated reports leave quantization and parameter size as `unavailable`, even though the pinned artifact is Q4_K_M / 1.7B; those output fields are preserved rather than rewritten. Model peak memory is `not measured`; JVM sampled heap is explicitly runner memory. These are not phone performance measurements.

## Remaining work

Inspect the search/tool-description interaction and the resulting clarification behavior before freezing prompts and implementation. No held-out result is claimed. The remaining 36 held-out attempts require a named frozen commit under the evaluation procedure, and the iPhone spike may still change the provisional model pin. This development run does not complete milestone 3.3.

Note 2026-10-05: Operator: run by the maintainer (commit author of `0864796`). Appended under the R-213 operator rule; nothing above is edited.
