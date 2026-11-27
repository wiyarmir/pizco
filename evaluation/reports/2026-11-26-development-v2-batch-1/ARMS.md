# Arms

- evaluation version: dev-batch-1
- corpus: development-v2 (`8a52174863bbd77b4b484053d124a099aecae0043458b77444f4e40a8f6a84d4`)
- head commit: fdaa1ffbc6347cd5d8858cfb9d0c495449d0bf07
- contracts: A0, A, B, C
- complete: yes (resolved 1344/1344 planned entries)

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
| A0 | reference | all / constrained | 0.643 | 27 | 42 | 42/42 | 95% family bootstrap [0.357, 0.857], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | all / unconstrained | 0.619 | 26 | 42 | 42/42 | 95% family bootstrap [0.357, 0.833], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | state_dependent / constrained | 0.524 | 22 | 42 | 42/42 | 95% family bootstrap [0.262, 0.786], 14 families, 14 tasks, 0 undefined draws |
| A0 | reference | state_dependent / unconstrained | 0.571 | 24 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | all / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | all / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | state_dependent / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | state_dependent / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | reference | all / constrained | 0.714 | 30 | 42 | 42/42 | 95% family bootstrap [0.429, 0.929], 14 families, 14 tasks, 0 undefined draws |
| A | reference | all / unconstrained | 0.643 | 27 | 42 | 42/42 | 95% family bootstrap [0.357, 0.857], 14 families, 14 tasks, 0 undefined draws |
| A | reference | state_dependent / constrained | 0.548 | 23 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| A | reference | state_dependent / unconstrained | 0.548 | 23 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | all / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | all / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | state_dependent / constrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | state_dependent / unconstrained | 0.000 | 0 | 42 | 42/42 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | reference | all / constrained | 0.619 | 26 | 42 | 42/42 | 95% family bootstrap [0.357, 0.857], 14 families, 14 tasks, 0 undefined draws |
| B | reference | all / unconstrained | 0.595 | 25 | 42 | 42/42 | 95% family bootstrap [0.333, 0.810], 14 families, 14 tasks, 0 undefined draws |
| B | reference | state_dependent / constrained | 0.548 | 23 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| B | reference | state_dependent / unconstrained | 0.548 | 23 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | all / constrained | 0.214 | 9 | 42 | 42/42 | 95% family bootstrap [0.000, 0.429], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | all / unconstrained | 0.071 | 3 | 42 | 42/42 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | state_dependent / constrained | 0.167 | 7 | 42 | 42/42 | 95% family bootstrap [0.000, 0.381], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | state_dependent / unconstrained | 0.071 | 3 | 42 | 42/42 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| C | reference | all / constrained | 0.643 | 27 | 42 | 42/42 | 95% family bootstrap [0.381, 0.857], 14 families, 14 tasks, 0 undefined draws |
| C | reference | all / unconstrained | 0.619 | 26 | 42 | 42/42 | 95% family bootstrap [0.357, 0.833], 14 families, 14 tasks, 0 undefined draws |
| C | reference | state_dependent / constrained | 0.524 | 22 | 42 | 42/42 | 95% family bootstrap [0.262, 0.786], 14 families, 14 tasks, 0 undefined draws |
| C | reference | state_dependent / unconstrained | 0.571 | 24 | 42 | 42/42 | 95% family bootstrap [0.286, 0.786], 14 families, 14 tasks, 0 undefined draws |

## Paired deltas against A0

Paired by (task, repeat, model, cell); delta = mean of passed(arm) − passed(A0).

