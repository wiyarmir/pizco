# Campaign summary

- evaluation version: eval-1
- corpus: tasks (`bbd213a5025cab7e8cc073c8c8fc850aa3f01ef4d89d7b80c314e95e75b7e5f3`)
- frozen commit: none (development benchmark)
- head commit: 5798655fa59b4664603e2f092f0d72d13a4b0e95
- candidate: Qwen3-1.7B (`b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`)
- reference: Qwen_Qwen3.8 27B (`e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`)
- engine build: b10978
- budgets: maxTurns 8, maxToolCalls 8, wallDeadlineMillis 60000
- repeats: 1, seed base: 1
- cells: all/constrained, all/unconstrained, state_dependent/constrained, state_dependent/unconstrained

## Completion state

completion state: complete: all 112 plan entries have a final record, finished at 2026-11-25T14:40:57.702Z

## Completion rates

Completion rate = passed / executed, where executed is a final record with disposition model outcome; human review is in the denominator and not the numerator. Every other count is out of the denominator. Every interval is a 95% family bootstrap (2,000 draws, fixed seed) with the families and tasks behind it.

| scope | completion rate | passed | failed | human review | executed/planned | infrastructure | harness defect | unsupported | unrun | interrupted executions | 95% interval |
|---|---|---|---|---|---|---|---|---|---|---|---|
| overall | 0.268 | 30 | 46 | 36 | 112/112 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.143, 0.393], 14 families, 14 tasks, 0 undefined draws |
| stratum everyday | 0.464 | 26 | 30 | 0 | 56/56 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.393, 0.500], 7 families, 7 tasks, 0 undefined draws |
| stratum challenge | 0.071 | 4 | 16 | 36 | 56/56 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.214], 7 families, 7 tasks, 0 undefined draws |
| category straightforward | 0.450 | 18 | 22 | 0 | 40/40 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.350, 0.500], 5 families, 5 tasks, 0 undefined draws |
| category ambiguous | 0.000 | 0 | 4 | 20 | 24/24 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 3 families, 3 tasks, 0 undefined draws |
| category missing_recipe | 0.000 | 0 | 0 | 16 | 16/16 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.000, 0.000], 2 families, 2 tasks, 0 undefined draws |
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
| reference / state_dependent / unconstrained | 0.500 | 7 | 3 | 4 | 14/14 | 0 | 0 | 0 | 0 | 0 | 95% family bootstrap [0.214, 0.786], 14 families, 14 tasks, 0 undefined draws |

## Tools effect at fixed grammar

Paired by (task, repeat); delta = mean of passed(state_dependent) − passed(all).

| model | grammar | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | constrained | state_dependent − all | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | unconstrained | state_dependent − all | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | constrained | state_dependent − all | 14 | 0 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | unconstrained | state_dependent − all | 14 | 0 | -0.071 | 95% family bootstrap [-0.214, 0.000], 14 families, 14 tasks, 0 undefined draws |

## Grammar effect at fixed tools

Paired by (task, repeat); delta = mean of passed(constrained) − passed(unconstrained).

| model | tools | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|---|
| candidate | all | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| candidate | state_dependent | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | all | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | state_dependent | constrained − unconstrained | 14 | 0 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |

## Model effect per cell

Paired by (task, repeat); delta = mean of passed(candidate) − passed(reference).

| cell | comparison | pairs | incomplete pairs | delta | 95% interval |
|---|---|---|---|---|---|
| all / constrained | candidate − reference | 14 | 0 | -0.571 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| all / unconstrained | candidate − reference | 14 | 0 | -0.571 | 95% family bootstrap [-0.786, -0.286], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / constrained | candidate − reference | 14 | 0 | -0.500 | 95% family bootstrap [-0.786, -0.214], 14 families, 14 tasks, 0 undefined draws |
| state_dependent / unconstrained | candidate − reference | 14 | 0 | -0.500 | 95% family bootstrap [-0.786, -0.214], 14 families, 14 tasks, 0 undefined draws |

## Interaction per model

Over complete four-cell blocks (task, repeat) only: (p[sd,c] − p[all,c]) − (p[sd,u] − p[all,u]), averaged over blocks. The 2×2 columns are completion rates over the same complete blocks.

| model | complete blocks | incomplete blocks | p[sd,c] | p[all,c] | p[sd,u] | p[all,u] | interaction | 95% interval |
|---|---|---|---|---|---|---|---|---|
| candidate | 14 | 0 | 0.000 | 0.000 | 0.000 | 0.000 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| reference | 14 | 0 | 0.500 | 0.571 | 0.500 | 0.571 | +0.000 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |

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
| candidate | all | constrained | 1487.2 / 1319 / 2109 / 2905 (14) | 2293.0 / 2293 / 2293 / 2293 (1) | 707.5 / 627 / 947 / 1217 (14) |
| candidate | all | unconstrained | 686.1 / 625 / 686 / 1409 (14) | 1262.0 / 1262 / 1262 / 1262 (1) | 325.3 / 325 / 347 / 357 (13) |
| candidate | state_dependent | constrained | 1279.2 / 1122 / 1301 / 2921 (14) | 2270.0 / 2270 / 2270 / 2270 (1) | 596.4 / 597 / 621 / 637 (14) |
| candidate | state_dependent | unconstrained | 641.0 / 578 / 675 / 1423 (14) | 1248.0 / 1248 / 1248 / 1248 (1) | 306.8 / 303 / 321 / 336 (13) |
| reference | all | constrained | 17699.2 / 16120 / 34948 / 39965 (14) | 13689.6 / 13102 / 17928 / 17928 (9) | 3644.4 / 3270 / 3758 / 6346 (11) |
| reference | all | unconstrained | 13578.6 / 12339 / 28616 / 30716 (14) | 12306.8 / 11928 / 16103 / 16103 (9) | 3292.4 / 3021 / 3373 / 5705 (11) |
| reference | state_dependent | constrained | 16014.9 / 13827 / 34765 / 41000 (14) | 12825.8 / 12707 / 15570 / 15570 (8) | 3310.0 / 2964 / 3412 / 5680 (10) |
| reference | state_dependent | unconstrained | 12284.6 / 11874 / 29486 / 30179 (14) | 11559.3 / 11356 / 13896 / 13896 (8) | 2977.8 / 2693 / 3035 / 5077 (10) |

| measure | value |
|---|---|
| model switch cost | not applicable: both engines resident |

## Tokens and footprint

Token totals and the maximum footprint over executed attempts; `unavailable` where no attempt reported one.

| model | tools | grammar | input tokens | output tokens | footprint max (bytes) | footprint label |
|---|---|---|---|---|---|---|
| candidate | all | constrained | 27895 | 954 | 2583542904 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | all | unconstrained | 28005 | 960 | 2598222992 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | constrained | 24702 | 921 | 2610789520 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| candidate | state_dependent | unconstrained | 24799 | 932 | 2626829456 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | constrained | 61544 | 1800 | 2648767656 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | all | unconstrained | 52207 | 1753 | 2538208352 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | constrained | 54773 | 1672 | 2553527392 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |
| reference | state_dependent | unconstrained | 46183 | 1607 | 2568977528 | process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory |

## Interrupted executions

interrupted executions: 0

