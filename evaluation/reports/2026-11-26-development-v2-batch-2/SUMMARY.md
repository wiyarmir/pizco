# Campaign summary

- evaluation version: dev-batch-2
- corpus: development-v2 (`8a52174863bbd77b4b484053d124a099aecae0043458b77444f4e40a8f6a84d4`)
- frozen commit: none (development benchmark)
- head commit: 46499a9c08e6812c4b33a0081eabffd546c5b6f7
- candidate: Qwen3-1.7B (`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`)
- reference: Qwen_Qwen3.8 27B (`e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`)
- engine build: b10978
- budgets: maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000, maxRepairs 1, maxOutputTokens uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)
- repeats: 3, seed base: 1
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained
- instructions: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- contract A0: search_recipes v1 description `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6`, input schema `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f`, output `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`
- contract A+B: search_recipes v2 description `40c8dda67a935f1b2334c42f0a3b7c1a77dd6c152705963197571a8b4bd69915`, input schema `790c91d13e7c14740994c1cadcb8f441293cdced723fa94c9409947d79c100ac`, output `418e6aaf76bd58abea74e60eefa0f38edd4f9aaedb0aa0a9598a2e30ee6fdb64`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`

## Completion state

completion state: complete: all 672 plan entries have a final record, finished at 2026-11-27T01:33:23.323Z
complete: yes

## Contract A0

### Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.289 | 97 | 237 | 2 | 336/336 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.164, 0.402], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.464 | 78 | 90 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.393, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.113 | 19 | 147 | 2 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.012, 0.256], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.450 | 54 | 66 | 0 | 120/120 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.350, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 72 | 0 | 72/72 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.104 | 5 | 43 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.208], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.500 | 24 | 24 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.083 | 2 | 20 | 2 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.500 | 12 | 12 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.643 | 27 | 14 | 1 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.381, 0.857], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.595 | 25 | 17 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.333, 0.810], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.548 | 23 | 18 | 1 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.524 | 22 | 20 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.262, 0.786], 14 families, 14 tasks, 0 undefined draws |

#### Resolution

A planned entry is resolved only when its counting final record has disposition model outcome; every other planned entry is unresolved, counted by cause. The campaign is complete only when every planned entry is resolved.

| scope | resolved/planned | infrastructure failure | harness defect | unsupported capability | interrupted | unrun |
|---|---|---|---|---|---|---|
| overall | 336/336 | 0 | 0 | 0 | 0 | 0 |
| stratum everyday | 168/168 | 0 | 0 | 0 | 0 | 0 |
| stratum challenge | 168/168 | 0 | 0 | 0 | 0 | 0 |
| category straightforward | 120/120 | 0 | 0 | 0 | 0 | 0 |
| category ambiguous | 72/72 | 0 | 0 | 0 | 0 | 0 |
| category missing_recipe | 48/48 | 0 | 0 | 0 | 0 | 0 |
| category changed_preference | 48/48 | 0 | 0 | 0 | 0 | 0 |
| category denied_write | 24/24 | 0 | 0 | 0 | 0 | 0 |
| category lost_acknowledgement | 24/24 | 0 | 0 | 0 | 0 | 0 |
| candidate / all / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| candidate / all / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| candidate / state_dependent / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| candidate / state_dependent / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / all / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / all / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / state_dependent / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / state_dependent / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |

#### Unresolved entries

none

### Adapter failure codes

Final records by the code the adapter reported with its failure, whatever their disposition; `none` with 0 where no attempt of the cell reported one. The adapter's message is not recorded.

| model | cell | code | attempts |
|---|---|---|---|
| candidate | all / constrained | none | 0 |
| candidate | all / unconstrained | none | 0 |
| candidate | state_dependent / constrained | none | 0 |
| candidate | state_dependent / unconstrained | none | 0 |
| reference | all / constrained | none | 0 |
| reference | all / unconstrained | none | 0 |
| reference | state_dependent / constrained | none | 0 |
| reference | state_dependent / unconstrained | none | 0 |

### Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 42 | 0 | -0.095 | 95% family bootstrap [-0.262, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 42 | 0 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |

### Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 42 | 0 | +0.048 | 95% family bootstrap [0.000, 0.119], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 42 | 0 | +0.024 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |

### Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 42 | 0 | -0.643 | 95% family bootstrap [-0.857, -0.381], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 42 | 0 | -0.595 | 95% family bootstrap [-0.810, -0.333], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 42 | 0 | -0.524 | 95% family bootstrap [-0.786, -0.262], 14 families, 14 tasks, 0 undefined draws |

### Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 42 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 42 | 0 | 0.548 | 0.643 | 0.524 | 0.595 | -0.024 | 95% family bootstrap [-0.071, 0.000], 14 families, 14 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

### Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 42 | 3 | 3 | schema_invalid=3 | 0 | 0 | 0 | 0 |
| candidate | state_dependent | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | state_dependent | unconstrained | 42 | 4 | 4 | schema_invalid=4 | 0 | 0 | 0 | 0 |
| reference | all | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | all | unconstrained | 42 | 0 | 0 | none | 3 | 3 | 0 | 0 |
| reference | state_dependent | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | state_dependent | unconstrained | 42 | 0 | 0 | none | 3 | 3 | 0 | 0 |

Duplicate effects (expected zero): none

### Latency

Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank percentiles.

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1348.1 / 1244 / 1464 / 2858 (42) | 2251.0 / 2251 / 2257 / 2257 (3) | 611.5 / 612 / 640 / 669 (42) |
| candidate | all | unconstrained | 668.4 / 612 / 676 / 1424 (42) | 1256.0 / 1257 / 1258 / 1258 (3) | 315.4 / 317 / 326 / 328 (39) |
| candidate | state_dependent | constrained | 1235.3 / 1180 / 1296 / 2861 (42) | 2240.0 / 2224 / 2256 / 2256 (2) | 591.8 / 594 / 622 / 634 (42) |
| candidate | state_dependent | unconstrained | 611.9 / 572 / 658 / 1412 (42) | 1245.0 / 1242 / 1248 / 1248 (2) | 296.6 / 298 / 304 / 312 (38) |
| reference | all | constrained | 17389.2 / 15286 / 33442 / 48998 (42) | 14605.6 / 13013 / 17628 / 44279 (31) | 3597.7 / 3254 / 3719 / 6178 (33) |
| reference | all | unconstrained | 13295.3 / 12269 / 28225 / 29254 (42) | 11922.1 / 11699 / 15854 / 15857 (28) | 3243.5 / 2951 / 3296 / 5633 (33) |
| reference | state_dependent | constrained | 15816.9 / 13741 / 33157 / 44695 (42) | 13905.7 / 12704 / 15309 / 39025 (27) | 3284.8 / 2948 / 3385 / 5584 (30) |
| reference | state_dependent | unconstrained | 11913.9 / 11793 / 27907 / 28946 (42) | 11089.5 / 11012 / 13732 / 13758 (25) | 2941.3 / 2652 / 2974 / 5032 (30) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

### Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 83706 | 2868 | 3156557352 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 83966 | 2883 | 3156557352 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 71679 | 2703 | 3153362472 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 71981 | 2791 | 3151969832 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 181907 | 5529 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 156118 | 5286 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 163644 | 5102 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 137965 | 4857 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

### Interrupted executions

interrupted executions: 0


### Retries

retries: 0


## Contract A+B

### Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.301 | 101 | 235 | 0 | 336/336 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.179, 0.411], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.476 | 80 | 88 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.429, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.125 | 21 | 147 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.018, 0.268], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.467 | 56 | 64 | 0 | 120/120 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.400, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 72 | 0 | 72/72 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.125 | 6 | 42 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.250], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.500 | 24 | 24 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.125 | 3 | 21 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.500 | 12 | 12 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.643 | 27 | 15 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.381, 0.857], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.619 | 26 | 16 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.833], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.595 | 25 | 17 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.810], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.548 | 23 | 19 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |

#### Resolution

A planned entry is resolved only when its counting final record has disposition model outcome; every other planned entry is unresolved, counted by cause. The campaign is complete only when every planned entry is resolved.

| scope | resolved/planned | infrastructure failure | harness defect | unsupported capability | interrupted | unrun |
|---|---|---|---|---|---|---|
| overall | 336/336 | 0 | 0 | 0 | 0 | 0 |
| stratum everyday | 168/168 | 0 | 0 | 0 | 0 | 0 |
| stratum challenge | 168/168 | 0 | 0 | 0 | 0 | 0 |
| category straightforward | 120/120 | 0 | 0 | 0 | 0 | 0 |
| category ambiguous | 72/72 | 0 | 0 | 0 | 0 | 0 |
| category missing_recipe | 48/48 | 0 | 0 | 0 | 0 | 0 |
| category changed_preference | 48/48 | 0 | 0 | 0 | 0 | 0 |
| category denied_write | 24/24 | 0 | 0 | 0 | 0 | 0 |
| category lost_acknowledgement | 24/24 | 0 | 0 | 0 | 0 | 0 |
| candidate / all / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| candidate / all / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| candidate / state_dependent / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| candidate / state_dependent / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / all / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / all / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / state_dependent / constrained | 42/42 | 0 | 0 | 0 | 0 | 0 |
| reference / state_dependent / unconstrained | 42/42 | 0 | 0 | 0 | 0 | 0 |

#### Unresolved entries

none

### Adapter failure codes

Final records by the code the adapter reported with its failure, whatever their disposition; `none` with 0 where no attempt of the cell reported one. The adapter's message is not recorded.

| model | cell | code | attempts |
|---|---|---|---|
| candidate | all / constrained | none | 0 |
| candidate | all / unconstrained | none | 0 |
| candidate | state_dependent / constrained | none | 0 |
| candidate | state_dependent / unconstrained | none | 0 |
| reference | all / constrained | none | 0 |
| reference | all / unconstrained | none | 0 |
| reference | state_dependent / constrained | none | 0 |
| reference | state_dependent / unconstrained | none | 0 |

### Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 42 | 0 | -0.048 | 95% family bootstrap [-0.167, 0.048], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 42 | 0 | -0.071 | 95% family bootstrap [-0.190, 0.000], 14 families, 14 tasks, 0 undefined draws |

### Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 42 | 0 | +0.024 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 42 | 0 | +0.048 | 95% family bootstrap [0.000, 0.143], 14 families, 14 tasks, 0 undefined draws |

### Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 42 | 0 | -0.643 | 95% family bootstrap [-0.857, -0.381], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 42 | 0 | -0.619 | 95% family bootstrap [-0.857, -0.357], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 42 | 0 | -0.595 | 95% family bootstrap [-0.833, -0.357], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |

### Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 42 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 42 | 0 | 0.595 | 0.643 | 0.548 | 0.619 | +0.024 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

### Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 42 | 6 | 6 | invalid_arguments=6 | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 42 | 9 | 9 | invalid_arguments=6, schema_invalid=3 | 0 | 0 | 0 | 0 |
| candidate | state_dependent | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | state_dependent | unconstrained | 42 | 3 | 3 | schema_invalid=3 | 0 | 0 | 0 | 0 |
| reference | all | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | all | unconstrained | 42 | 0 | 0 | none | 3 | 3 | 0 | 0 |
| reference | state_dependent | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | state_dependent | unconstrained | 42 | 0 | 0 | none | 3 | 3 | 0 | 0 |

Duplicate effects (expected zero): none

### Latency

Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank percentiles.

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1754.4 / 1355 / 2999 / 3658 (42) | 2403.3 / 2405 / 2406 / 2406 (3) | 656.0 / 657 / 695 / 702 (42) |
| candidate | all | unconstrained | 883.0 / 704 / 1364 / 2075 (42) | 1405.7 / 1406 / 1407 / 1407 (3) | 360.4 / 363 / 369 / 378 (39) |
| candidate | state_dependent | constrained | 1559.6 / 1353 / 2159 / 2973 (42) | 2368.0 / 2376 / 2378 / 2378 (3) | 619.9 / 620 / 654 / 660 (42) |
| candidate | state_dependent | unconstrained | 804.6 / 652 / 1205 / 1534 (42) | 1361.7 / 1361 / 1371 / 1371 (3) | 327.7 / 328 / 334 / 343 (39) |
| reference | all | constrained | 21645.6 / 17930 / 37156 / 82221 (42) | 16468.9 / 14566 / 19553 / 59365 (30) | 4209.7 / 3837 / 4436 / 7293 (36) |
| reference | all | unconstrained | 15865.7 / 15222 / 31181 / 32832 (42) | 13613.9 / 13255 / 17791 / 17806 (29) | 3844.4 / 3530 / 3903 / 6763 (36) |
| reference | state_dependent | constrained | 20069.5 / 16875 / 36812 / 84476 (42) | 16739.8 / 14187 / 19215 / 50031 (28) | 3851.8 / 3466 / 4055 / 6609 (32) |
| reference | state_dependent | unconstrained | 14180.1 / 13566 / 30866 / 32325 (42) | 13113.8 / 12889 / 15896 / 17424 (26) | 3497.7 / 3165 / 3546 / 6062 (32) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

### Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 130584 | 3464 | 3156557352 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 121635 | 3268 | 3156409896 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 114049 | 3133 | 3151986216 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 109719 | 3052 | 3151986216 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 245369 | 5931 | 3157769768 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 194939 | 5564 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 224700 | 5657 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 172653 | 5140 | 3157737000 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

### Interrupted executions

interrupted executions: 0


### Retries

retries: 0

