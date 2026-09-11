# Run set summary

- Model: not used (baseline)
- Digest: not used (baseline)
- Quantisation: not used (baseline)
- Parameter size: not used (baseline)
- Serving config: not used (baseline)
- Inference mode: deterministic baseline
- Variant: BASELINE
- Repeats: 3
- Pizco commit: 51d627303b0d97d79fb5566e05260d20316f7736
- Date: 2026-09-10
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 26.3
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: none
- Adapter identity: deterministic-baseline
- Task set hash: f985363fd0a64acfacb0a1fbb03d617013d971314f1b0b28d6573b3ab7d41ac6
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: deferred in this implementation

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 42 | 18 | 18 | 0 | 0 | 0 | 0 | 24 | 0 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 3 | 9 | 0 | 0 | 0 | 0 | 0 | 0 | 9 | 0 |
| changed_preference | 2 | 6 | 0 | 0 | 0 | 0 | 0 | 0 | 6 | 0 |
| denied_write | 1 | 3 | 0 | 0 | 0 | 0 | 0 | 0 | 3 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 2 | 6 | 0 | 0 | 0 | 0 | 0 | 0 | 6 | 0 |
| straightforward | 5 | 15 | 15 | 15 | 0 | 0 | 0 | 0 | 0 | 0 |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| count-changed-to-four | changed_preference | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| dairy-free-refresh | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 2 / 2 / 2 | warm |
| denied-vegetarian-save | denied_write | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| dinner-plan-no-details | ambiguous | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| dinners-for-guests | ambiguous | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| dinners-for-the-week | ambiguous | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| five-quick-weeknights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 1 / 1 / 2 | warm |
| lost-ack-quick-dinners | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 2 / 2 / 2 | warm |
| paella-not-in-catalogue | missing_recipe | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| quick-vegetarian-week | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 1 / 1 / 60 | 4 / 5 / 79 | cold/warm |
| servings-changed-after-save | changed_preference | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| spicy-pair | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 2 / 2 / 2 | warm |
| sushi-platter-missing | missing_recipe | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| vegan-family-four | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 3 / 3 / 3 | warm |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 2 / 2 / 2 | 18 |
| repairs | 0 / 0 / 0 | 18 |
| clarifications | 0 / 0 / 0 | 18 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | 0 / 0 / 60 | 18 |
| endToEndMillis | 1 / 2 / 79 | 18 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | 44907032 / 53426864 / 65553544 | 18 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

### Held-out overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 18 | 6 | 6 | 0 | 0 | 0 | 0 | 12 | 0 |

### Held-out per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 1 | 3 | 0 | 0 | 0 | 0 | 0 | 0 | 3 | 0 |
| changed_preference | 1 | 3 | 0 | 0 | 0 | 0 | 0 | 0 | 3 | 0 |
| denied_write | 1 | 3 | 0 | 0 | 0 | 0 | 0 | 0 | 3 | 0 |
| lost_acknowledgement | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 1 | 3 | 0 | 0 | 0 | 0 | 0 | 0 | 3 | 0 |
| straightforward | 1 | 3 | 3 | 3 | 0 | 0 | 0 | 0 | 0 | 0 |

### Held-out per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| beef-wellington-and-duck | missing_recipe | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| denied-party-week | denied_write | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| diet-changed-to-vegan | changed_preference | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |
| gluten-free-three-nights | straightforward | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 2 / 2 / 2 | warm |
| lost-ack-vegetarian | lost_acknowledgement | 3 | 3 | PASSED, PASSED, PASSED | 3 | 0 | 0 | not observed | 0 / 0 / 0 | 2 / 2 / 8 | warm |
| two-dinners-unspecified | ambiguous | 3 | 0 | UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY, UNSUPPORTED_CAPABILITY | 0 | 0 | 0 | not observed | not observed | not observed | warm |

### Held-out measure spread

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 2 / 2 / 2 | 6 |
| repairs | 0 / 0 / 0 | 6 |
| clarifications | 0 / 0 / 0 | 6 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | 0 / 0 / 0 | 6 |
| endToEndMillis | 2 / 2 / 8 | 6 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | 48933600 / 54223640 / 63540256 | 6 |

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: deferred in this implementation
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling: not used (baseline)
- usage: unavailable

## Baseline

- baseline receives structured task intent
- Comparisons involving the baseline are restricted to the baseline-applicable subset: the tasks the baseline actually attempted.

three repeats; counts and spread only, no statistical claims
