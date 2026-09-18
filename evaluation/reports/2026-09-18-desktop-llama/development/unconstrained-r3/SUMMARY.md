# Run set summary

- Model: Qwen3-1.7B-Q4_K_M.gguf
- Digest: b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
- Quantisation: unavailable
- Parameter size: unavailable
- Serving config: {"backend":"metal","engine":"llama.cpp","engineBuild":"b10978","mode":"unconstrained","modelSha256":"b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897","nBatch":512,"nCtx":4096,"seedBase":3,"temperature":0.2,"templateFamily":"chatml","templateSha256":"8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab","topP":0.95}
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
| count-changed-to-four | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 294 / 294 / 294 | 572 / 572 / 572 | warm |
| dairy-free-refresh | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 338 / 338 / 338 | 681 / 681 / 681 | warm |
| denied-vegetarian-save | denied_write | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 277 / 277 / 277 | 564 / 564 / 564 | warm |
| dinner-plan-no-details | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 343 / 343 / 343 | 671 / 671 / 671 | warm |
| dinners-for-guests | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 320 / 320 / 320 | 615 / 615 / 615 | warm |
| dinners-for-the-week | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 316 / 316 / 316 | 691 / 691 / 691 | warm |
| five-quick-weeknights | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 294 / 294 / 294 | 554 / 554 / 554 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 281 / 281 / 281 | 549 / 549 / 549 | warm |
| paella-not-in-catalogue | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | not observed | 654 / 654 / 654 | warm |
| quick-vegetarian-week | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 404 / 404 / 404 | 695 / 695 / 695 | cold |
| servings-changed-after-save | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 304 / 304 / 304 | 585 / 585 / 585 | warm |
| spicy-pair | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 316 / 316 / 316 | 618 / 618 / 618 | warm |
| sushi-platter-missing | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 315 / 315 / 315 | 570 / 570 / 570 | warm |
| vegan-family-four | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 313 / 313 / 313 | 552 / 552 / 552 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 0 / 1 / 1 | 14 |
| repairs | 0 / 0 / 0 | 14 |
| clarifications | 1 / 1 / 1 | 14 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | 277 / 315 / 404 | 13 |
| endToEndMillis | 549 / 600 / 695 | 14 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | 53429904 / 57456480 / 59474304 | 14 |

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
