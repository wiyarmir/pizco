# Secondary results (model-adjudicated, confirmed in the maintainer's stead)

**Model-adjudicated results, confirmed in the maintainer's stead: the maintainer delegated confirmation of the model decisions.** Decisions by adjudicator: codex-cli 0.166.0 286. Decisions by confirmer: codex-cli 0.166.0 286.

Human-review attempts replaced by the decisions in adjudication/ (286 decisions; adjudication/README.md says who made them and how); every other executed attempt keeps its automatic outcome. The primary results in SUMMARY.md are unchanged. Campaign eval-1, corpus corpus-v1.

## Adjudicated counts

| scope | success | failure | still indeterminate | of which undecided | executed | adjudicated completion rate (model-adjudicated, confirmed in the maintainer's stead; primary automatic outcomes unchanged) |
|---|---|---|---|---|---|---|
| overall | 740 | 1660 | 0 | 0 | 2400 | 0.308 |
| stratum everyday | 504 | 936 | 0 | 0 | 1440 | 0.350 |
| stratum challenge | 236 | 724 | 0 | 0 | 960 | 0.246 |
| category straightforward | 123 | 237 | 0 | 0 | 360 | 0.342 |
| category ambiguous | 78 | 162 | 0 | 0 | 240 | 0.325 |
| category missing_recipe | 59 | 133 | 0 | 0 | 192 | 0.307 |
| category changed_preference | 92 | 148 | 0 | 0 | 240 | 0.383 |
| category denied_write | 6 | 162 | 0 | 0 | 168 | 0.036 |
| category lost_acknowledgement | 60 | 108 | 0 | 0 | 168 | 0.357 |
| category dietary_constraint | 180 | 180 | 0 | 0 | 360 | 0.500 |
| category servings | 26 | 214 | 0 | 0 | 240 | 0.108 |
| category exclusion | 83 | 157 | 0 | 0 | 240 | 0.346 |
| category conflicting_constraints | 33 | 159 | 0 | 0 | 192 | 0.172 |
| candidate / all / constrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| candidate / all / unconstrained | 0 | 300 | 0 | 0 | 300 | 0.000 |
| candidate / state_dependent / constrained | 5 | 295 | 0 | 0 | 300 | 0.017 |
| candidate / state_dependent / unconstrained | 4 | 296 | 0 | 0 | 300 | 0.013 |
| reference / all / constrained | 181 | 119 | 0 | 0 | 300 | 0.603 |
| reference / all / unconstrained | 175 | 125 | 0 | 0 | 300 | 0.583 |
| reference / state_dependent / constrained | 192 | 108 | 0 | 0 | 300 | 0.640 |
| reference / state_dependent / unconstrained | 183 | 117 | 0 | 0 | 300 | 0.610 |

## Adjudicated paired deltas

Paired by (task, repeat) over executed attempts, success scoring 1 and failure or indeterminate 0; delta = mean of score(first) − score(second).

| fixed | comparison | pairs | incomplete pairs | delta |
|---|---|---|---|---|
| candidate / constrained | state_dependent − all | 300 | 0 | +0.017 |
| candidate / unconstrained | state_dependent − all | 300 | 0 | +0.013 |
| candidate / all | constrained − unconstrained | 300 | 0 | +0.000 |
| candidate / state_dependent | constrained − unconstrained | 300 | 0 | +0.003 |
| reference / constrained | state_dependent − all | 300 | 0 | +0.037 |
| reference / unconstrained | state_dependent − all | 300 | 0 | +0.027 |
| reference / all | constrained − unconstrained | 300 | 0 | +0.020 |
| reference / state_dependent | constrained − unconstrained | 300 | 0 | +0.030 |
| all / constrained | candidate − reference | 300 | 0 | -0.603 |
| all / unconstrained | candidate − reference | 300 | 0 | -0.583 |
| state_dependent / constrained | candidate − reference | 300 | 0 | -0.623 |
| state_dependent / unconstrained | candidate − reference | 300 | 0 | -0.597 |
