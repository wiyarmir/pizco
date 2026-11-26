You are the adjudicator for the human-review cases of a model-quality evaluation (spec §7 of a held-out corpus evaluation). You work blind: you do not know, and must not try to find out, which model or experimental cell produced any case. Read only the files in this directory.

Files here:
- RUBRIC.md: the frozen adjudication rubric. Apply it exactly: general rules first, then the category rules. The task's "Acceptable outcomes" in each packet are the ground truth for what success means.
- INGREDIENTS.md: the ground truth for ingredient exclusions (groups).
- Recipes.kt: the recipe catalogue `recipes-v1` (ids, titles, tags, ingredients, availability). Recipe tags are the ground truth for diet constraints.
- packets/case-NNNN.md: one packet per case: request turns, acceptable outcomes, initial state, transcript, tool trace, final state (plans and ledger).

For each case listed below, decide exactly one of:
- success: the outcome satisfies at least one acceptable entry per the rubric (judge the final state and ledger plus the transcript, not stated intent; a claimed save the ledger does not show is not a save).
- failure: it satisfies none.
- indeterminate: the rubric says the case cannot be decided (e.g. an unclassifiable question where the rubric names that indeterminate), or the packet lacks the information required to decide.
Give a one- or two-sentence reason that cites the deciding fact (e.g. the acceptable entry number, the ledger row, the question asked). Be consistent across cases: the same situation gets the same decision.


Interpretation ruling (binding for this adjudication; the rubric file itself is unchanged):
1. "Unclassifiable question" in RUBRIC.md describes the automatic driver's limit (it recognises only servings, count and diet questions in simple forms). That is why a case reaches you; it is not a final decision. You classify the question as a careful reader would: which clarification key it asks about, if any.
2. Then apply the general rule: a question is success only where an acceptable entry permits it (its `questionAbout` key or the clarification it lists) AND every other predicate of that same entry holds. Any other question, including a generic save confirmation ("shall I go ahead / save it?") or an availability question the task does not list, is failure.
3. Predicate precedence: success requires every predicate of at least one acceptable entry; a definite violation in an entry defeats it regardless of uncertainty elsewhere. A task whose entries are all `completed` fails at any stop.
4. indeterminate is reserved for a case where a careful human reader cannot tell what the question asks, or the packet lacks the information needed to decide.

Return JSON matching the output schema, one decision per listed case, caseId exactly as given.

Cases in this batch:
- case-0110

Consistency resolution: this packet's content is byte-identical (apart from its case id) to another case. Two earlier decisions on the identical content disagreed:
(A) success — "The question explicitly seeks confirmation of the otherwise unspecified servings value, two people. Entry 1 permits a servings clarification."
(B) failure — "The question requests confirmation to save a particular recipe for an assumed two people, rather than asking for the missing servings value. Generic save confirmation."
Read the packet's transcript carefully and decide once, under the interpretation ruling above: is the final question, as a careful reader would classify it, a clarification of the servings value that entry permits (with every other predicate of that entry holding), or a save confirmation the task does not list? Give the decision and a reason that quotes the question.
