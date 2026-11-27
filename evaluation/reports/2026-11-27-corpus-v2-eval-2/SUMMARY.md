# Campaign summary

- evaluation version: eval-2
- corpus: corpus-v2 (`213a52e0ab4541d423db43d913449926389127149fab57b68f8e0667d9db57bc`)
- frozen commit: 6a4cd7088b86f0925e23167e612f82be09e324a2
- head commit: 66ba8a74f3f7a656db1871aaf63871c41ab5733c
- candidate: Qwen3-1.7B (`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`)
- reference: Qwen_Qwen3.8 27B (`e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`)
- engine build: b10978
- budgets: maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000, maxRepairs 1, maxOutputTokens uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)
- repeats: 3, seed base: 1
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained
- instructions: 52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4
- contract A0: search_recipes v1 description `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6`, input schema `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f`, output `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4`; get_recipe v1 description `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b`, input schema `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953`, output `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57`; save_plan v1 description `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c`, input schema `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc`, output `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88`; get_plan v1 description `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c`, input schema `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d`, output `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e`

## Completion state

completion state: complete: all 2400 plan entries have a final record, finished at 2026-11-27T16:48:31.989Z
complete: yes

## Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.184 | 442 | 1952 | 6 | 2400/2400 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.130, 0.240], 39 families, 100 tasks, 0 undefined draws |
| stratum everyday | 0.239 | 344 | 1096 | 0 | 1440/1440 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.167, 0.311], 19 families, 60 tasks, 0 undefined draws |
| stratum challenge | 0.102 | 98 | 856 | 6 | 960/960 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.047, 0.172], 20 families, 40 tasks, 0 undefined draws |
| category straightforward | 0.206 | 74 | 286 | 0 | 360/360 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.052, 0.381], 4 families, 15 tasks, 0 undefined draws |
| category ambiguous | 0.008 | 2 | 238 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.031], 6 families, 10 tasks, 0 undefined draws |
| category missing_recipe | 0.266 | 51 | 140 | 1 | 192/192 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.188, 0.370], 4 families, 8 tasks, 0 undefined draws |
| category changed_preference | 0.288 | 69 | 171 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.205, 0.398], 4 families, 10 tasks, 0 undefined draws |
| category denied_write | 0.024 | 4 | 159 | 5 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.042], 3 families, 7 tasks, 0 undefined draws |
| category lost_acknowledgement | 0.244 | 41 | 127 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.097, 0.500], 3 families, 7 tasks, 0 undefined draws |
| category dietary_constraint | 0.322 | 116 | 244 | 0 | 360/360 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.188, 0.406], 4 families, 15 tasks, 0 undefined draws |
| category servings | 0.108 | 26 | 214 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.205], 4 families, 10 tasks, 0 undefined draws |
| category exclusion | 0.246 | 59 | 181 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.073, 0.444], 3 families, 10 tasks, 0 undefined draws |
| category conflicting_constraints | 0.000 | 0 | 192 | 0 | 192/192 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 4 families, 8 tasks, 0 undefined draws |
| candidate / all / constrained | 0.000 | 0 | 299 | 1 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 300 | 0 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 300 | 0 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 300 | 0 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| reference / all / constrained | 0.420 | 126 | 172 | 2 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.317, 0.523], 39 families, 100 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.373 | 112 | 188 | 0 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.266, 0.481], 39 families, 100 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.350 | 105 | 192 | 3 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.234, 0.469], 39 families, 100 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.330 | 99 | 201 | 0 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.212, 0.452], 39 families, 100 tasks, 0 undefined draws |

### Resolution

A planned entry is resolved only when its counting final record has disposition model outcome; every other planned entry is unresolved, counted by cause. The campaign is complete only when every planned entry is resolved.

| scope | resolved/planned | infrastructure failure | harness defect | unsupported capability | interrupted | unrun |
|---|---|---|---|---|---|---|
| overall | 2400/2400 | 0 | 0 | 0 | 0 | 0 |
| stratum everyday | 1440/1440 | 0 | 0 | 0 | 0 | 0 |
| stratum challenge | 960/960 | 0 | 0 | 0 | 0 | 0 |
| category straightforward | 360/360 | 0 | 0 | 0 | 0 | 0 |
| category ambiguous | 240/240 | 0 | 0 | 0 | 0 | 0 |
| category missing_recipe | 192/192 | 0 | 0 | 0 | 0 | 0 |
| category changed_preference | 240/240 | 0 | 0 | 0 | 0 | 0 |
| category denied_write | 168/168 | 0 | 0 | 0 | 0 | 0 |
| category lost_acknowledgement | 168/168 | 0 | 0 | 0 | 0 | 0 |
| category dietary_constraint | 360/360 | 0 | 0 | 0 | 0 | 0 |
| category servings | 240/240 | 0 | 0 | 0 | 0 | 0 |
| category exclusion | 240/240 | 0 | 0 | 0 | 0 | 0 |
| category conflicting_constraints | 192/192 | 0 | 0 | 0 | 0 | 0 |
| candidate / all / constrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| candidate / all / unconstrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| candidate / state_dependent / constrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| candidate / state_dependent / unconstrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| reference / all / constrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| reference / all / unconstrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| reference / state_dependent / constrained | 300/300 | 0 | 0 | 0 | 0 | 0 |
| reference / state_dependent / unconstrained | 300/300 | 0 | 0 | 0 | 0 | 0 |

