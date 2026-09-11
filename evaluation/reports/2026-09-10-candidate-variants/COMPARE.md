# INCOMPATIBLE COMPARISON

These run sets differ outside the selected dimension (variant). The figures below are not a controlled comparison.

Differing manifest fields:

- model

| set | model | variant | adapter identity | repeats | task set hash |
| --- | --- | --- | --- | --- | --- |
| ALL_TOOLS | qwen3.5:9b-mlx | ALL_TOOLS | openai-chat:qwen3.5:9b-mlx@http://127.0.0.1:11434/v1 | 3 | f985363fd0a6 |
| STATE_DEPENDENT_TOOLS | qwen3.5:9b-mlx | STATE_DEPENDENT_TOOLS | openai-chat:qwen3.5:9b-mlx@http://127.0.0.1:11434/v1 | 3 | f985363fd0a6 |

## Overall

| count | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| attempts | 42 | 42 |
| model-outcome | 42 | 42 |
| passed | 24 | 28 |
| failed | 13 | 9 |
| humanReview | 5 | 5 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 3 | 0 |

## Dispositions

| disposition | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| MODEL_OUTCOME | 42 | 42 |
| INFRASTRUCTURE_FAILURE | 0 | 0 |
| HARNESS_DEFECT | 0 | 0 |
| UNSUPPORTED_CAPABILITY | 0 | 0 |

## Per task

Cells are `passed / failed / humanReview` over model-outcome attempts, with model-outcome and total attempts in brackets.

| task | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| count-changed-to-four | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| dairy-free-refresh | 0 / 3 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| denied-vegetarian-save | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| dinner-plan-no-details | 0 / 3 / 0 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| dinners-for-guests | 0 / 3 / 0 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| dinners-for-the-week | 0 / 1 / 2 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| five-quick-weeknights | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| lost-ack-quick-dinners | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| paella-not-in-catalogue | 0 / 0 / 3 (3 of 3) | 0 / 0 / 3 (3 of 3) |
| quick-vegetarian-week | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| servings-changed-after-save | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| spicy-pair | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| sushi-platter-missing | 0 / 3 / 0 (3 of 3) | 1 / 0 / 2 (3 of 3) |
| vegan-family-four | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |

## Medians

| median | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| toolCalls | 2 | 2 |
| repairs | 0 | 0 |
| clarifications | 0 | 0 |
| firstStreamedOutputMillis | 8763.5 | 9003 |
| firstActionableToolCallMillis | 3609 | 3035.5 |
| endToEndMillis | 10425.5 | 11180 |
| usage.inputTokens | 3166.5 | 3162 |
| usage.outputTokens | 639 | 673 |
| sampledRunnerHeapMaxBytes | 76414060 | 78975860 |

## Held-out tasks

### Held-out overall

| count | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| attempts | 18 | 18 |
| model-outcome | 18 | 18 |
| passed | 13 | 12 |
| failed | 4 | 6 |
| humanReview | 1 | 0 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 3 | 3 |

### Held-out per task

| task | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| beef-wellington-and-duck | 0 / 3 / 0 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| denied-party-week | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| diet-changed-to-vegan | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| gluten-free-three-nights | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| lost-ack-vegetarian | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| two-dinners-unspecified | 1 / 1 / 1 (3 of 3) | 0 / 3 / 0 (3 of 3) |

### Held-out medians

| median | ALL_TOOLS | STATE_DEPENDENT_TOOLS |
| --- | --- | --- |
| toolCalls | 2 | 2 |
| repairs | 0 | 0 |
| clarifications | 0 | 0 |
| firstStreamedOutputMillis | 8961.5 | 8480 |
| firstActionableToolCallMillis | 2824.5 | 2910.5 |
| endToEndMillis | 12055.5 | 11701.5 |
| usage.inputTokens | 3186 | 3225 |
| usage.outputTokens | 719.5 | 676 |
| sampledRunnerHeapMaxBytes | 99186592 | 92042620 |

three repeats; counts and spread only, no statistical claims
