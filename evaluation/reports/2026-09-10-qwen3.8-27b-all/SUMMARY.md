# Run set summary

- Model: qwen3.8:27b-mlx
- Digest: 5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e
- Quantisation: nvfp4
- Parameter size: 
- Serving config: {"context_length":200000,"details":{"family":"","format":"safetensors","parameter_size":"","quantization_level":"nvfp4"},"digest":"5642e97495e1a088883805981563dcdc4a040c2f53388b7a41d1f24d3622cf7e","model":"qwen3.8:27b-mlx","name":"qwen3.8:27b-mlx","size":29224193752,"size_vram":29224193752}
- Inference mode: locally served over HTTP
- Variant: ALL_TOOLS
- Repeats: 3
- Pizco commit: 51d627303b0d97d79fb5566e05260d20316f7736
- Date: 2026-09-10
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: 1331 ms
- Adapter identity: openai-chat:qwen3.8:27b-mlx@http://127.0.0.1:11434/v1
- Task set hash: f985363fd0a64acfacb0a1fbb03d617013d971314f1b0b28d6573b3ab7d41ac6
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: deferred in this implementation

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 42 | 42 | 34 | 3 | 5 | 0 | 0 | 0 | 0 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 3 | 9 | 9 | 1 | 3 | 5 | 0 | 0 | 0 | 0 |
| changed_preference | 2 | 6 | 6 | 6 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 2 | 6 | 6 | 6 | 0 | 0 | 0 | 0 | 0 | 0 |
| straightforward | 5 | 15 | 15 | 15 | 0 | 0 | 0 | 0 | 0 | 0 |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| count-changed-to-four | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1793 / 1814 / 2108 | 2572 / 2611 / 2953 | 24822 / 26676 / 29402 | warm |
| dairy-free-refresh | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 849 / 867 / 938 | 3383 / 3463 / 3557 | 8957 / 10704 / 14883 | warm |
| denied-vegetarian-save | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 2992 / 3005 / 3135 | 3672 / 3732 / 3878 | 12661 / 13128 / 16289 | warm |
| dinner-plan-no-details | ambiguous | 3 | 3 | FAILED, HUMAN_REVIEW, FAILED | 0 | 2 | 1 | 2315 / 2690 / 2790 | not observed | 4563 / 4565 / 4788 | warm |
| dinners-for-guests | ambiguous | 3 | 3 | HUMAN_REVIEW, HUMAN_REVIEW, HUMAN_REVIEW | 0 | 0 | 3 | 1429 / 1472 / 1622 | not observed | 3115 / 3132 / 3716 | warm |
| dinners-for-the-week | ambiguous | 3 | 3 | HUMAN_REVIEW, FAILED, PASSED | 1 | 1 | 1 | 1989 / 2723 / 2903 | 3495 / 3754 / 3779 | 6237 / 6731 / 9073 | warm |
| five-quick-weeknights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1288 / 1295 / 1416 | 2006 / 2013 / 2136 | 5563 / 5564 / 6733 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1229 / 1261 / 1273 | 2104 / 2111 / 2133 | 6082 / 6280 / 6824 | warm |
| paella-not-in-catalogue | missing_recipe | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 2380 / 2722 / 5031 | 3323 / 3494 / 5598 | 8483 / 8635 / 13629 | warm |
| quick-vegetarian-week | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 960 / 963 / 2974 | 1773 / 1780 / 4171 | 6366 / 7566 / 11426 | warm |
| servings-changed-after-save | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1671 / 2662 / 2812 | 2254 / 3178 / 3511 | 15931 / 16306 / 17264 | warm |
| spicy-pair | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 822 / 882 / 4650 | 1192 / 1397 / 1470 | 7102 / 7454 / 8227 | warm |
| sushi-platter-missing | missing_recipe | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1500 / 1857 / 1879 | 2279 / 2652 / 2690 | 11348 / 11903 / 16338 | warm |
| vegan-family-four | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 950 / 1060 / 2860 | 1730 / 1781 / 3629 | 6298 / 6655 / 9444 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 0 / 2 / 4 | 42 |
| repairs | 0 / 0 / 1 | 42 |
| clarifications | 0 / 0 / 1 | 42 |
| firstStreamedOutputMillis | 822 / 1803.5 / 5031 | 42 |
| firstActionableToolCallMillis | 1192 / 2671 / 5598 | 36 |
| endToEndMillis | 3115 / 8355 / 29402 | 42 |
| usage.inputTokens | 855 / 3250 / 8952 | 42 |
| usage.outputTokens | 194 / 465.5 / 1268 | 42 |
| sampledRunnerHeapMaxBytes | 22164184 / 70012760 / 117080088 | 42 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

### Held-out overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 18 | 18 | 13 | 5 | 0 | 0 | 0 | 0 | 3 |

### Held-out per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 1 | 3 | 3 | 1 | 2 | 0 | 0 | 0 | 0 | 0 |
| changed_preference | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 1 | 3 | 3 | 0 | 3 | 0 | 0 | 0 | 0 | 3 |
| straightforward | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |

### Held-out per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| beef-wellington-and-duck | missing_recipe | 3 | 3 | FAILED, FAILED, FAILED | 0 | 3 | 0 | 1101 / 1136 / 1537 | 5584 / 6060 / 6457 | 7947 / 7997 / 8703 | warm |
| denied-party-week | denied_write | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 3217 / 3441 / 3443 | 4055 / 4114 / 4455 | 13799 / 14208 / 15595 | warm |
| diet-changed-to-vegan | changed_preference | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1838 / 1881 / 2803 | 2515 / 2586 / 3386 | 20801 / 23545 / 25409 | warm |
| gluten-free-three-nights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 3469 / 3572 / 4043 | 2086 / 2118 / 2162 | 6067 / 6072 / 7064 | warm |
| lost-ack-vegetarian | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | 1506 / 1635 / 2960 | 2826 / 2878 / 4388 | 10477 / 11176 / 13723 | warm |
| two-dinners-unspecified | ambiguous | 3 | 3 | PASSED, FAILED, FAILED | 1 | 2 | 0 | 3161 / 3235 / 3450 | 3965 / 4036 / 4332 | 5814 / 5852 / 13064 | warm |

### Held-out measure spread

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 2 / 5 | 18 |
| repairs | 0 / 0 / 1 | 18 |
| clarifications | 0 / 0 / 1 | 18 |
| firstStreamedOutputMillis | 1101 / 3060.5 / 4043 | 18 |
| firstActionableToolCallMillis | 2086 / 4000.5 / 6457 | 18 |
| endToEndMillis | 5814 / 10826.5 / 25409 | 18 |
| usage.inputTokens | 2160 / 3122 / 12163 | 18 |
| usage.outputTokens | 349 / 513 / 1144 | 18 |
| sampledRunnerHeapMaxBytes | 26853264 / 74265872 / 111917528 | 18 |

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: deferred in this implementation
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable

three repeats; counts and spread only, no statistical claims
