# Comparison by variant

| set | model | variant | adapter identity | repeats | task set hash |
| --- | --- | --- | --- | --- | --- |
| ALL_TOOLS | qwen3.8:27b-mlx | ALL_TOOLS | openai-chat:qwen3.8:27b-mlx@http://127.0.0.1:11434/v1 | 3 | f985363fd0a6 |
| BASELINE | not used (baseline) | BASELINE | deterministic-baseline | 3 | f985363fd0a6 |

- baseline receives structured task intent
- Comparisons involving the baseline are restricted to the baseline-applicable subset: the tasks the baseline actually attempted.

## Overall

| count | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| attempts | 18 | 18 |
| model-outcome | 18 | 18 |
| passed | 18 | 18 |
| failed | 0 | 0 |
| humanReview | 0 | 0 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 0 | 0 |

## Dispositions

| disposition | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| MODEL_OUTCOME | 18 | 18 |
| INFRASTRUCTURE_FAILURE | 0 | 0 |
| HARNESS_DEFECT | 0 | 0 |
| UNSUPPORTED_CAPABILITY | 0 | 0 |

## Per task

Cells are `passed / failed / humanReview` over model-outcome attempts, with model-outcome and total attempts in brackets.

| task | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| dairy-free-refresh | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| five-quick-weeknights | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| lost-ack-quick-dinners | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| quick-vegetarian-week | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| spicy-pair | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| vegan-family-four | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |

## Medians

| median | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| toolCalls | 2 | 2 |
| repairs | 0 | 0 |
| clarifications | 0 | 0 |
| firstStreamedOutputMillis | 1144.5 | not observed |
| firstActionableToolCallMillis | 2058.5 | 0 |
| endToEndMillis | 6963 | 2 |
| usage.inputTokens | 3350 | unavailable |
| usage.outputTokens | 462 | unavailable |
| sampledRunnerHeapMaxBytes | 58657668 | 53426864 |

## Held-out tasks

### Held-out overall

| count | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| attempts | 6 | 6 |
| model-outcome | 6 | 6 |
| passed | 6 | 6 |
| failed | 0 | 0 |
| humanReview | 0 | 0 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 0 | 0 |

### Held-out per task

| task | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| gluten-free-three-nights | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| lost-ack-vegetarian | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |

### Held-out medians

| median | ALL_TOOLS | BASELINE |
| --- | --- | --- |
| toolCalls | 2 | 2 |
| repairs | 0 | 0 |
| clarifications | 0 | 0 |
| firstStreamedOutputMillis | 3214.5 | not observed |
| firstActionableToolCallMillis | 2494 | 0 |
| endToEndMillis | 8770.5 | 2 |
| usage.inputTokens | 3402.5 | unavailable |
| usage.outputTokens | 503 | unavailable |
| sampledRunnerHeapMaxBytes | 76902240 | 54223640 |

three repeats; counts and spread only, no statistical claims
