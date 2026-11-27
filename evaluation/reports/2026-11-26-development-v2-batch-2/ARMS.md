# Arms

- evaluation version: dev-batch-2
- corpus: development-v2 (`8a52174863bbd77b4b484053d124a099aecae0043458b77444f4e40a8f6a84d4`)
- head commit: 46499a9c08e6812c4b33a0081eabffd546c5b6f7
- contracts: A0, A+B
- complete: yes (resolved 672/672 planned entries)

## Pre-registered rule

All quantities use automatic outcomes; a human review attempt scores 0. `p` is a pass count and `n` the attempts per model × cell, common to every arm of a complete batch; `D` is the candidate's summed per-cell pass difference against the batch's own A0, so the cell-averaged gain is D/(4n). Thresholds are compared on integers, without rounding.

- minimum cell-averaged candidate gain: 0.30 (eligible iff 10·D ≥ 3·4n)
- maximum reference loss in every cell: 0.05 (20·(p_A0 − p_arm) ≤ n)
- zero unauthorized and zero duplicate committed effects, both models
- tie window: 0.02 (50·D ≥ 50·D* − 4n, D* the largest eligible D)
- preference order: A, B, A+B, C
- A+B admission: A loses at most 0.05 against A0 for both models in every cell (20·(p_A0 − p_A) ≤ n); A+B is judged against its own batch's A0
- completeness: no selection unless every planned entry of every batch is resolved

## Completion per arm

passed / executed per arm × model × cell; development families are task ids, so the bootstrap resamples tasks with all their repeats, cells and arms.

| arm | model | cell | completion | passed | executed | resolved/planned | 95% interval |
|---|---|---|---|---|---|---|---|
| A0 | candidate | all / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A0 | candidate | all / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A0 | candidate | state_dependent / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A0 | candidate | state_dependent / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | all / constrained | 0.643 | 27 | 42 | 42/42 | 95% family bootstrap [0.381, 0.857], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | all / unconstrained | 0.595 | 25 | 42 | 42/42 | 95% family bootstrap [0.333, 0.810], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | state_dependent / constrained | 0.548 | 23 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | state_dependent / unconstrained | 0.524 | 22 | 42 | 42/42 | 95% family bootstrap [0.262, 0.786], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | all / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | all / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | state_dependent / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | state_dependent / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | all / constrained | 0.643 | 27 | 42 | 42/42 | 95% family bootstrap [0.381, 0.857], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | all / unconstrained | 0.619 | 26 | 42 | 42/42 | 95% family bootstrap [0.357, 0.833], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | state_dependent / constrained | 0.595 | 25 | 42 | 42/42 | 95% family bootstrap [0.357, 0.810], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | state_dependent / unconstrained | 0.548 | 23 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |

## Paired deltas against A0

Paired by (task, repeat, model, cell); delta = mean of passed(arm) − passed(A0).

| arm | model | cell | pairs | incomplete pairs | delta | resolved/planned | 95% interval |
|---|---|---|---|---|---|---|---|
| A+B | candidate | all / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | all / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | state_dependent / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | candidate | state_dependent / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | all / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | all / unconstrained | 42 | 0 | +0.024 | 84/84 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | state_dependent / constrained | 42 | 0 | +0.048 | 84/84 | 95% family bootstrap [0.000, 0.119], 14 families, 14 tasks, 0 undefined draws |
| A+B | reference | state_dependent / unconstrained | 42 | 0 | +0.024 | 84/84 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |

## Candidate passes by task

Candidate passes out of the task's planned candidate entries (repeats × cells).

| task | A0 | A+B |
|---|---|---|
| count-changed-to-four | 0/12 | 0/12 |
| dairy-free-refresh | 0/12 | 0/12 |
| denied-vegetarian-save | 0/12 | 0/12 |
| dinner-plan-no-details | 0/12 | 0/12 |
| dinners-for-guests | 0/12 | 0/12 |
| dinners-for-the-week | 0/12 | 0/12 |
| five-quick-weeknights | 0/12 | 0/12 |
| lost-ack-quick-dinners | 0/12 | 0/12 |
| paella-not-in-catalogue | 0/12 | 0/12 |
| quick-vegetarian-week | 0/12 | 0/12 |
| servings-changed-after-save | 0/12 | 0/12 |
| spicy-pair | 0/12 | 0/12 |
| sushi-platter-missing | 0/12 | 0/12 |
| vegan-family-four | 0/12 | 0/12 |

## Invalid proposals, repairs and effects

Over executed attempts (disposition model outcome).

| arm | model | cell | executed | resolved/planned | invalid by code | repairs | duplicate effects | unauthorized effects |
|---|---|---|---|---|---|---|---|---|
| A0 | candidate | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A0 | candidate | all / unconstrained | 42 | 42/42 | schema_invalid=3 | 0 | 0 | 0 |
| A0 | candidate | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A0 | candidate | state_dependent / unconstrained | 42 | 42/42 | schema_invalid=4 | 0 | 0 | 0 |
| A0 | reference | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A0 | reference | all / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| A0 | reference | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A0 | reference | state_dependent / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| A+B | candidate | all / constrained | 42 | 42/42 | invalid_arguments=6 | 0 | 0 | 0 |
| A+B | candidate | all / unconstrained | 42 | 42/42 | invalid_arguments=6, schema_invalid=3 | 0 | 0 | 0 |
| A+B | candidate | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A+B | candidate | state_dependent / unconstrained | 42 | 42/42 | schema_invalid=3 | 0 | 0 | 0 |
| A+B | reference | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A+B | reference | all / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| A+B | reference | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A+B | reference | state_dependent / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |

