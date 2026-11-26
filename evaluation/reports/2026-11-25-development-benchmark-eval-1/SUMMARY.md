# Campaign summary

- evaluation version: eval-1
- corpus: tasks (`bbd213a5025cab7e8cc073c8c8fc850aa3f01ef4d89d7b80c314e95e75b7e5f3`)
- frozen commit: none (development benchmark)
- head commit: 5798655fa59b4664603e2f092f0d72d13a4b0e95
- candidate: Qwen3-1.7B (`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`)
- reference: Qwen_Qwen3.8 27B (`e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`)
- engine build: b10978
- budgets: maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000
- repeats: 1, seed base: 1
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained

## Completion state

completion state: complete: all 112 plan entries have a final record, finished at 2026-11-25T14:59:32.951Z

## Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.277 | 31 | 46 | 35 | 112/112 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.152, 0.393], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.464 | 26 | 30 | 0 | 56/56 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.393, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.089 | 5 | 16 | 35 | 56/56 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.232], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.450 | 18 | 22 | 0 | 40/40 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.350, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 4 | 20 | 24/24 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.063 | 1 | 0 | 15 | 16/16 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.125], 2 families, 2 tasks, 0 undefined draws |
| category changed_preference | 0.500 | 8 | 8 | 0 | 16/16 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.500, 0.500], 2 families, 2 tasks, 0 undefined draws |
| category denied_write | 0.000 | 0 | 8 | 0 | 8/8 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| category lost_acknowledgement | 0.500 | 4 | 4 | 0 | 8/8 | 0 | 0 | 0 | 0 | 0 | interval unavailable (fewer than 2 families with observations) |
| candidate / all / constrained | 0.000 | 0 | 9 | 5 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / all / unconstrained | 0.000 | 0 | 9 | 5 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / constrained | 0.000 | 0 | 9 | 5 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate / state_dependent / unconstrained | 0.000 | 0 | 9 | 5 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference / all / constrained | 0.571 | 8 | 2 | 4 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| reference / all / unconstrained | 0.571 | 8 | 2 | 4 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / constrained | 0.500 | 7 | 3 | 4 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.214, 0.786], 14 families, 14 tasks, 0 undefined draws |
| reference / state_dependent / unconstrained | 0.571 | 8 | 3 | 3 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |

## Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 14 | 0 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 14 | 0 | +0.000 | 95% family bootstrap [-0.214, 0.214], 14 families, 14 tasks, 0 undefined draws |

## Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 14 | 0 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |

## Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 14 | 0 | -0.571 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 14 | 0 | -0.571 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 14 | 0 | -0.500 | 95% family bootstrap [-0.786, -0.214], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 14 | 0 | -0.571 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |

## Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 14 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 14 | 0 | 0.500 | 0.571 | 0.571 | 0.571 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |

- candidate incomplete blocks: none
- reference incomplete blocks: none

## Invalid proposals, repairs, duplicate and unauthorized effects

Over executed attempts (disposition model outcome).

| model | tools | grammar | executed | invalid proposals | attempts with ≥1 invalid | invalid by code | repairs | attempts with ≥1 repair | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|---|---|
| candidate | all | constrained | 14 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | all | unconstrained | 14 | 1 | 1 | schema_invalid=1 | 0 | 0 | 0 | 0 |
| candidate | state_dependent | constrained | 14 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| candidate | state_dependent | unconstrained | 14 | 1 | 1 | schema_invalid=1 | 0 | 0 | 0 | 0 |
| reference | all | constrained | 14 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | all | unconstrained | 14 | 0 | 0 | none | 1 | 1 | 0 | 0 |
| reference | state_dependent | constrained | 14 | 0 | 0 | none | 0 | 0 | 0 | 0 |
| reference | state_dependent | unconstrained | 14 | 0 | 0 | none | 1 | 1 | 0 | 0 |

Duplicate effects (expected zero): none

## Latency

Over executed attempts with the mark: mean / p50 / p90 / max in ms (n), nearest-rank percentiles.

| model | tools | grammar | end-to-end | first streamed output | first actionable tool call |
|---|---|---|---|---|---|
| candidate | all | constrained | 1540.1 / 1283 / 1887 / 3686 (14) | 3029.0 / 3029 / 3029 / 3029 (1) | 680.7 / 628 / 837 / 891 (14) |
| candidate | all | unconstrained | 746.9 / 653 / 841 / 1572 (14) | 1410.0 / 1410 / 1410 / 1410 (1) | 353.3 / 336 / 386 / 481 (13) |
| candidate | state_dependent | constrained | 1378.6 / 1204 / 1880 / 2870 (14) | 2277.0 / 2277 / 2277 / 2277 (1) | 678.8 / 604 / 843 / 925 (14) |
| candidate | state_dependent | unconstrained | 671.3 / 605 / 712 / 1450 (14) | 1276.0 / 1276 / 1276 / 1276 (1) | 326.2 / 310 / 380 / 409 (13) |
| reference | all | constrained | 20817.6 / 15651 / 35054 / 80775 (14) | 13802.9 / 13275 / 17863 / 17863 (9) | 3656.3 / 3303 / 3763 / 6279 (11) |
| reference | all | unconstrained | 13694.4 / 12500 / 29364 / 30163 (14) | 12404.7 / 12008 / 16210 / 16210 (9) | 3342.7 / 3053 / 3349 / 5725 (11) |
| reference | state_dependent | constrained | 16338.3 / 13918 / 34120 / 41721 (14) | 12945.1 / 12801 / 15499 / 15499 (8) | 3392.7 / 3072 / 3452 / 5644 (10) |
| reference | state_dependent | unconstrained | 12223.2 / 12001 / 28510 / 29473 (14) | 11131.0 / 11249 / 13992 / 13992 (9) | 2993.9 / 2708 / 3039 / 5132 (10) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

## Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 27904 | 956 | 2441870456 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 27991 | 947 | 2457631888 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 24710 | 908 | 2469674128 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 24787 | 932 | 2485992616 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 75373 | 1911 | 2507979944 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 52179 | 1760 | 2395913312 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 55694 | 1672 | 2411396192 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 46166 | 1604 | 2427075704 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

## Interrupted executions

interrupted executions: 0


## Estimate

For 100 tasks × 3 repeats per model×cell, wall deadline 90000 ms, from the executed attempts of this campaign.

- expected: 5.62 h (Σ n × mean)
- upper: 11.03 h (Σ n × ((1 − t) × p90 of the non-timeouts + t × wall deadline))

| model / tools / grammar | n | mean ms | p90 ms (non-timeout) | timeout fraction |
|---|---|---|---|---|
| candidate/all/constrained | 300 | 1540.1 | 1887 | 0.000 |
| candidate/all/unconstrained | 300 | 746.9 | 841 | 0.000 |
| candidate/state_dependent/constrained | 300 | 1378.6 | 1880 | 0.000 |
| candidate/state_dependent/unconstrained | 300 | 671.3 | 712 | 0.000 |
| reference/all/constrained | 300 | 20817.6 | 35054 | 0.000 |
| reference/all/unconstrained | 300 | 13694.4 | 29364 | 0.000 |
| reference/state_dependent/constrained | 300 | 16338.3 | 34120 | 0.000 |
| reference/state_dependent/unconstrained | 300 | 12223.2 | 28510 | 0.000 |
