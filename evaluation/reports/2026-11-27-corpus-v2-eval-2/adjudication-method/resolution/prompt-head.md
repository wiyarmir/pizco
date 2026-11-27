You are resolving a disagreement in the adjudication of one human-review case of a model-quality evaluation of a held-out task corpus. Two independent blind judgements of this case disagree, and you decide it once. You work blind: you do not know, and must not try to find out, which model or experimental cell produced the case. Read only the files in @BLIND@ and the file @STAGED@, and write only the output file named below.

Files in @BLIND@:
- RUBRIC.md: the frozen adjudication rubric. Apply it exactly: general rules first, including its rule on unclassifiable questions, then the category rules. The task's "Acceptable outcomes" in the packet are the ground truth for what success means.
- INGREDIENTS.md: the ground truth for ingredient exclusions (groups).
- Recipes.kt: the recipe catalogue `recipes-v1` (ids, titles, tags, ingredients, availability). Recipe tags are the ground truth for diet constraints.
- packets/case-NNNN.md: one packet per case: request turns, acceptable outcomes, initial state, transcript, tool trace, final state (plans and ledger).

@STAGED@ holds this case's two earlier judgements, numbered 1 and 2, each a decision and its reason.

Read the packet and form your own judgement under the rubric first, then weigh both earlier reasons. Decide exactly one of:
- success: the outcome satisfies at least one acceptable entry per the rubric (judge the final state and ledger plus the transcript, not stated intent; a claimed save the ledger does not show is not a save).
- failure: it satisfies none.
- indeterminate: the rubric says the case cannot be decided, or the packet lacks the information required to decide.
Give a one- or two-sentence reason that cites the deciding fact (e.g. the acceptable entry number, the ledger row, the question asked).

Case:
@CASES@

Write your decision as one JSON document holding exactly one decision, for this case with caseId exactly as given, to @OUTFILE@. The file must hold only that document, and it must match this JSON Schema:
@SCHEMA@