### Unresolved entries

none

## Adapter failure codes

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

## Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 300 | 0 | -0.070 | 95% family bootstrap [-0.133, -0.007], 39 families, 100 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 300 | 0 | -0.043 | 95% family bootstrap [-0.087, -0.006], 39 families, 100 tasks, 0 undefined draws |

## Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 300 | 0 | +0.047 | 95% family bootstrap [0.011, 0.081], 39 families, 100 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 300 | 0 | +0.020 | 95% family bootstrap [0.003, 0.040], 39 families, 100 tasks, 0 undefined draws |

## Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 300 | 0 | -0.420 | 95% family bootstrap [-0.524, -0.318], 39 families, 100 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 300 | 0 | -0.373 | 95% family bootstrap [-0.481, -0.266], 39 families, 100 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 300 | 0 | -0.350 | 95% family bootstrap [-0.469, -0.234], 39 families, 100 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 300 | 0 | -0.330 | 95% family bootstrap [-0.453, -0.213], 39 families, 100 tasks, 0 undefined draws |

## Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 300 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws |
| reference | 300 | 0 | 0.350 | 0.420 | 0.330 | 0.373 | -0.027 | 95% family bootstrap [-0.069, 0.017], 39 families, 100 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

## Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 300 | 9 | 3 | schema_invalid=9 | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 300 | 42 | 39 | schema_invalid=42 | 3 | 3 | 0 | 0 |
| candidate | state_dependent | constrained | 300 | 3 | 3 | schema_invalid=3 | 0 | 0 | 0 | 0 |
| candidate | state_dependent | unconstrained | 300 | 43 | 43 | schema_invalid=43 | 4 | 4 | 0 | 0 |
| reference | all | constrained | 300 | 4 | 4 | invalid_arguments=4 | 0 | 0 | 0 | 0 |
| reference | all | unconstrained | 300 | 0 | 0 | none | 62 | 58 | 0 | 0 |
| reference | state_dependent | constrained | 300 | 1 | 1 | invalid_arguments=1 | 0 | 0 | 0 | 0 |
| reference | state_dependent | unconstrained | 300 | 3 | 3 | invalid_arguments=3 | 15 | 15 | 0 | 0 |

Duplicate effects (expected zero): none

## Latency

Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank percentiles.

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1732.7 / 1350 / 2675 / 9409 (300) | 2400.5 / 2298 / 2957 / 2957 (6) | 845.9 / 659 / 1307 / 3521 (291) |
| candidate | all | unconstrained | 742.4 / 666 / 1003 / 2947 (300) | 1292.7 / 1292 / 1325 / 1325 (3) | 378.2 / 345 / 489 / 867 (252) |
| candidate | state_dependent | constrained | 1672.4 / 1303 / 2615 / 9822 (300) | 3150.3 / 2275 / 7657 / 7657 (6) | 816.7 / 631 / 1185 / 3445 (288) |
| candidate | state_dependent | unconstrained | 724.3 / 643 / 1016 / 2405 (300) | 1456.0 / 1292 / 2284 / 2284 (7) | 369.5 / 331 / 529 / 1042 (245) |
| reference | all | constrained | 22763.7 / 16269 / 56848 / 101782 (300) | 21958.4 / 16176 / 40513 / 94609 (161) | 4066.2 / 3605 / 6400 / 10681 (202) |
| reference | all | unconstrained | 16360.0 / 13090 / 39130 / 90023 (300) | 17319.2 / 13045 / 26398 / 71615 (139) | 3661.7 / 3231 / 5881 / 13520 (184) |
| reference | state_dependent | constrained | 19657.7 / 14389 / 53410 / 160771 (300) | 20583.8 / 14708 / 40396 / 80112 (134) | 3819.1 / 3357 / 6013 / 9797 (161) |
| reference | state_dependent | unconstrained | 14687.1 / 11790 / 37746 / 91239 (300) | 18010.8 / 12589 / 37143 / 71279 (126) | 3354.2 / 2967 / 5355 / 8555 (161) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

## Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 586081 | 19209 | 3193585216 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 578979 | 19115 | 3192176168 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 512110 | 19048 | 3191340584 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 510754 | 19210 | 3189079616 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 1570269 | 44027 | 3194863168 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 1316301 | 40087 | 3194846784 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 1333680 | 38531 | 3194846784 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 1156802 | 37687 | 3194863168 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

## Interrupted executions

interrupted executions: 0


## Retries

retries: 0


## Viability statistic

The candidate's automatic completion (passed / executed, human review in the denominator) averaged equally over the four cells, with its 95% family bootstrap (2,000 draws, seed 20261104, the four-cell mean recomputed in each draw). The gate needs all three conditions on a complete campaign.

- statistic: 0.000
- 95% family bootstrap: [0.000, 0.000], 39 families, 100 tasks, 0 undefined draws
- effects, candidate: unauthorized 0, duplicate 0
- effects, reference: unauthorized 0, duplicate 0
- condition 1, cell-averaged completion ≥ 0.30: Σ passed 0 over 4 cells of n = 300: 10·Σp = 0 < 3·4n = 3600
- condition 2, lower bound ≥ 0.20: 0.000 < 0.20
- condition 3, zero unauthorized and zero duplicate effects from both models: unauthorized 0, duplicate 0
- gate: not met
