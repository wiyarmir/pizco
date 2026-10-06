# Comparison by mode

| set | model | variant | adapter identity | repeats | task set hash |
| --- | --- | --- | --- | --- | --- |
| constrained | Qwen3-1.7B-Q4_K_M.gguf | ALL_TOOLS | llama:b139949c5bd7:constrained | 1 | bbd213a5025c |
| unconstrained | Qwen3-1.7B-Q4_K_M.gguf | ALL_TOOLS | llama:b139949c5bd7:unconstrained | 1 | bbd213a5025c |

## Overall

| count | constrained | unconstrained |
| --- | --- | --- |
| attempts | 14 | 14 |
| model-outcome | 14 | 14 |
| passed | 0 | 0 |
| failed | 9 | 9 |
| humanReview | 5 | 5 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 0 | 0 |

## Dispositions

| disposition | constrained | unconstrained |
| --- | --- | --- |
| MODEL_OUTCOME | 14 | 14 |
| INFRASTRUCTURE_FAILURE | 0 | 0 |
| HARNESS_DEFECT | 0 | 0 |
| UNSUPPORTED_CAPABILITY | 0 | 0 |

## Per task

Cells are `passed / failed / humanReview` over model-outcome attempts, with model-outcome and total attempts in brackets.

| task | constrained | unconstrained |
| --- | --- | --- |
| count-changed-to-four | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| dairy-free-refresh | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| denied-vegetarian-save | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| dinner-plan-no-details | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |
| dinners-for-guests | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |
| dinners-for-the-week | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |
| five-quick-weeknights | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| lost-ack-quick-dinners | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| paella-not-in-catalogue | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |
| quick-vegetarian-week | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| servings-changed-after-save | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| spicy-pair | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |
| sushi-platter-missing | 0 / 0 / 1 (1 of 1) | 0 / 0 / 1 (1 of 1) |
| vegan-family-four | 0 / 1 / 0 (1 of 1) | 0 / 1 / 0 (1 of 1) |

## Medians

| median | constrained | unconstrained |
| --- | --- | --- |
| toolCalls | 1 | 1 |
| repairs | 0 | 0 |
| clarifications | 1 | 1 |
| firstStreamedOutputMillis | not observed | not observed |
| firstActionableToolCallMillis | 622.5 | 312 |
| endToEndMillis | 1297.5 | 615 |
| usage.inputTokens | unavailable | unavailable |
| usage.outputTokens | unavailable | unavailable |
| sampledRunnerHeapMaxBytes | 60476804 | 57454720 |

## Held-out tasks

No held-out tasks in these run sets.

one repeat; counts and spread only, no statistical claims
