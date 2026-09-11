# Run set summary

- Model: qwen3.5:9b-mlx
- Digest: 203e30078279db51132b9e026ceb7bb21330e5b1af67ef190671b375c9770404
- Quantisation: nvfp4
- Parameter size: 
- Serving config: {"context_length":200000,"details":{"family":"","format":"safetensors","parameter_size":"","quantization_level":"nvfp4"},"digest":"203e30078279db51132b9e026ceb7bb21330e5b1af67ef190671b375c9770404","model":"qwen3.5:9b-mlx","name":"qwen3.5:9b-mlx","size":9004182496,"size_vram":9004182496}
- Inference mode: locally served over HTTP
- Variant: ALL_TOOLS
- Repeats: 3
- Pizco commit: 51d627303b0d97d79fb5566e05260d20316f7736
- Date: 2026-09-10
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: 4016 ms
- Adapter identity: openai-chat:qwen3.5:9b-mlx@http://127.0.0.1:11434/v1
- Task set hash: f985363fd0a64acfacb0a1fbb03d617013d971314f1b0b28d6573b3ab7d41ac6
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: deferred in this implementation

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 42 | 42 | 24 | 13 | 5 | 0 | 0 | 0 | 3 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 3 | 9 | 9 | 0 | 7 | 2 | 0 | 0 | 0 | 0 |
| changed_preference | 2 | 6 | 6 | 6 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 2 | 6 | 6 | 0 | 3 | 3 | 0 | 0 | 0 | 3 |
| straightforward | 5 | 15 | 15 | 12 | 3 | 0 | 0 | 0 | 0 | 0 |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| count-changed-to-four | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 9368 / 9571 / 9752 | 3486 / 3558 / 3630 | 21636 / 22342 / 23348 | warm |
| dairy-free-refresh | straightforward | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 9636 / 11645 / 13654 | 3379 / 3388 / 3397 | 10639 / 11184 / 15092 | warm |
| denied-vegetarian-save | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8019 / 9792 / 10760 | 2619 / 2662 / 3193 | 10212 / 12104 / 13075 | warm |
| dinner-plan-no-details | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 5098 / 5202 / 5204 | 3628 / 3663 / 3731 | 5837 / 5909 / 5982 | warm |
| dinners-for-guests | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 6535 / 11456 / 12074 | 4612 / 5251 / 5346 | 7214 / 12061 / 12829 | warm |
| dinners-for-the-week | ambiguous | 3 | 3 | FAILED, HUMAN_REVIEW, HUMAN_REVIEW | 0 | 1 | 2 | 10218 / 10218 / 10218 | 4067 / 4172 / 4955 | 7128 / 7219 / 10771 | warm |
| five-quick-weeknights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 9945 / 10045 / 11893 | 3738 / 4393 / 4397 | 10818 / 10900 / 14103 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8046 / 8742 / 9539 | 3609 / 4071 / 4184 | 8429 / 10107 / 10927 | warm |
| paella-not-in-catalogue | missing_recipe | 3 | 3 | HUMAN_REVIEW, HUMAN_REVIEW, HUMAN_REVIEW | 0 | 0 | 3 | not observed | 5101 / 5120 / 5300 | 7972 / 8003 / 8371 | warm |
| quick-vegetarian-week | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 7656 / 7656 / 7656 | 3000 / 3062 / 3685 | 7264 / 7269 / 9113 | warm |
| servings-changed-after-save | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 7708 / 8150 / 8785 | 2499 / 2634 / 2798 | 15276 / 16371 / 18432 | warm |
| spicy-pair | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 6755 / 7028 / 7093 | 2054 / 2379 / 2454 | 7848 / 8142 / 8221 | warm |
| sushi-platter-missing | missing_recipe | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | not observed | 1888 / 1896 / 1908 | 11588 / 11729 / 12530 | warm |
| vegan-family-four | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8321 / 8402.5 / 8484 | 3010 / 3133 / 3652 | 9014 / 9616 / 9874 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 0 / 2 / 7 | 42 |
| repairs | 0 / 0 / 0 | 42 |
| clarifications | 0 / 0 / 1 | 42 |
| firstStreamedOutputMillis | 5098 / 8763.5 / 13654 | 30 |
| firstActionableToolCallMillis | 1888 / 3609 / 5346 | 41 |
| endToEndMillis | 5837 / 10425.5 / 23348 | 42 |
| usage.inputTokens | 862 / 3166.5 / 10714 | 42 |
| usage.outputTokens | 354 / 639 / 1273 | 42 |
| sampledRunnerHeapMaxBytes | 21702848 / 76414060 / 200329480 | 42 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

### Held-out overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 18 | 18 | 13 | 4 | 1 | 0 | 0 | 0 | 3 |

### Held-out per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 1 | 3 | 3 | 1 | 1 | 1 | 0 | 0 | 0 | 0 |
| changed_preference | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 1 | 3 | 3 | 0 | 3 | 0 | 0 | 0 | 0 | 3 |
| straightforward | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |

### Held-out per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| beef-wellington-and-duck | missing_recipe | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | not observed | 2999 / 3237 / 3271 | 13694 / 15275 / 15963 | warm |
| denied-party-week | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8883 / 9434 / 9664 | 2601 / 2614 / 2693 | 11855 / 12256 / 12464 | warm |
| diet-changed-to-vegan | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 7976 / 8477 / 8480 | 2504 / 2516 / 2608 | 22770 / 23755 / 24606 | warm |
| gluten-free-three-nights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 9040 / 9324 / 9855 | 2834 / 2881 / 3070 | 10542 / 10546 / 10801 | warm |
| lost-ack-vegetarian | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 6715 / 6721 / 7386 | 2802 / 2815 / 3010 | 7982 / 8041 / 8763 | warm |
| two-dinners-unspecified | ambiguous | 3 | 3 | HUMAN_REVIEW, FAILED, PASSED | 1 | 1 | 1 | 9370 / 13326.5 / 17283 | 1905 / 3696 / 3854 | 4372 / 9879 / 17696 | warm |

### Held-out measure spread

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 2 / 8 | 18 |
| repairs | 0 / 0 / 0 | 18 |
| clarifications | 0 / 0 / 1 | 18 |
| firstStreamedOutputMillis | 6715 / 8961.5 / 17283 | 14 |
| firstActionableToolCallMillis | 1905 / 2824.5 / 3854 | 18 |
| endToEndMillis | 4372 / 12055.5 / 24606 | 18 |
| usage.inputTokens | 1934 / 3186 / 10778 | 18 |
| usage.outputTokens | 266 / 719.5 / 1377 | 18 |
| sampledRunnerHeapMaxBytes | 19335392 / 99186592 / 187935376 | 18 |

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: deferred in this implementation
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable

three repeats; counts and spread only, no statistical claims
