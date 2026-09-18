# Run set summary

- Model: Qwen3-1.7B-Q4_K_M.gguf
- Digest: b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
- Quantisation: unavailable
- Parameter size: unavailable
- Serving config: {"backend":"metal","engine":"llama.cpp","engineBuild":"b10978","mode":"unconstrained","modelSha256":"b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897","nBatch":512,"nCtx":4096,"seedBase":1,"temperature":0.2,"templateFamily":"chatml","templateSha256":"8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab","topP":0.95}
- Inference mode: desktop-llama
- Variant: ALL_TOOLS
- Repeats: 1
- Pizco commit: 62661731bdf96ce52134554803a92f67a6088142
- Date: 2026-09-18
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: none
- Adapter identity: llama:b139949c5bd7:unconstrained
- Task set hash: bbd213a5025cab7e8cc073c8c8fc850aa3f01ef4d89d7b80c314e95e75b7e5f3
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: unconstrained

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
| count-changed-to-four | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 293 / 293 / 293 | 566 / 566 / 566 | warm |
| dairy-free-refresh | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 347 / 347 / 347 | 699 / 699 / 699 | warm |
| denied-vegetarian-save | denied_write | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 281 / 281 / 281 | 571 / 571 / 571 | warm |
| dinner-plan-no-details | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 309 / 309 / 309 | 636 / 636 / 636 | warm |
| dinners-for-guests | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 312 / 312 / 312 | 580 / 580 / 580 | warm |
| dinners-for-the-week | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 314 / 314 / 314 | 649 / 649 / 649 | warm |
| five-quick-weeknights | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 324 / 324 / 324 | 589 / 589 / 589 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 286 / 286 / 286 | 524 / 524 / 524 | warm |
| paella-not-in-catalogue | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | not observed | 640 / 640 / 640 | warm |
| quick-vegetarian-week | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 431 / 431 / 431 | 686 / 686 / 686 | cold |
| servings-changed-after-save | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 308 / 308 / 308 | 599 / 599 / 599 | warm |
| spicy-pair | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 308 / 308 / 308 | 617 / 617 / 617 | warm |
| sushi-platter-missing | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 319 / 319 / 319 | 613 / 613 / 613 | warm |
| vegan-family-four | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 321 / 321 / 321 | 627 / 627 / 627 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 0 / 1 / 1 | 14 |
| repairs | 0 / 0 / 0 | 14 |
| clarifications | 1 / 1 / 1 | 14 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | 281 / 312 / 431 | 13 |
| endToEndMillis | 524 / 615 / 699 | 14 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | 53427856 / 57454720 / 59471072 | 14 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

No held-out tasks in this run set.

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: unconstrained
- evidence: desktop llama.cpp on macOS, model-quality evidence, not embedded
- model.parameterSize: unavailable
- model.quantization: unavailable
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable
- usage: unavailable

one repeat; counts and spread only, no statistical claims
