# Run set summary

- Model: qwen3.5:9b-mlx
- Digest: 203e30078279db51132b9e026ceb7bb21330e5b1af67ef190671b375c9770404
- Quantisation: nvfp4
- Parameter size: 
- Serving config: {"context_length":200000,"details":{"family":"","format":"safetensors","parameter_size":"","quantization_level":"nvfp4"},"digest":"203e30078279db51132b9e026ceb7bb21330e5b1af67ef190671b375c9770404","model":"qwen3.5:9b-mlx","name":"qwen3.5:9b-mlx","size":17613712352,"size_vram":17613712352}
- Inference mode: locally served over HTTP
- Variant: STATE_DEPENDENT_TOOLS
- Repeats: 3
- Pizco commit: 51d627303b0d97d79fb5566e05260d20316f7736
- Date: 2026-09-10
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: 590 ms
- Adapter identity: openai-chat:qwen3.5:9b-mlx@http://127.0.0.1:11434/v1
- Task set hash: f985363fd0a64acfacb0a1fbb03d617013d971314f1b0b28d6573b3ab7d41ac6
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: deferred in this implementation

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 42 | 42 | 28 | 9 | 5 | 0 | 0 | 0 | 0 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 3 | 9 | 9 | 0 | 9 | 0 | 0 | 0 | 0 | 0 |
| changed_preference | 2 | 6 | 6 | 6 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 2 | 6 | 6 | 1 | 0 | 5 | 0 | 0 | 0 | 0 |
| straightforward | 5 | 15 | 15 | 15 | 0 | 0 | 0 | 0 | 0 | 0 |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| count-changed-to-four | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8946 / 9067 / 10610 | 3613 / 3683 / 4652 | 22050 / 23114 / 23786 | warm |
| dairy-free-refresh | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 12811 / 14359 / 14531 | 2771 / 2854 / 2961 | 14280 / 15859 / 15978 | warm |
| denied-vegetarian-save | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8924 / 9003 / 9537 | 2737 / 2801 / 3083 | 11081 / 11279 / 11806 | warm |
| dinner-plan-no-details | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 5788 / 6127 / 6174 | 3849 / 4006 / 4103 | 7064 / 7443 / 7630 | warm |
| dinners-for-guests | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 12605 / 14689 / 17410 | 3505 / 6689 / 6726 | 15238 / 17639 / 20577 | warm |
| dinners-for-the-week | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 12241 / 12347 / 15494 | 4227 / 4329 / 4605 | 14633 / 16101 / 18828 | warm |
| five-quick-weeknights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8418 / 9932 / 10079 | 2719 / 3905 / 4193 | 10059 / 11846 / 11944 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8555 / 8667 / 9328 | 2946 / 3055 / 3060 | 9882 / 9945 / 10383 | warm |
| paella-not-in-catalogue | missing_recipe | 3 | 3 | HUMAN_REVIEW, HUMAN_REVIEW, HUMAN_REVIEW | 0 | 0 | 3 | not observed | 1956 / 2228 / 2242 | 3924 / 4326 / 4963 | warm |
| quick-vegetarian-week | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 6046 / 7186 / 7483 | 2156 / 2875 / 2959 | 7405 / 8969 / 9320 | warm |
| servings-changed-after-save | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 7488 / 7547 / 8297 | 2496 / 2633 / 2915 | 15654 / 16141 / 16575 | warm |
| spicy-pair | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 7691 / 7954 / 9909 | 3024 / 3065 / 3551 | 8887 / 9255 / 10323 | warm |
| sushi-platter-missing | missing_recipe | 3 | 3 | HUMAN_REVIEW, HUMAN_REVIEW, PASSED | 1 | 0 | 2 | 17699 / 17699 / 17699 | 2141 / 2147 / 2180 | 4148 / 7667 / 18842 | warm |
| vegan-family-four | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8505 / 8693 / 10381 | 2957 / 3047 / 3155 | 10257 / 10485 / 12111 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 2 / 5 | 42 |
| repairs | 0 / 0 / 0 | 42 |
| clarifications | 0 / 0 / 1 | 42 |
| firstStreamedOutputMillis | 5788 / 9003 / 17699 | 37 |
| firstActionableToolCallMillis | 1956 / 3035.5 / 6726 | 42 |
| endToEndMillis | 3924 / 11180 / 23786 | 42 |
| usage.inputTokens | 1503 / 3162 / 10438 | 42 |
| usage.outputTokens | 234 / 673 / 1337 | 42 |
| sampledRunnerHeapMaxBytes | 26006000 / 78975860 / 205805448 | 42 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

### Held-out overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 18 | 18 | 12 | 6 | 0 | 0 | 0 | 0 | 3 |

### Held-out per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 1 | 3 | 3 | 0 | 3 | 0 | 0 | 0 | 0 | 0 |
| changed_preference | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 1 | 3 | 3 | 0 | 3 | 0 | 0 | 0 | 0 | 3 |
| straightforward | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |

### Held-out per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| beef-wellington-and-duck | missing_recipe | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | not observed | 2668 / 7071 / 7256 | 12821 / 16508 / 17200 | warm |
| denied-party-week | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 9597 / 10068 / 16396 | 2546 / 2694 / 3729 | 12050 / 12520 / 19051 | warm |
| diet-changed-to-vegan | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 7395 / 7811 / 8193 | 2711 / 2766 / 2881 | 19297 / 27492 / 28372 | warm |
| gluten-free-three-nights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 9740 / 9822 / 10020 | 3050 / 3096 / 3101 | 10470 / 10786 / 11353 | warm |
| lost-ack-vegetarian | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 8152 / 8480 / 9005 | 2940 / 3136 / 3183 | 9607 / 10064 / 10807 | warm |
| two-dinners-unspecified | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 7166 / 7365 / 7380 | 2033 / 2058 / 2169 | 9898 / 10095 / 10318 | warm |

### Held-out measure spread

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 2 / 8 | 18 |
| repairs | 0 / 0 / 1 | 18 |
| clarifications | 0 / 0 / 0 | 18 |
| firstStreamedOutputMillis | 7166 / 8480 / 16396 | 15 |
| firstActionableToolCallMillis | 2033 / 2910.5 / 7256 | 18 |
| endToEndMillis | 9607 / 11701.5 / 28372 | 18 |
| usage.inputTokens | 2711 / 3225 / 9090 | 18 |
| usage.outputTokens | 548 / 676 / 1625 | 18 |
| sampledRunnerHeapMaxBytes | 18339520 / 92042620 / 194003688 | 18 |

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: deferred in this implementation
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable

three repeats; counts and spread only, no statistical claims
