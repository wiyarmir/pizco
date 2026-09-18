# Run set summary

- Model: Qwen3-1.7B-Q4_K_M.gguf
- Digest: b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
- Quantisation: unavailable
- Parameter size: unavailable
- Serving config: {"backend":"metal","engine":"llama.cpp","engineBuild":"b10978","mode":"constrained","modelSha256":"b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897","nBatch":512,"nCtx":4096,"seedBase":1,"temperature":0.2,"templateFamily":"chatml","templateSha256":"8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab","topP":0.95}
- Inference mode: desktop-llama
- Variant: ALL_TOOLS
- Repeats: 1
- Pizco commit: 62661731bdf96ce52134554803a92f67a6088142
- Date: 2026-09-18
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: none
- Adapter identity: llama:b139949c5bd7:constrained
- Task set hash: bbd213a5025cab7e8cc073c8c8fc850aa3f01ef4d89d7b80c314e95e75b7e5f3
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: constrained

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 14 | 14 | 0 | 9 | 5 | 0 | 0 | 0 | 0 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 3 | 3 | 3 | 0 | 0 | 3 | 0 | 0 | 0 | 0 |
| changed_preference | 2 | 2 | 2 | 0 | 2 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 1 | 1 | 0 | 1 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 1 | 1 | 0 | 1 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 2 | 2 | 2 | 0 | 0 | 2 | 0 | 0 | 0 | 0 |
| straightforward | 5 | 5 | 5 | 0 | 5 | 0 | 0 | 0 | 0 | 0 |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| count-changed-to-four | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 577 / 577 / 577 | 1309 / 1309 / 1309 | warm |
| dairy-free-refresh | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 653 / 653 / 653 | 1133 / 1133 / 1133 | warm |
| denied-vegetarian-save | denied_write | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 603 / 603 / 603 | 1367 / 1367 / 1367 | warm |
| dinner-plan-no-details | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 623 / 623 / 623 | 1390 / 1390 / 1390 | warm |
| dinners-for-guests | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 620 / 620 / 620 | 1194 / 1194 / 1194 | warm |
| dinners-for-the-week | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 623 / 623 / 623 | 1394 / 1394 / 1394 | warm |
| five-quick-weeknights | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 596 / 596 / 596 | 1109 / 1109 / 1109 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 589 / 589 / 589 | 1050 / 1050 / 1050 | warm |
| paella-not-in-catalogue | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 664 / 664 / 664 | 1463 / 1463 / 1463 | warm |
| quick-vegetarian-week | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 723 / 723 / 723 | 1193 / 1193 / 1193 | cold |
| servings-changed-after-save | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 633 / 633 / 633 | 1295 / 1295 / 1295 | warm |
| spicy-pair | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 622 / 622 / 622 | 1300 / 1300 / 1300 | warm |
| sushi-platter-missing | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 670 / 670 / 670 | 1250 / 1250 / 1250 | warm |
| vegan-family-four | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 621 / 621 / 621 | 1309 / 1309 / 1309 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 1 / 1 | 14 |
| repairs | 0 / 0 / 0 | 14 |
| clarifications | 1 / 1 / 1 | 14 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | 577 / 622.5 / 723 | 14 |
| endToEndMillis | 1050 / 1297.5 / 1463 | 14 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | 55443576 / 60476804 / 65510024 | 14 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

No held-out tasks in this run set.

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: constrained
- evidence: desktop llama.cpp on macOS, model-quality evidence, not embedded
- model.parameterSize: unavailable
- model.quantization: unavailable
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable
- usage: unavailable

one repeat; counts and spread only, no statistical claims
