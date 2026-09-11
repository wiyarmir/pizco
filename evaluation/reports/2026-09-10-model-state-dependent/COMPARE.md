# Comparison by model

| set | model | variant | adapter identity | repeats | task set hash |
| --- | --- | --- | --- | --- | --- |
| qwen3.8:27b-mlx | qwen3.8:27b-mlx | STATE_DEPENDENT_TOOLS | openai-chat:qwen3.8:27b-mlx@http://127.0.0.1:11434/v1 | 3 | f985363fd0a6 |
| qwen3.5:9b-mlx | qwen3.5:9b-mlx | STATE_DEPENDENT_TOOLS | openai-chat:qwen3.5:9b-mlx@http://127.0.0.1:11434/v1 | 3 | f985363fd0a6 |

## Overall

| count | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| attempts | 42 | 42 |
| model-outcome | 42 | 42 |
| passed | 33 | 28 |
| failed | 2 | 9 |
| humanReview | 7 | 5 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 0 | 0 |

## Dispositions

| disposition | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| MODEL_OUTCOME | 42 | 42 |
| INFRASTRUCTURE_FAILURE | 0 | 0 |
| HARNESS_DEFECT | 0 | 0 |
| UNSUPPORTED_CAPABILITY | 0 | 0 |

## Per task

Cells are `passed / failed / humanReview` over model-outcome attempts, with model-outcome and total attempts in brackets.

| task | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| count-changed-to-four | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| dairy-free-refresh | 1 / 2 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| denied-vegetarian-save | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| dinner-plan-no-details | 0 / 0 / 3 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| dinners-for-guests | 0 / 0 / 3 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| dinners-for-the-week | 2 / 0 / 1 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| five-quick-weeknights | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| lost-ack-quick-dinners | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| paella-not-in-catalogue | 3 / 0 / 0 (3 of 3) | 0 / 0 / 3 (3 of 3) |
| quick-vegetarian-week | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| servings-changed-after-save | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| spicy-pair | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| sushi-platter-missing | 3 / 0 / 0 (3 of 3) | 1 / 0 / 2 (3 of 3) |
| vegan-family-four | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |

## Medians

| median | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| toolCalls | 2 | 2 |
| repairs | 0 | 0 |
| clarifications | 0 | 0 |
| firstStreamedOutputMillis | 2430.5 | 9003 |
| firstActionableToolCallMillis | 3162 | 3035.5 |
| endToEndMillis | 10828.5 | 11180 |
| usage.inputTokens | 3325.5 | 3162 |
| usage.outputTokens | 501 | 673 |
| sampledRunnerHeapMaxBytes | 74936112 | 78975860 |

## Held-out tasks

### Held-out overall

| count | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| attempts | 18 | 18 |
| model-outcome | 18 | 18 |
| passed | 12 | 12 |
| failed | 6 | 6 |
| humanReview | 0 | 0 |
| infrastructure failures | 0 | 0 |
| harness defects | 0 | 0 |
| unsupported | 0 | 0 |
| exhausted | 3 | 3 |

### Held-out per task

| task | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| beef-wellington-and-duck | 0 / 3 / 0 (3 of 3) | 0 / 3 / 0 (3 of 3) |
| denied-party-week | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| diet-changed-to-vegan | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| gluten-free-three-nights | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| lost-ack-vegetarian | 3 / 0 / 0 (3 of 3) | 3 / 0 / 0 (3 of 3) |
| two-dinners-unspecified | 0 / 3 / 0 (3 of 3) | 0 / 3 / 0 (3 of 3) |

### Held-out medians

| median | qwen3.8:27b-mlx | qwen3.5:9b-mlx |
| --- | --- | --- |
| toolCalls | 1.5 | 2 |
| repairs | 0 | 0 |
| clarifications | 0 | 0 |
| firstStreamedOutputMillis | 1966.5 | 8480 |
| firstActionableToolCallMillis | 3273 | 2910.5 |
| endToEndMillis | 10816.5 | 11701.5 |
| usage.inputTokens | 3111 | 3225 |
| usage.outputTokens | 513 | 676 |
| sampledRunnerHeapMaxBytes | 67464204 | 92042620 |

three repeats; counts and spread only, no statistical claims
