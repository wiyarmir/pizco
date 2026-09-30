# Comparison by mode

| set | model | variant | adapter identity | repeats | task set hash |
| --- | --- | --- | --- | --- | --- |
| constrained | Qwen3-1.7B-Q4_K_M.gguf | ALL_TOOLS | llama:b139949c5bd7:constrained | 1 | 22130c595e47 |
| unconstrained | Qwen3-1.7B-Q4_K_M.gguf | ALL_TOOLS | llama:b139949c5bd7:unconstrained | 1 | 22130c595e47 |

## Overall

| count | constrained | unconstrained |
| --- | --- | --- |
| attempts | 0 | 0 |
| model-outcome | 0 | 0 |
| passed | 0 | 0 |
| failed | 0 | 0 |
| humanReview | 0 | 0 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 0 | 0 |

## Dispositions

| disposition | constrained | unconstrained |
| --- | --- | --- |
| MODEL_OUTCOME | 0 | 0 |
| INFRASTRUCTURE_FAILURE | 0 | 0 |
| HARNESS_DEFECT | 0 | 0 |
| UNSUPPORTED_CAPABILITY | 0 | 0 |

## Per task

Cells are `passed / failed / humanReview` over model-outcome attempts, with model-outcome and total attempts in brackets.

| task | constrained | unconstrained |
| --- | --- | --- |
| — | — | — |

## Medians

| median | constrained | unconstrained |
| --- | --- | --- |
| toolCalls | not observed | not observed |
| repairs | not observed | not observed |
| clarifications | not observed | not observed |
| firstStreamedOutputMillis | not observed | not observed |
| firstActionableToolCallMillis | not observed | not observed |
| endToEndMillis | not observed | not observed |
| usage.inputTokens | unavailable | unavailable |
| usage.outputTokens | unavailable | unavailable |
| sampledRunnerHeapMaxBytes | not observed | not observed |

## Held-out tasks

### Held-out overall

| count | constrained | unconstrained |
| --- | --- | --- |
| attempts | 6 | 6 |
| model-outcome | 6 | 6 |
| passed | 0 | 0 |
| failed | 4 | 4 |
| humanReview | 2 | 2 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 0 | 0 |

### Held-out per task

| task | constrained | unconstrained |
| --- | --- | --- |
| beef-wellington-and-duck | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |
| denied-party-week | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| diet-changed-to-vegan | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| gluten-free-three-nights | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| lost-ack-vegetarian | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| two-dinners-unspecified | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |

### Held-out medians

| median | constrained | unconstrained |
| --- | --- | --- |
| toolCalls | 1 | 1 |
| repairs | 0 | 0 |
| clarifications | 1 | 1 |
| firstStreamedOutputMillis | not observed | not observed |
| firstActionableToolCallMillis | 613.5 | 322 |
| endToEndMillis | 1270.5 | 645.5 |
| usage.inputTokens | unavailable | unavailable |
| usage.outputTokens | unavailable | unavailable |
| sampledRunnerHeapMaxBytes | 56447668 | 54441056 |

one repeat; counts and spread only, no statistical claims
