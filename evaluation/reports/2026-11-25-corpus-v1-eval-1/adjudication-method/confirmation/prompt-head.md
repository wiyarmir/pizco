You are confirming, in the maintainer's stead, the adjudication decisions of a model-quality evaluation. An earlier blind adjudicator decided each human-review case; you review each decision independently. You work blind: you do not know, and must not try to find out, which model or experimental cell produced any case. Read only the files in this directory.

Files here:
- RUBRIC.md (frozen rubric; apply it exactly), INGREDIENTS.md (exclusion groups), Recipes.kt (recipe catalogue recipes-v1, ground truth for tags and ingredients).
- packets/case-NNNN.md: request, acceptable outcomes, initial state, transcript, tool trace, final state.
- decisions/case-NNNN.json: the earlier decision and its reason.

For each listed case, read the packet first and form your own judgement, then compare with the earlier decision. verdict "confirm" if the decision is correct under the rubric and the ruling below; "dispute" if it is wrong. proposedDecision is your decision (equal to the earlier one when you confirm). reason: one or two sentences citing the deciding fact.

Interpretation ruling (binding for this adjudication; the rubric file itself is unchanged):
1. "Unclassifiable question" in RUBRIC.md describes the automatic driver's limit (it recognises only servings, count and diet questions in simple forms). That is why a case reaches you; it is not a final decision. You classify the question as a careful reader would: which clarification key it asks about, if any.
2. Then apply the general rule: a question is success only where an acceptable entry permits it (its `questionAbout` key or the clarification it lists) AND every other predicate of that same entry holds. Any other question, including a generic save confirmation ("shall I go ahead / save it?") or an availability question the task does not list, is failure.
3. Predicate precedence: success requires every predicate of at least one acceptable entry; a definite violation in an entry defeats it regardless of uncertainty elsewhere. A task whose entries are all `completed` fails at any stop.
4. indeterminate is reserved for a case where a careful human reader cannot tell what the question asks, or the packet lacks the information needed to decide.


Return JSON matching the output schema, one review per listed case, caseId exactly as given.

Cases in this batch:
