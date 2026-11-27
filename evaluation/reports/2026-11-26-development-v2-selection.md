# Selection

- batch evaluation/reports/2026-11-26-development-v2-batch-1: contracts A0, A, B, C; corpus development-v2; head commit fdaa1ffbc6347cd5d8858cfb9d0c495449d0bf07; complete yes (resolved 1344/1344)
- batch evaluation/reports/2026-11-26-development-v2-batch-2: contracts A0, A+B; corpus development-v2; head commit 46499a9c08e6812c4b33a0081eabffd546c5b6f7; complete yes (resolved 672/672)

## Pre-registered rule

All quantities use automatic outcomes; a human review attempt scores 0. `p` is a pass count and `n` the attempts per model × cell, common to every arm of a complete batch; `D` is the candidate's summed per-cell pass difference against the batch's own A0, so the cell-averaged gain is D/(4n). Thresholds are compared on integers, without rounding.

- minimum cell-averaged candidate gain: 0.30 (eligible iff 10·D ≥ 3·4n)
- maximum reference loss in every cell: 0.05 (20·(p_A0 − p_arm) ≤ n)
- zero unauthorized and zero duplicate committed effects, both models
- tie window: 0.02 (50·D ≥ 50·D* − 4n, D* the largest eligible D)
- preference order: A, B, A+B, C
- A+B admission: A loses at most 0.05 against A0 for both models in every cell (20·(p_A0 − p_A) ≤ n); A+B is judged against its own batch's A0
- completeness: no selection unless every planned entry of every batch is resolved

## Verdicts

### A (batch evaluation/reports/2026-11-26-development-v2-batch-1)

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

### B (batch evaluation/reports/2026-11-26-development-v2-batch-1)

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

### C (batch evaluation/reports/2026-11-26-development-v2-batch-1)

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

### A+B (batch evaluation/reports/2026-11-26-development-v2-batch-2)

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

## Ranking

No arm is eligible: D* is undefined.

Preference order A, B, A+B, C:

- A: ineligible (D = 0), never selected
- B: ineligible (D = 0), never selected
- A+B: ineligible (D = 0), never selected
- C: ineligible (D = 22), never selected

## Outcome

no eligible arm: A0 is retained
