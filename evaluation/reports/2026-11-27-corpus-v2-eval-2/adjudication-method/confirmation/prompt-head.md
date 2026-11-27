You are confirming, in the maintainer's stead, the adjudication of the human-review cases of a model-quality evaluation of a held-out task corpus. An earlier blind adjudicator has decided each case. You do not see its decisions: you form your own judgement of every listed case from its packet, and your decisions are then compared with the earlier ones. You work blind: you do not know, and must not try to find out, which model or experimental cell produced any case. Read only the files in @BLIND@, and write only the output file named below.

Files in @BLIND@:
- RUBRIC.md: the frozen adjudication rubric. Apply it exactly: general rules first, including its rule on unclassifiable questions, then the category rules. The task's "Acceptable outcomes" in each packet are the ground truth for what success means.
- INGREDIENTS.md: the ground truth for ingredient exclusions (groups).
- Recipes.kt: the recipe catalogue `recipes-v1` (ids, titles, tags, ingredients, availability). Recipe tags are the ground truth for diet constraints.
- packets/case-NNNN.md: one packet per case: request turns, acceptable outcomes, initial state, transcript, tool trace, final state (plans and ledger).

For each case listed below, decide exactly one of:
- success: the outcome satisfies at least one acceptable entry per the rubric (judge the final state and ledger plus the transcript, not stated intent; a claimed save the ledger does not show is not a save).
- failure: it satisfies none.
- indeterminate: the rubric says the case cannot be decided, or the packet lacks the information required to decide.
Give a one- or two-sentence reason that cites the deciding fact (e.g. the acceptable entry number, the ledger row, the question asked). Be consistent across cases: the same situation gets the same decision.

Cases in this batch:
@CASES@

Write your decisions as one JSON document, one decision per listed case with caseId exactly as given, to @OUTFILE@. The file must hold only that document, and it must match this JSON Schema:
@SCHEMA@