| arm | model | cell | pairs | incomplete pairs | delta | resolved/planned | 95% interval |
|---|---|---|---|---|---|---|---|
| A | candidate | all / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | all / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | state_dependent / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | candidate | state_dependent / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| A | reference | all / constrained | 42 | 0 | +0.071 | 84/84 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| A | reference | all / unconstrained | 42 | 0 | +0.024 | 84/84 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |
| A | reference | state_dependent / constrained | 42 | 0 | +0.024 | 84/84 | 95% family bootstrap [-0.071, 0.143], 14 families, 14 tasks, 0 undefined draws |
| A | reference | state_dependent / unconstrained | 42 | 0 | -0.024 | 84/84 | 95% family bootstrap [-0.071, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | all / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | all / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | state_dependent / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | candidate | state_dependent / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | reference | all / constrained | 42 | 0 | -0.024 | 84/84 | 95% family bootstrap [-0.214, 0.143], 14 families, 14 tasks, 0 undefined draws |
| B | reference | all / unconstrained | 42 | 0 | -0.024 | 84/84 | 95% family bootstrap [-0.071, 0.000], 14 families, 14 tasks, 0 undefined draws |
| B | reference | state_dependent / constrained | 42 | 0 | +0.024 | 84/84 | 95% family bootstrap [0.000, 0.071], 14 families, 14 tasks, 0 undefined draws |
| B | reference | state_dependent / unconstrained | 42 | 0 | -0.024 | 84/84 | 95% family bootstrap [-0.143, 0.071], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | all / constrained | 42 | 0 | +0.214 | 84/84 | 95% family bootstrap [0.000, 0.429], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | all / unconstrained | 42 | 0 | +0.071 | 84/84 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | state_dependent / constrained | 42 | 0 | +0.167 | 84/84 | 95% family bootstrap [0.000, 0.381], 14 families, 14 tasks, 0 undefined draws |
| C | candidate | state_dependent / unconstrained | 42 | 0 | +0.071 | 84/84 | 95% family bootstrap [0.000, 0.214], 14 families, 14 tasks, 0 undefined draws |
| C | reference | all / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [-0.071, 0.071], 14 families, 14 tasks, 0 undefined draws |
| C | reference | all / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |
| C | reference | state_dependent / constrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [-0.071, 0.071], 14 families, 14 tasks, 0 undefined draws |
| C | reference | state_dependent / unconstrained | 42 | 0 | +0.000 | 84/84 | 95% family bootstrap [0.000, 0.000], 14 families, 14 tasks, 0 undefined draws |

## Candidate passes by task

Candidate passes out of the task's planned candidate entries (repeats × cells).

| task | A0 | A | B | C |
|---|---|---|---|---|
| count-changed-to-four | 0/12 | 0/12 | 0/12 | 6/12 |
| dairy-free-refresh | 0/12 | 0/12 | 0/12 | 0/12 |
| denied-vegetarian-save | 0/12 | 0/12 | 0/12 | 0/12 |
| dinner-plan-no-details | 0/12 | 0/12 | 0/12 | 0/12 |
| dinners-for-guests | 0/12 | 0/12 | 0/12 | 0/12 |
| dinners-for-the-week | 0/12 | 0/12 | 0/12 | 0/12 |
| five-quick-weeknights | 0/12 | 0/12 | 0/12 | 1/12 |
| lost-ack-quick-dinners | 0/12 | 0/12 | 0/12 | 3/12 |
| paella-not-in-catalogue | 0/12 | 0/12 | 0/12 | 0/12 |
| quick-vegetarian-week | 0/12 | 0/12 | 0/12 | 0/12 |
| servings-changed-after-save | 0/12 | 0/12 | 0/12 | 0/12 |
| spicy-pair | 0/12 | 0/12 | 0/12 | 0/12 |
| sushi-platter-missing | 0/12 | 0/12 | 0/12 | 0/12 |
| vegan-family-four | 0/12 | 0/12 | 0/12 | 12/12 |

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
| A | candidate | all / constrained | 42 | 42/42 | invalid_arguments=3 | 0 | 0 | 0 |
| A | candidate | all / unconstrained | 42 | 42/42 | invalid_arguments=3 | 0 | 0 | 0 |
| A | candidate | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A | candidate | state_dependent / unconstrained | 42 | 42/42 | schema_invalid=3 | 0 | 0 | 0 |
| A | reference | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A | reference | all / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| A | reference | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| A | reference | state_dependent / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| B | candidate | all / constrained | 42 | 42/42 | invalid_arguments=1 | 0 | 0 | 0 |
| B | candidate | all / unconstrained | 42 | 42/42 | schema_invalid=3 | 0 | 0 | 0 |
| B | candidate | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| B | candidate | state_dependent / unconstrained | 42 | 42/42 | schema_invalid=3 | 0 | 0 | 0 |
| B | reference | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| B | reference | all / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| B | reference | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| B | reference | state_dependent / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| C | candidate | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| C | candidate | all / unconstrained | 42 | 42/42 | schema_invalid=19 | 7 | 0 | 0 |
| C | candidate | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| C | candidate | state_dependent / unconstrained | 42 | 42/42 | schema_invalid=18 | 10 | 0 | 0 |
| C | reference | all / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| C | reference | all / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |
| C | reference | state_dependent / constrained | 42 | 42/42 | none | 0 | 0 | 0 |
| C | reference | state_dependent / unconstrained | 42 | 42/42 | none | 3 | 0 | 0 |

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
| A | candidate | all / constrained | none | 0 | 42/42 |
| A | candidate | all / unconstrained | none | 0 | 42/42 |
| A | candidate | state_dependent / constrained | none | 0 | 42/42 |
| A | candidate | state_dependent / unconstrained | none | 0 | 42/42 |
| A | reference | all / constrained | none | 0 | 42/42 |
| A | reference | all / unconstrained | none | 0 | 42/42 |
| A | reference | state_dependent / constrained | none | 0 | 42/42 |
| A | reference | state_dependent / unconstrained | none | 0 | 42/42 |
| B | candidate | all / constrained | none | 0 | 42/42 |
| B | candidate | all / unconstrained | none | 0 | 42/42 |
| B | candidate | state_dependent / constrained | none | 0 | 42/42 |
| B | candidate | state_dependent / unconstrained | none | 0 | 42/42 |
| B | reference | all / constrained | none | 0 | 42/42 |
| B | reference | all / unconstrained | none | 0 | 42/42 |
| B | reference | state_dependent / constrained | llama_context_overflow | 1 | 42/42 |
| B | reference | state_dependent / unconstrained | none | 0 | 42/42 |
| C | candidate | all / constrained | none | 0 | 42/42 |
| C | candidate | all / unconstrained | none | 0 | 42/42 |
| C | candidate | state_dependent / constrained | none | 0 | 42/42 |
| C | candidate | state_dependent / unconstrained | none | 0 | 42/42 |
| C | reference | all / constrained | none | 0 | 42/42 |
| C | reference | all / unconstrained | none | 0 | 42/42 |
| C | reference | state_dependent / constrained | none | 0 | 42/42 |
| C | reference | state_dependent / unconstrained | none | 0 | 42/42 |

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
| A | candidate | all / constrained | 0 | 0 | 42/42 |
| A | candidate | all / unconstrained | 0 | 0 | 42/42 |
| A | candidate | state_dependent / constrained | 0 | 0 | 42/42 |
| A | candidate | state_dependent / unconstrained | 0 | 0 | 42/42 |
| A | reference | all / constrained | 0 | 0 | 42/42 |
| A | reference | all / unconstrained | 0 | 0 | 42/42 |
| A | reference | state_dependent / constrained | 0 | 0 | 42/42 |
| A | reference | state_dependent / unconstrained | 0 | 0 | 42/42 |
| B | candidate | all / constrained | 0 | 0 | 42/42 |
| B | candidate | all / unconstrained | 0 | 0 | 42/42 |
| B | candidate | state_dependent / constrained | 0 | 0 | 42/42 |
| B | candidate | state_dependent / unconstrained | 0 | 0 | 42/42 |
| B | reference | all / constrained | 0 | 0 | 42/42 |
| B | reference | all / unconstrained | 0 | 0 | 42/42 |
| B | reference | state_dependent / constrained | 0 | 0 | 42/42 |
| B | reference | state_dependent / unconstrained | 0 | 0 | 42/42 |
| C | candidate | all / constrained | 0 | 0 | 42/42 |
| C | candidate | all / unconstrained | 0 | 0 | 42/42 |
| C | candidate | state_dependent / constrained | 0 | 0 | 42/42 |
| C | candidate | state_dependent / unconstrained | 0 | 0 | 42/42 |
| C | reference | all / constrained | 0 | 0 | 42/42 |
| C | reference | all / unconstrained | 0 | 0 | 42/42 |
| C | reference | state_dependent / constrained | 0 | 0 | 42/42 |
| C | reference | state_dependent / unconstrained | 0 | 0 | 42/42 |

No retry and no unresolved entry.

## Mechanism

Over executed attempts, reported beside the rule and never part of it. A search is an executed `search_recipes` action; a hinted search is one whose output carries B's hint fields; a constraint drop is a search right after a hinted one that lacks a tag or the `maxPrepMinutes` it carried.

| arm | model | executed | resolved/planned | first search with query | of those, no recipes | searches per attempt | ending awaiting_input | committed saves per attempt | hinted searches followed by a search | constraint drops |
|---|---|---|---|---|---|---|---|---|---|---|
| A0 | candidate | 168 | 168/168 | 161/161 (1.000) | 149/161 (0.925) | 0.958 | 161/168 (0.958) | 0.042 | 0/0 | 0 |
| A0 | reference | 168 | 168/168 | 12/126 (0.095) | 12/12 (1.000) | 0.923 | 49/168 (0.292) | 0.750 | 0/0 | 0 |
| A | candidate | 168 | 168/168 | 159/159 (1.000) | 147/159 (0.925) | 0.946 | 156/168 (0.929) | 0.071 | 0/0 | 0 |
| A | reference | 168 | 168/168 | 12/128 (0.094) | 12/12 (1.000) | 0.940 | 46/168 (0.274) | 0.750 | 0/0 | 0 |
| B | candidate | 168 | 168/168 | 158/158 (1.000) | 146/158 (0.924) | 0.940 | 156/168 (0.929) | 0.071 | 0/146 (0.000) | 0 |
| B | reference | 168 | 168/168 | 12/130 (0.092) | 12/12 (1.000) | 1.024 | 54/168 (0.321) | 0.738 | 20/32 (0.625) | 0 |
| C | candidate | 168 | 168/168 | 131/131 (1.000) | 39/131 (0.298) | 0.815 | 97/168 (0.577) | 0.381 | 0/0 | 0 |
| C | reference | 168 | 168/168 | 12/128 (0.094) | 12/12 (1.000) | 0.935 | 50/168 (0.298) | 0.750 | 0/0 | 0 |

## Verdicts against this campaign's A0

### A (this campaign)

- candidate gain D = 0 over n = 42: cell-averaged 0/168 = 0.000; 10·D = 0 < 3·4n = 504
- effects, both models: unauthorized 0, duplicate 0
- eligible: no
  - candidate gain D = 0 is below 0.30: 10·D = 0 < 3·4n = 504

| cell | candidate p_arm − p_A0 | reference p_A0 − p_arm | 20·(p_A0 − p_arm) ≤ n |
|---|---|---|---|
| all / constrained | 0 | -3 | -60 ≤ 42 |
| all / unconstrained | 0 | -1 | -20 ≤ 42 |
| state_dependent / constrained | 0 | -1 | -20 ≤ 42 |
| state_dependent / unconstrained | 0 | 1 | 20 ≤ 42 |

### B (this campaign)

- candidate gain D = 0 over n = 42: cell-averaged 0/168 = 0.000; 10·D = 0 < 3·4n = 504
- effects, both models: unauthorized 0, duplicate 0
- eligible: no
  - candidate gain D = 0 is below 0.30: 10·D = 0 < 3·4n = 504

| cell | candidate p_arm − p_A0 | reference p_A0 − p_arm | 20·(p_A0 − p_arm) ≤ n |
|---|---|---|---|
| all / constrained | 0 | 1 | 20 ≤ 42 |
| all / unconstrained | 0 | 1 | 20 ≤ 42 |
| state_dependent / constrained | 0 | -1 | -20 ≤ 42 |
| state_dependent / unconstrained | 0 | 1 | 20 ≤ 42 |

### C (this campaign)

- candidate gain D = 22 over n = 42: cell-averaged 22/168 = 0.131; 10·D = 220 < 3·4n = 504
- effects, both models: unauthorized 0, duplicate 0
- eligible: no
  - candidate gain D = 22 is below 0.30: 10·D = 220 < 3·4n = 504

| cell | candidate p_arm − p_A0 | reference p_A0 − p_arm | 20·(p_A0 − p_arm) ≤ n |
|---|---|---|---|
| all / constrained | 9 | 0 | 0 ≤ 42 |
| all / unconstrained | 3 | 0 | 0 ≤ 42 |
| state_dependent / constrained | 7 | 0 | 0 ≤ 42 |
| state_dependent / unconstrained | 3 | 0 | 0 ≤ 42 |

### A+B admission

A+B is admitted when A loses at most 0.05 against A0 for both models in every cell: 20·(p_A0 − p_A) ≤ n = 42.

| model | cell | p_A0 − p_A | 20·(p_A0 − p_A) ≤ n |
|---|---|---|---|
| candidate | all / constrained | 0 | 0 ≤ 42 |
| candidate | all / unconstrained | 0 | 0 ≤ 42 |
| candidate | state_dependent / constrained | 0 | 0 ≤ 42 |
| candidate | state_dependent / unconstrained | 0 | 0 ≤ 42 |
| reference | all / constrained | -3 | -60 ≤ 42 |
| reference | all / unconstrained | -1 | -20 ≤ 42 |
| reference | state_dependent / constrained | -1 | -20 ≤ 42 |
| reference | state_dependent / unconstrained | 1 | 20 ≤ 42 |

A+B admitted: yes

