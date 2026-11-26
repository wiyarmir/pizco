# Campaign summary

- evaluation version: eval-1
- corpus: corpus-v1 (`e7580d01a31e48370727480944f403ac1abd50f88cae2afc51a339dda854ecca`)
- frozen commit: cbd54884bb2c3b67ee3e19c9bbda125ac6c67cc9
- head commit: f769ccd233c81eab69e1bb10bd973994fe6e4f08
- candidate: Qwen3-1.7B (`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`)
- reference: Qwen_Qwen3.8 27B (`e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`)
- engine build: b10978
- budgets: maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000
- repeats: 3, seed base: 1
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained

## Completion state

completion state: complete: all 2400 plan entries have a final record, finished at 2026-11-25T23:56:19.949Z

## Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.275 | 660 | 1454 | 286 | 2400/2400 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.214, 0.336], 37 families, 100 tasks, 0 undefined draws |
| stratum everyday | 0.350 | 504 | 936 | 0 | 1440/1440 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.278, 0.427], 21 families, 60 tasks, 0 undefined draws |
| stratum challenge | 0.163 | 156 | 518 | 286 | 960/960 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.088, 0.246], 16 families, 40 tasks, 0 undefined draws |
| category straightforward | 0.342 | 123 | 237 | 0 | 360/360 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.158, 0.500], 5 families, 15 tasks, 0 undefined draws |
| category ambiguous | 0.242 | 58 | 153 | 29 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.102, 0.333], 4 families, 10 tasks, 0 undefined draws |
| category missing_recipe | 0.167 | 32 | 40 | 120 | 192/192 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.111, 0.250], 3 families, 8 tasks, 0 undefined draws |
| category changed_preference | 0.383 | 92 | 148 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.292, 0.467], 4 families, 10 tasks, 0 undefined draws |
| category denied_write | 0.036 | 6 | 154 | 8 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.083], 3 families, 7 tasks, 0 undefined draws |
| category lost_acknowledgement | 0.357 | 60 | 108 | 0 | 168/168 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.167, 0.500], 3 families, 7 tasks, 0 undefined draws |
| category dietary_constraint | 0.500 | 180 | 180 | 0 | 360/360 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 5 families, 15 tasks, 0 undefined draws |
| category servings | 0.108 | 26 | 214 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.229], 3 families, 10 tasks, 0 undefined draws |
| category exclusion | 0.346 | 83 | 157 | 0 | 240/240 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.222, 0.463], 4 families, 10 tasks, 0 undefined draws |
| category conflicting_constraints | 0.000 | 0 | 63 | 129 | 192/192 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 8 tasks, 0 undefined draws |
| candidate / all / constrained | 0.000 | 0 | 251 | 49 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 251 | 49 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 247 | 53 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 251 | 49 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| reference / all / constrained | 0.553 | 166 | 113 | 21 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.431, 0.676], 37 families, 100 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.533 | 160 | 124 | 16 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.411, 0.653], 37 families, 100 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.570 | 171 | 104 | 25 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.443, 0.697], 37 families, 100 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.543 | 163 | 113 | 24 | 300/300 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.415, 0.670], 37 families, 100 tasks, 0 undefined draws |

## Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 300 | 0 | +0.017 | 95% family bootstrap [-0.020, 0.059], 37 families, 100 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 300 | 0 | +0.010 | 95% family bootstrap [-0.033, 0.056], 37 families, 100 tasks, 0 undefined draws |

## Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 300 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 300 | 0 | +0.020 | 95% family bootstrap [0.003, 0.043], 37 families, 100 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 300 | 0 | +0.027 | 95% family bootstrap [0.003, 0.058], 37 families, 100 tasks, 0 undefined draws |

## Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 300 | 0 | -0.553 | 95% family bootstrap [-0.677, -0.431], 37 families, 100 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 300 | 0 | -0.533 | 95% family bootstrap [-0.654, -0.412], 37 families, 100 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 300 | 0 | -0.570 | 95% family bootstrap [-0.698, -0.444], 37 families, 100 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 300 | 0 | -0.543 | 95% family bootstrap [-0.670, -0.415], 37 families, 100 tasks, 0 undefined draws |

## Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 300 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 37 families, 100 tasks, 0 undefined draws |
| reference | 300 | 0 | 0.570 | 0.553 | 0.543 | 0.533 | +0.007 | 95% family bootstrap [-0.007, 0.025], 37 families, 100 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

## Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 300 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 300 | 51 | 51 | schema_invalid=51 | 3 | 3 | 0 | 0 |
| candidate | state_dependent | constrained | 300 | 2 | 2 | invalid_arguments=2 | 0 | 0 | 0 | 0 |
| candidate | state_dependent | unconstrained | 300 | 48 | 48 | schema_invalid=48 | 6 | 6 | 0 | 0 |
| reference | all | constrained | 300 | 6 | 6 | invalid_arguments=6 | 1 | 1 | 0 | 0 |
| reference | all | unconstrained | 300 | 6 | 6 | invalid_arguments=6 | 28 | 28 | 0 | 0 |
| reference | state_dependent | constrained | 300 | 8 | 8 | invalid_arguments=8 | 1 | 1 | 0 | 0 |
| reference | state_dependent | unconstrained | 300 | 6 | 6 | invalid_arguments=6 | 19 | 19 | 0 | 0 |

Duplicate effects (expected zero): none

## Latency

Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank percentiles.

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1224.0 / 1155 / 1353 / 2793 (300) | 1939.5 / 1774 / 2239 / 2242 (11) | 608.7 / 602 / 640 / 818 (300) |
| candidate | all | unconstrained | 640.6 / 607 / 680 / 1451 (300) | 1093.4 / 980 / 1283 / 1292 (11) | 324.7 / 323 / 339 / 381 (249) |
| candidate | state_dependent | constrained | 1220.7 / 1130 / 1319 / 8651 (300) | 2257.2 / 2161 / 3113 / 3113 (6) | 596.4 / 587 / 627 / 807 (297) |
| candidate | state_dependent | unconstrained | 620.5 / 580 / 637 / 3951 (300) | 1237.7 / 1239 / 1500 / 1500 (6) | 309.2 / 307 / 323 / 371 (249) |
| reference | all | constrained | 19389.1 / 15523 / 36993 / 90008 (300) | 16941.9 / 13271 / 27056 / 78829 (205) | 3502.4 / 3308 / 3794 / 7399 (234) |
| reference | all | unconstrained | 15144.6 / 13052 / 29493 / 64371 (300) | 14895.3 / 11863 / 21509 / 62120 (197) | 3192.8 / 3021 / 3374 / 6445 (230) |
| reference | state_dependent | constrained | 19528.5 / 15370 / 38150 / 86647 (300) | 17271.6 / 12993 / 29985 / 78539 (199) | 3263.9 / 3020 / 3505 / 6919 (230) |
| reference | state_dependent | unconstrained | 15068.9 / 12911 / 29251 / 69693 (300) | 14933.0 / 11589 / 23268 / 62999 (191) | 2933.5 / 2732 / 3085 / 5917 (230) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

## Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 574640 | 18820 | 3060628984 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 576339 | 18908 | 3060547064 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 538737 | 19118 | 3060497912 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 511500 | 19532 | 3055959544 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 1459061 | 42318 | 3061726712 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 1276739 | 41793 | 3061726712 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 1495992 | 42987 | 3065282040 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 1259717 | 42140 | 3061726712 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

## Interrupted executions

interrupted executions: 0

