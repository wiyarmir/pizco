# Run set summary

- Model: Qwen3-1.7B-Q4_K_M.gguf
- Digest: b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897
- Quantisation: unavailable
- Parameter size: unavailable
- Serving config: {"backend":"metal","engine":"llama.cpp","engineBuild":"b10978","mode":"constrained","modelSha256":"b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897","nBatch":512,"nCtx":4096,"seedBase":1,"temperature":0.2,"templateFamily":"chatml","templateSha256":"8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab","topP":0.95}
- Inference mode: desktop-llama
- Variant: ALL_TOOLS
- Repeats: 1
- Pizco commit: 71c2f69767646551a7c28f4bc3e4e94d421da512
- Date: 2026-09-30
- Hardware: aarch64, Apple M3 Ultra, 32 cores, 274877906944 bytes, Mac OS X 27.0
- Load-condition policy: cold: the first attempt of a run set made without a warm-up call; warm: every attempt after it
- Warm-up: none
- Adapter identity: llama:b139949c5bd7:constrained
- Task set hash: 22130c595e47424dd785119b9779bb290eaa0ed9d106137d7991a964ddb92ec7
- Instructions hash: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- Constrained generation: constrained

## Overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 | 0 |

## Per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| — | — | — | — | — | — | — | — | — | — | — |

## Per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| — | — | — | — | — | — | — | — | — | — | — | — |

## Measure spread

`min / median / max` over model-outcome attempts. No confidence intervals.

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | not observed | 0 |
| repairs | not observed | 0 |
| clarifications | not observed | 0 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | not observed | 0 |
| endToEndMillis | not observed | 0 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | not observed | 0 |

## Held-out tasks

Frozen before any prompt or instruction tuning and reported apart from the tables above.

### Held-out overall

| attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 6 | 6 | 0 | 4 | 2 | 0 | 0 | 0 | 0 |

### Held-out per category

| category | tasks | attempts | model-outcome | passed | failed | humanReview | infrastructure failures | harness defects | unsupported | exhausted |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| ambiguous | 1 | 1 | 1 | 0 | 0 | 1 | 0 | 0 | 0 | 0 |
| changed_preference | 1 | 1 | 1 | 0 | 1 | 0 | 0 | 0 | 0 | 0 |
| denied_write | 1 | 1 | 1 | 0 | 1 | 0 | 0 | 0 | 0 | 0 |
| lost_acknowledgement | 1 | 1 | 1 | 0 | 1 | 0 | 0 | 0 | 0 | 0 |
| missing_recipe | 1 | 1 | 1 | 0 | 0 | 1 | 0 | 0 | 0 | 0 |
| straightforward | 1 | 1 | 1 | 0 | 1 | 0 | 0 | 0 | 0 | 0 |

### Held-out per task

| task | category | attempts | model-outcome | outcomes | passed | failed | humanReview | firstStreamedOutputMillis | firstActionableToolCallMillis | endToEndMillis | load condition |
| --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- | --- |
| beef-wellington-and-duck | missing_recipe | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 693 / 693 / 693 | 1379 / 1379 / 1379 | warm |
| denied-party-week | denied_write | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 582 / 582 / 582 | 1045 / 1045 / 1045 | warm |
| diet-changed-to-vegan | changed_preference | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 612 / 612 / 612 | 1262 / 1262 / 1262 | warm |
| gluten-free-three-nights | straightforward | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 1166 / 1166 / 1166 | 1673 / 1673 / 1673 | cold |
| lost-ack-vegetarian | lost_acknowledgement | 1 | 1 | FAILED | 0 | 1 | 0 | not observed | 615 / 615 / 615 | 1279 / 1279 / 1279 | warm |
| two-dinners-unspecified | ambiguous | 1 | 1 | HUMAN_REVIEW | 0 | 0 | 1 | not observed | 581 / 581 / 581 | 1086 / 1086 / 1086 | warm |

### Held-out measure spread

| measure | min / median / max | attempts measured |
| --- | --- | --- |
| toolCalls | 1 / 1 / 1 | 6 |
| repairs | 0 / 0 / 0 | 6 |
| clarifications | 1 / 1 / 1 | 6 |
| firstStreamedOutputMillis | not observed | 0 |
| firstActionableToolCallMillis | 581 / 613.5 / 1166 | 6 |
| endToEndMillis | 1045 / 1270.5 / 1673 | 6 |
| usage.inputTokens | unavailable | 0 |
| usage.outputTokens | unavailable | 0 |
| sampledRunnerHeapMaxBytes | 53426856 / 56447668 / 61481616 | 6 |

## Measurement labels

`unavailable`: the server or host did not tell us. `not observed`: the harness measures this mark, but the attempt produced no event for it. `not measured`: this harness does not measure it at all.

- constrainedGeneration: constrained
- evidence: desktop llama.cpp on macOS, model-quality evidence, not embedded
- model.parameterSize: unavailable
- model.quantization: unavailable
- modelPeakMemory: not measured
- sampledRunnerHeapMaxBytes: sampled runner heap, not model
- sampling.confirmed: unavailable
- usage: unavailable

one repeat; counts and spread only, no statistical claims
