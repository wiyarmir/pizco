# Secondary results (model-adjudicated, confirmed in the maintainer's stead)

**Model-adjudicated results, confirmed in the maintainer's stead: the maintainer delegated confirmation of the model decisions.** Decisions by adjudicator: claude-code 2.1.332 claude-opus-5-5 medium 6. Decisions by confirmer: claude-code 2.1.332 claude-opus-5-5 medium 6.

Human-review attempts replaced by the decisions in adjudication/ (6 decisions; adjudication/README.md says who made them and how); every other executed attempt keeps its automatic outcome. The primary results in SUMMARY.md are unchanged. Campaign eval-2, corpus corpus-v2.

## Adjudicated counts

| scope | success | failure | still indeterminate | of which undecided | executed | adjudicated completion rate (model-adjudicated, confirmed in the maintainer's stead; primary automatic outcomes unchanged) |
|---|---|---|---|---|---|---|
| overall | 442 | 1956 | 2 | 0 | 2400 | 0.184 |
| stratum everyday | 344 | 1096 | 0 | 0 | 1440 | 0.239 |
| stratum challenge | 98 | 860 | 2 | 0 | 960 | 0.102 |
| category straightforward | 74 | 286 | 0 | 0 | 360 | 0.206 |
| category ambiguous | 2 | 238 | 0 | 0 | 240 | 0.008 |
| category missing_recipe | 51 | 140 | 1 | 0 | 192 | 0.266 |
| category changed_preference | 69 | 171 | 0 | 0 | 240 | 0.288 |
| category denied_write | 4 | 163 | 1 | 0 | 168 | 0.024 |
| category lost_acknowledgement | 41 | 127 | 0 | 0 | 168 | 0.244 |
| category dietary_constraint | 116 | 244 | 0 | 0 | 360 | 0.322 |
| category servings | 26 | 214 | 0 | 0 | 240 | 0.108 |
| category exclusion | 59 | 181 | 0 | 0 | 240 | 0.246 |
| category conflicting_constraints | 0 | 192 | 0 | 0 | 192 | 0.000 |
| candidate / all / constrained | 0 | 299 | 1 | 0 | 300 | 0.000 |
| candidate / all / unconstrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| candidate / state_dependent / constrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| candidate / state_dependent / unconstrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| reference / all / constrained | 126 | 174 | 0 | 0 | 300 | 0.420 |
| reference / all / unconstrained | 112 | 188 | 0 | 0 | 300 | 0.373 |
| reference / state_dependent / constrained | 105 | 194 | 1 | 0 | 300 | 0.350 |
| reference / state_dependent / unconstrained | 99 | 201 | 0 | 0 | 300 | 0.330 |

## Adjudicated paired deltas

Paired by (task, repeat) over executed attempts, success scoring 1 and failure or indeterminate 0; delta = mean of score(first) − score(second).

| fixed | comparison | pairs | incomplete pairs | delta |
|---|---|---|---|---|
| candidate / constrained | state_dependent − all | 300 | 0 | +0.000 |
| candidate / unconstrained | state_dependent − all | 300 | 0 | +0.000 |
| candidate / all | constrained − unconstrained | 300 | 0 | +0.000 |
| candidate / state_dependent | constrained − unconstrained | 300 | 0 | +0.000 |
| reference / constrained | state_dependent − all | 300 | 0 | -0.070 |
| reference / unconstrained | state_dependent − all | 300 | 0 | -0.043 |
| reference / all | constrained − unconstrained | 300 | 0 | +0.047 |
| reference / state_dependent | constrained − unconstrained | 300 | 0 | +0.020 |
| all / constrained | candidate − reference | 300 | 0 | -0.420 |
| all / unconstrained | candidate − reference | 300 | 0 | -0.373 |
| state_dependent / constrained | candidate − reference | 300 | 0 | -0.350 |
| state_dependent / unconstrained | candidate − reference | 300 | 0 | -0.330 |
