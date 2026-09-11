# Run set summary

- Model: qwen3.8:27b-mlx
- Digest: 5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e
- Quantisation: nvfp4
- Parameter size: 
- Serving config: {"context_length":200000,"details":{"family":"","format":"safetensors","parameter_size":"","quantization_level":"nvfp4"},"digest":"5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e","model":"qwen3.8:27b-mlx","name":"qwen3.8:27b-mlx","size":34689506964,"size_vram":34689506964}
- Inference mode: locally served over HTTP
- Variant: STATE_DEPENDENT_TOOLS
- Repeats: 3
- Pizco commit: 51d627303b0d97d79fb5566e05260d20316f7736
- Date: 2026-09-10
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: 1521 ms
- Adapter identity: openai-chat:qwen3.8:27b-mlx@http://127.0.0.1:11434/v1
- Task set hash: f985363fd0a64acfacb0a1fbb03d617013d971314f1b0b28d6573b3ab7d41ac6
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: deferred in this implementation

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 42 | 42 | 33 | 2 | 7 | 0 | 0 | 0 | 0 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 3 | 9 | 9 | 2 | 0 | 7 | 0 | 0 | 0 | 0 |
| changed_preference | 2 | 6 | 6 | 6 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 2 | 6 | 6 | 6 | 0 | 0 | 0 | 0 | 0 | 0 |
| straightforward | 5 | 15 | 15 | 13 | 2 | 0 | 0 | 0 | 0 | 0 |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| count-changed-to-four | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 2227 / 2242 / 2916 | 3050 / 3236 / 3718 | 18220 / 21588 / 29174 | warm |
| dairy-free-refresh | straightforward | 3 | 3 | FAILED, PASSED, FAILED | 1 | 2 | 0 | 5426 / 6235 / 6530 | 6772 / 7494 / 7866 | 16652 / 18304 / 20571 | warm |
| denied-vegetarian-save | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1333 / 1449 / 2476 | 2122 / 2238 / 3267 | 9985 / 10320 / 12400 | warm |
| dinner-plan-no-details | ambiguous | 3 | 3 | HUMAN_REVIEW, HUMAN_REVIEW, HUMAN_REVIEW | 0 | 0 | 3 | 2412 / 2422 / 2500 | not observed | 3853 / 4020 / 4181 | warm |
| dinners-for-guests | ambiguous | 3 | 3 | HUMAN_REVIEW, HUMAN_REVIEW, HUMAN_REVIEW | 0 | 0 | 3 | 2178 / 2477 / 2550 | not observed | 4409 / 4942 / 4973 | warm |
| dinners-for-the-week | ambiguous | 3 | 3 | PASSED, PASSED, HUMAN_REVIEW | 2 | 0 | 1 | 3935 / 4307 / 4561 | 7058 / 7320.5 / 7583 | 5201 / 12266 / 14160 | warm |
| five-quick-weeknights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1958 / 2031 / 2063 | 2963 / 3045 / 3096 | 9638 / 10235 / 11855 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 3035 / 3192 / 3273 | 4041 / 4184 / 4210 | 11266 / 11594 / 13889 | warm |
| paella-not-in-catalogue | missing_recipe | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 2508 / 3778 / 3870 | 3162 / 4495 / 4610 | 9555 / 10667 / 10990 | warm |
| quick-vegetarian-week | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1426 / 1534 / 2466 | 2602 / 2682 / 3648 | 9638 / 10556 / 12759 | warm |
| servings-changed-after-save | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1251 / 1464 / 2439 | 2014 / 2284 / 3270 | 15655 / 16837 / 18075 | warm |
| spicy-pair | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1371 / 1415 / 1497 | 2190 / 2292 / 2319 | 10440 / 11262 / 11602 | warm |
| sushi-platter-missing | missing_recipe | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1586 / 3187 / 3220 | 2251 / 3862 / 3919 | 9542 / 10493 / 18146 | warm |
| vegan-family-four | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1403 / 1426 / 1653 | 2606 / 2615 / 2862 | 8930 / 9511 / 10517 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 0 / 2 / 5 | 42 |
| repairs | 0 / 0 / 1 | 42 |
| clarifications | 0 / 0 / 1 | 42 |
| firstStreamedOutputMillis | 1251 / 2430.5 / 6530 | 42 |
| firstActionableToolCallMillis | 2014 / 3162 / 7866 | 35 |
| endToEndMillis | 3853 / 10828.5 / 29174 | 42 |
| usage.inputTokens | 722 / 3325.5 / 9979 | 42 |
| usage.outputTokens | 201 / 501 / 1283 | 42 |
| sampledRunnerHeapMaxBytes | 23793312 / 74936112 / 126333720 | 42 |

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
| beef-wellington-and-duck | missing_recipe | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 974 / 1059 / 1117 | 4695 / 4732 / 5016 | 8632 / 8779 / 9280 | warm |
| denied-party-week | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 2149 / 2952 / 3117 | 3213 / 3874 / 3981 | 14025 / 14214 / 16073 | warm |
| diet-changed-to-vegan | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1447 / 1472 / 1896 | 2083 / 2128 / 2612 | 21611 / 22046 / 24511 | warm |
| gluten-free-three-nights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 2037 / 2056 / 2058 | 3229 / 3251 / 3295 | 10320 / 10739 / 10924 | warm |
| lost-ack-vegetarian | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1711 / 1758 / 1762 | 2919 / 2933 / 2939 | 9767 / 10894 / 13238 | warm |
| two-dinners-unspecified | ambiguous | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 3861 / 4023 / 4107 | 4753 / 4929 / 4969 | 8072 / 8113 / 8201 | warm |

### Held-out measure spread

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 1.5 / 4 | 18 |
| repairs | 0 / 0 / 1 | 18 |
| clarifications | 0 / 0 / 0 | 18 |
| firstStreamedOutputMillis | 974 / 1966.5 / 4107 | 18 |
| firstActionableToolCallMillis | 2083 / 3273 / 5016 | 18 |
| endToEndMillis | 8072 / 10816.5 / 24511 | 18 |
| usage.inputTokens | 1886 / 3111 / 8612 | 18 |
| usage.outputTokens | 358 / 513 / 1105 | 18 |
| sampledRunnerHeapMaxBytes | 15711832 / 67464204 / 117417672 | 18 |

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: deferred in this implementation
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable

three repeats; counts and spread only, no statistical claims
