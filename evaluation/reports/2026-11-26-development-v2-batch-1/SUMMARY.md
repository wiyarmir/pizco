# Campaign summary

- evaluation version: dev-batch-1
- corpus: development-v2 (`8a52174863bbd77b4b484053d124a099aecae0043458b77444f4e40a8f6a84d4`)
- frozen commit: none (development benchmark)
- head commit: fdaa1ffbc6347cd5d8858cfb9d0c495449d0bf07
- candidate: Qwen3-1.7B (`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`)
- reference: Qwen_Qwen3.8 27B (`e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`)
- engine build: b10978
- budgets: maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000, maxRepairs 1, maxOutputTokens uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)
- repeats: 3, seed base: 1
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained
- instructions: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- contract A0: search_recipes v1 description `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6`, input schema `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f`, output `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`
- contract A: search_recipes v1 description `c5b85b63b5e7a4a249d94dfbf2092ee9654d85ce372bf5784bca87fd65393a3c`, input schema `790c91d13e7c14740994c1cadcb8f441293cdced723fa94c9409947d79c100ac`, output `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`
- contract B: search_recipes v2 description `3b2c85561e68f27a404fe88aab3de7d25d49dc3f554038cac701afd772e7a574`, input schema `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f`, output `418e6aaf76bd58abea74e60eefa0f38edd4f9aaedb0aa0a9598a2e30ee6fdb64`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`
- contract C: search_recipes v2 description `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6`, input schema `b483119245ee623ae65d383b7df8cfa773d6a41d2f7aac7c6dcfd0047cc42087`, output `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`

## Completion state

completion state: complete: all 1344 plan entries have a final record, finished at 2026-11-26T23:43:14.571Z
complete: yes

## Contract A0

### Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.295 | 99 | 235 | 2 | 336/336 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.170, 0.405], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.464 | 78 | 90 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.393, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.125 | 21 | 145 | 2 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.006, 0.268], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.450 | 54 | 66 | 0 | 120/120 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.350, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 72 | 0 | 72/72 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.167 | 8 | 40 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.333], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.500 | 24 | 24 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.042 | 1 | 21 | 2 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.500 | 12 | 12 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.643 | 27 | 14 | 1 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.857], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.619 | 26 | 16 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.833], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.524 | 22 | 19 | 1 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.262, 0.786], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.571 | 24 | 18 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |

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
| reference | constrained | state_dependent − all | 42 | 0 | -0.119 | 95% family bootstrap [-0.333, 0.048], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 42 | 0 | -0.048 | 95% family bootstrap [-0.214, 0.071], 14 families, 14 tasks, 0 undefined draws |

### Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 42 | 0 | +0.024 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 42 | 0 | -0.048 | 95% family bootstrap [-0.214, 0.071], 14 families, 14 tasks, 0 undefined draws |

### Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 42 | 0 | -0.643 | 95% family bootstrap [-0.857, -0.357], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 42 | 0 | -0.619 | 95% family bootstrap [-0.857, -0.357], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 42 | 0 | -0.524 | 95% family bootstrap [-0.786, -0.262], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 42 | 0 | -0.571 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |

### Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 42 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 42 | 0 | 0.524 | 0.643 | 0.571 | 0.619 | -0.071 | 95% family bootstrap [-0.286, 0.071], 14 families, 14 tasks, 0 undefined draws |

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
| candidate | all | constrained | 1364.9 / 1264 / 1456 / 3132 (42) | 2309.7 / 2263 / 2418 / 2418 (3) | 618.5 / 614 / 650 / 734 (42) |
| candidate | all | unconstrained | 677.0 / 619 / 681 / 1581 (42) | 1294.7 / 1260 / 1372 / 1372 (3) | 316.2 / 317 / 326 / 344 (39) |
| candidate | state_dependent | constrained | 1211.5 / 1176 / 1317 / 2853 (42) | 2242.0 / 2242 / 2242 / 2242 (1) | 598.9 / 594 / 631 / 715 (42) |
| candidate | state_dependent | unconstrained | 576.7 / 573 / 635 / 684 (42) | no executed value | 298.4 / 298 / 309 / 314 (38) |
| reference | all | constrained | 18113.6 / 15359 / 33504 / 62639 (42) | 14607.1 / 13013 / 17620 / 60825 (31) | 3602.8 / 3254 / 3725 / 6189 (33) |
| reference | all | unconstrained | 13306.3 / 12313 / 28284 / 29250 (42) | 11819.4 / 11700 / 15847 / 15924 (29) | 3245.0 / 2951 / 3303 / 5624 (33) |
| reference | state_dependent | constrained | 15903.7 / 13788 / 33244 / 48583 (42) | 14355.0 / 12701 / 15285 / 44185 (26) | 3290.8 / 2950 / 3433 / 5576 (30) |
| reference | state_dependent | unconstrained | 11909.7 / 11789 / 28004 / 28938 (42) | 10861.0 / 11015 / 13750 / 13763 (27) | 2946.1 / 2650 / 3017 / 5041 (30) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

### Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 83722 | 2876 | 3100130856 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 83979 | 2916 | 3099934248 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 69265 | 2626 | 3098328616 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 67133 | 2609 | 3095543336 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 193603 | 5554 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 156090 | 5293 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 163653 | 5114 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 137966 | 4823 | 3101326888 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

### Interrupted executions

interrupted executions: 0


### Retries

retries: 0


## Contract A

### Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.307 | 103 | 232 | 1 | 336/336 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.185, 0.420], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.464 | 78 | 90 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.393, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.149 | 25 | 142 | 1 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.018, 0.310], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.450 | 54 | 66 | 0 | 120/120 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.350, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 72 | 0 | 72/72 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.208 | 10 | 38 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.417], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.500 | 24 | 24 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.125 | 3 | 20 | 1 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.500 | 12 | 12 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.714 | 30 | 12 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.429, 0.929], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.643 | 27 | 15 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.857], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.548 | 23 | 18 | 1 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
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
| reference | constrained | state_dependent − all | 42 | 0 | -0.167 | 95% family bootstrap [-0.381, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 42 | 0 | -0.095 | 95% family bootstrap [-0.262, 0.000], 14 families, 14 tasks, 0 undefined draws |

### Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 42 | 0 | +0.071 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |

### Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 42 | 0 | -0.714 | 95% family bootstrap [-0.929, -0.429], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 42 | 0 | -0.643 | 95% family bootstrap [-0.857, -0.357], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |

### Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 42 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 42 | 0 | 0.548 | 0.714 | 0.548 | 0.643 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

### Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 42 | 3 | 3 | invalid_arguments=3 | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 42 | 3 | 3 | invalid_arguments=3 | 0 | 0 | 0 | 0 |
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
| candidate | all | constrained | 1430.7 / 1316 / 1573 / 3092 (42) | 2406.7 / 2364 / 2493 / 2493 (3) | 640.7 / 640 / 681 / 730 (39) |
| candidate | all | unconstrained | 732.3 / 673 / 754 / 1525 (42) | 1353.3 / 1355 / 1359 / 1359 (3) | 345.1 / 343 / 360 / 450 (39) |
| candidate | state_dependent | constrained | 1353.9 / 1232 / 1521 / 3049 (42) | 2367.7 / 2334 / 2443 / 2443 (3) | 621.0 / 614 / 652 / 726 (42) |
| candidate | state_dependent | unconstrained | 687.9 / 621 / 653 / 1976 (42) | 1443.7 / 1328 / 1676 / 1676 (3) | 322.6 / 319 / 335 / 394 (39) |
| reference | all | constrained | 19141.2 / 16346 / 36276 / 53072 (42) | 17095.3 / 14133 / 19135 / 48581 (33) | 4081.8 / 3697 / 4295 / 7025 (33) |
| reference | all | unconstrained | 14340.6 / 13510 / 30301 / 31804 (42) | 12834.2 / 12570 / 14756 / 17356 (30) | 3713.2 / 3388 / 3768 / 6473 (33) |
| reference | state_dependent | constrained | 17642.0 / 14943 / 35943 / 58330 (42) | 15076.0 / 13540 / 17471 / 54475 (27) | 3738.1 / 3317 / 3899 / 6990 (31) |
| reference | state_dependent | unconstrained | 13120.1 / 12784 / 29908 / 31567 (42) | 12194.0 / 12195 / 15740 / 15789 (26) | 3368.1 / 3015 / 3389 / 6233 (31) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

### Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 96709 | 2861 | 3100147240 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 96739 | 2856 | 3099541032 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 87099 | 2835 | 3096182288 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 87228 | 2843 | 3095576104 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 208346 | 5592 | 3101359656 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 173474 | 5193 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 192518 | 5192 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 157600 | 4908 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

### Interrupted executions

interrupted executions: 0


### Retries

retries: 0


## Contract B

### Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.289 | 97 | 239 | 0 | 336/336 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.161, 0.402], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.476 | 80 | 88 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.429, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.101 | 17 | 151 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.012, 0.244], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.467 | 56 | 64 | 0 | 120/120 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.400, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 72 | 0 | 72/72 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.042 | 2 | 46 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.083], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.500 | 24 | 24 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.125 | 3 | 21 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.500 | 12 | 12 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 42 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.619 | 26 | 16 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.857], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.595 | 25 | 17 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.333, 0.810], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.548 | 23 | 19 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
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
| reference | state_dependent / constrained | llama_context_overflow | 1 |
| reference | state_dependent / unconstrained | none | 0 |

### Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 42 | 0 | -0.071 | 95% family bootstrap [-0.190, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 42 | 0 | -0.048 | 95% family bootstrap [-0.143, 0.000], 14 families, 14 tasks, 0 undefined draws |

### Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 42 | 0 | +0.024 | 95% family bootstrap [-0.071, 0.143], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 42 | 0 | +0.000 | 95% family bootstrap [-0.071, 0.071], 14 families, 14 tasks, 0 undefined draws |

### Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 42 | 0 | -0.619 | 95% family bootstrap [-0.857, -0.357], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 42 | 0 | -0.595 | 95% family bootstrap [-0.810, -0.333], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |

### Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 42 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 42 | 0 | 0.548 | 0.619 | 0.548 | 0.595 | -0.024 | 95% family bootstrap [-0.071, 0.000], 14 families, 14 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

### Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 42 | 1 | 1 | invalid_arguments=1 | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 42 | 3 | 3 | schema_invalid=3 | 0 | 0 | 0 | 0 |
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
| candidate | all | constrained | 1565.6 / 1312 / 2191 / 3088 (42) | 2354.3 / 2337 / 2421 / 2421 (3) | 623.8 / 621 / 653 / 711 (42) |
| candidate | all | unconstrained | 796.6 / 651 / 1191 / 1507 (42) | 1320.7 / 1314 / 1336 / 1336 (3) | 325.9 / 327 / 336 / 341 (39) |
| candidate | state_dependent | constrained | 1409.5 / 1195 / 2005 / 3118 (42) | 2329.3 / 2306 / 2410 / 2410 (3) | 602.8 / 601 / 635 / 669 (40) |
| candidate | state_dependent | unconstrained | 712.9 / 586 / 1099 / 1546 (42) | 1308.7 / 1282 / 1364 / 1364 (3) | 307.9 / 308 / 316 / 338 (37) |
| reference | all | constrained | 19819.7 / 16168 / 34800 / 77933 (42) | 16735.3 / 13453 / 18226 / 63538 (28) | 3732.3 / 3400 / 3839 / 6478 (33) |
| reference | all | unconstrained | 13868.6 / 12994 / 28878 / 30264 (42) | 12412.4 / 12139 / 16386 / 16392 (27) | 3380.5 / 3093 / 3427 / 5941 (33) |
| reference | state_dependent | constrained | 18846.9 / 15323 / 34354 / 77512 (42) | 15073.4 / 13145 / 15873 / 60029 (25) | 3425.8 / 3101 / 3533 / 5870 (32) |
| reference | state_dependent | unconstrained | 12815.5 / 12398 / 28604 / 29922 (42) | 11798.0 / 11501 / 14321 / 16013 (25) | 3083.7 / 2801 / 3128 / 5337 (32) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

### Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 107222 | 3179 | 3100507688 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 106333 | 3132 | 3099328040 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 93651 | 2947 | 3095543336 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 91010 | 2960 | 3095543336 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 217856 | 5778 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 166104 | 5273 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 207112 | 5493 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 151054 | 5027 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

### Interrupted executions

interrupted executions: 0


### Retries

retries: 0


## Contract C

### Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.360 | 121 | 215 | 0 | 336/336 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.199, 0.518], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.577 | 97 | 71 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.429, 0.750], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.143 | 24 | 144 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.006, 0.321], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.558 | 67 | 53 | 0 | 120/120 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.358, 0.800], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 72 | 0 | 72/72 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.167 | 8 | 40 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.333], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.625 | 30 | 18 | 0 | 48/48 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.750], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.042 | 1 | 23 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.625 | 15 | 9 | 0 | 24/24 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.214 | 9 | 33 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.429], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.071 | 3 | 39 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.167 | 7 | 35 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.381], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.071 | 3 | 39 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.643 | 27 | 15 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.381, 0.857], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.619 | 26 | 16 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.357, 0.833], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.524 | 22 | 20 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.262, 0.786], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.571 | 24 | 18 | 0 | 42/42 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |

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
| candidate | constrained | state_dependent − all | 42 | 0 | -0.048 | 95% family bootstrap [-0.214, 0.071], 14 families, 14 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 42 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 42 | 0 | -0.119 | 95% family bootstrap [-0.286, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 42 | 0 | -0.048 | 95% family bootstrap [-0.214, 0.071], 14 families, 14 tasks, 0 undefined draws |

### Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 42 | 0 | +0.143 | 95% family bootstrap [0.000, 0.357], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 42 | 0 | +0.095 | 95% family bootstrap [0.000, 0.262], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 42 | 0 | +0.024 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 42 | 0 | -0.048 | 95% family bootstrap [-0.143, 0.000], 14 families, 14 tasks, 0 undefined draws |

### Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 42 | 0 | -0.429 | 95% family bootstrap [-0.667, -0.190], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 42 | 0 | -0.548 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 42 | 0 | -0.357 | 95% family bootstrap [-0.595, -0.119], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 42 | 0 | -0.500 | 95% family bootstrap [-0.786, -0.214], 14 families, 14 tasks, 0 undefined draws |

### Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 42 | 0 | 0.167 | 0.214 | 0.071 | 0.071 | -0.048 | 95% family bootstrap [-0.214, 0.071], 14 families, 14 tasks, 0 undefined draws |
| reference | 42 | 0 | 0.524 | 0.643 | 0.571 | 0.619 | -0.071 | 95% family bootstrap [-0.190, 0.000], 14 families, 14 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

### Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 42 | 19 | 19 | schema_invalid=19 | 7 | 7 | 0 | 0 |
| candidate | state_dependent | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | state_dependent | unconstrained | 42 | 18 | 18 | schema_invalid=18 | 10 | 10 | 0 | 0 |
| reference | all | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | all | unconstrained | 42 | 0 | 0 | none | 3 | 3 | 0 | 0 |
| reference | state_dependent | constrained | 42 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | state_dependent | unconstrained | 42 | 0 | 0 | none | 3 | 3 | 0 | 0 |

Duplicate effects (expected zero): none

### Latency

Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank percentiles.

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 2698.2 / 2121 / 4683 / 8134 (42) | 2327.9 / 1971 / 3722 / 3746 (24) | 613.4 / 612 / 646 / 675 (42) |
| candidate | all | unconstrained | 969.9 / 643 / 1897 / 2470 (42) | 1041.6 / 1013 / 1097 / 1097 (8) | 319.4 / 319 / 330 / 341 (23) |
| candidate | state_dependent | constrained | 3233.3 / 2416 / 8098 / 8603 (42) | 2409.2 / 2147 / 3682 / 3720 (15) | 597.9 / 595 / 632 / 750 (42) |
| candidate | state_dependent | unconstrained | 984.9 / 620 / 1897 / 2471 (42) | 1044.6 / 1073 / 1075 / 1075 (5) | 303.7 / 302 / 310 / 321 (24) |
| reference | all | constrained | 18200.5 / 15374 / 33927 / 54143 (42) | 14427.0 / 13084 / 17631 / 50782 (30) | 3641.4 / 3322 / 3723 / 6285 (33) |
| reference | all | unconstrained | 13325.0 / 12457 / 28358 / 29459 (42) | 11742.2 / 11771 / 15863 / 15885 (29) | 3287.4 / 3015 / 3307 / 5731 (33) |
| reference | state_dependent | constrained | 17511.0 / 13879 / 33419 / 76624 (42) | 12562.5 / 12631 / 15509 / 15516 (25) | 3328.9 / 3025 / 3396 / 5717 (31) |
| reference | state_dependent | unconstrained | 12118.4 / 11867 / 28154 / 29173 (42) | 10969.4 / 11142 / 14008 / 14020 (27) | 2987.7 / 2724 / 2984 / 5175 (31) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

### Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 188305 | 5353 | 3100130856 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 109911 | 4505 | 3098263080 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 262682 | 6038 | 3095543336 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 104581 | 4771 | 3095543336 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 191733 | 5639 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 155111 | 5344 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 187536 | 5285 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 140253 | 4878 | 3101310504 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

### Interrupted executions

interrupted executions: 0


### Retries

retries: 0