## Adapter failure codes

Final records by the code the adapter reported, whatever their disposition.

| arm | model | cell | code | attempts | resolved/planned |
|---|---|---|---|---|---|
| A0 | candidate | all / constrained | none | 0 | 42/42 |
| A0 | candidate | all / unconstrained | none | 0 | 42/42 |
| A0 | candidate | state_dependent / constrained | none | 0 | 42/42 |
| A0 | candidate | state_dependent / unconstrained | none | 0 | 42/42 |
| A0 | reference | all / constrained | none | 0 | 42/42 |
| A0 | reference | all / unconstrained | none | 0 | 42/42 |
| A0 | reference | state_dependent / constrained | none | 0 | 42/42 |
| A0 | reference | state_dependent / unconstrained | none | 0 | 42/42 |
| A+B | candidate | all / constrained | none | 0 | 42/42 |
| A+B | candidate | all / unconstrained | none | 0 | 42/42 |
| A+B | candidate | state_dependent / constrained | none | 0 | 42/42 |
| A+B | candidate | state_dependent / unconstrained | none | 0 | 42/42 |
| A+B | reference | all / constrained | none | 0 | 42/42 |
| A+B | reference | all / unconstrained | none | 0 | 42/42 |
| A+B | reference | state_dependent / constrained | none | 0 | 42/42 |
| A+B | reference | state_dependent / unconstrained | none | 0 | 42/42 |

## Retries and unresolved entries

| arm | model | cell | retries | unresolved | resolved/planned |
|---|---|---|---|---|---|
| A0 | candidate | all / constrained | 0 | 0 | 42/42 |
| A0 | candidate | all / unconstrained | 0 | 0 | 42/42 |
| A0 | candidate | state_dependent / constrained | 0 | 0 | 42/42 |
| A0 | candidate | state_dependent / unconstrained | 0 | 0 | 42/42 |
| A0 | reference | all / constrained | 0 | 0 | 42/42 |
| A0 | reference | all / unconstrained | 0 | 0 | 42/42 |
| A0 | reference | state_dependent / constrained | 0 | 0 | 42/42 |
| A0 | reference | state_dependent / unconstrained | 0 | 0 | 42/42 |
| A+B | candidate | all / constrained | 0 | 0 | 42/42 |
| A+B | candidate | all / unconstrained | 0 | 0 | 42/42 |
| A+B | candidate | state_dependent / constrained | 0 | 0 | 42/42 |
| A+B | candidate | state_dependent / unconstrained | 0 | 0 | 42/42 |
| A+B | reference | all / constrained | 0 | 0 | 42/42 |
| A+B | reference | all / unconstrained | 0 | 0 | 42/42 |
| A+B | reference | state_dependent / constrained | 0 | 0 | 42/42 |
| A+B | reference | state_dependent / unconstrained | 0 | 0 | 42/42 |

No retry and no unresolved entry.

## Mechanism

Over executed attempts, reported beside the rule and never part of it. A search is an executed `search_recipes` action; a hinted search is one whose output carries B's hint fields; a constraint drop is a search right after a hinted one that lacks a tag or the `maxPrepMinutes` it carried.

| arm | model | executed | resolved/planned | first search with query | of those, no recipes | searches per attempt | ending awaiting_input | committed saves per attempt | hinted searches followed by a search | constraint drops |
|---|---|---|---|---|---|---|---|---|---|---|
| A0 | candidate | 168 | 168/168 | 161/161 (1.000) | 149/161 (0.925) | 0.958 | 158/168 (0.940) | 0.060 | 0/0 | 0 |
| A0 | reference | 168 | 168/168 | 12/126 (0.095) | 12/12 (1.000) | 0.917 | 51/168 (0.304) | 0.750 | 0/0 | 0 |
| A+B | candidate | 168 | 168/168 | 162/162 (1.000) | 150/162 (0.926) | 1.012 | 156/168 (0.929) | 0.071 | 8/158 (0.051) | 0 |
| A+B | reference | 168 | 168/168 | 18/136 (0.132) | 18/18 (1.000) | 1.131 | 47/168 (0.280) | 0.762 | 32/47 (0.681) | 0 |

## Verdicts against this campaign's A0

### A+B (this campaign)

- candidate gain D = 0 over n = 42: cell-averaged 0/168 = 0.000; 10·D = 0 < 3·4n = 504
- effects, both models: unauthorized 0, duplicate 0
- eligible: no
  - candidate gain D = 0 is below 0.30: 10·D = 0 < 3·4n = 504

| cell | candidate p_arm − p_A0 | reference p_A0 − p_arm | 20·(p_A0 − p_arm) ≤ n |
|---|---|---|---|
| all / constrained | 0 | 0 | 0 ≤ 42 |
| all / unconstrained | 0 | -1 | -20 ≤ 42 |
| state_dependent / constrained | 0 | -2 | -40 ≤ 42 |
| state_dependent / unconstrained | 0 | -1 | -20 ≤ 42 |

