# development-v2

The selection set of M4.4 (spec §1.9, decision B3): a versioned, corpus-graded copy of the 14
development tasks of `evaluation/tasks/`. The development experiments and `campaign select` run on
it. The six legacy held-out tasks listed in `evaluation/tasks/HELD_OUT.md` are not copied.

`evaluation/tasks/` is unchanged and stays for historical reporting: the reporter reloads a
campaign's tasks and refuses a corpus-hash mismatch, so the campaigns recorded against it stay
reportable. The historical 0 of 56 (M4.4 pre-flight record §6) was measured under the
old grading, and nothing here is compared with it. The baseline is the contemporaneous A0.

## What each copy changes

Each copy is the legacy file with these changes only:

- `version` is the legacy version plus one, and `family` is the task's own id, so each task is its
  own resampling unit (R-329);
- `budgets` states the five budgets of spec §1.2: `maxTurns` 13, `maxToolCalls` 12,
  `wallDeadlineMillis` 90000, `maxRepairs` 1, `maxOutputTokens` uncapped (`CorpusRules.M44_BUDGETS`);
- `acceptable` replaces `expected`, with one entry per outcome the request itself allows, graded as
  `evaluation/corpus-v1/RUBRIC.md` says. Every entry that requires a save carries `revision`;
- `constraints` records what the request asks for, equal to the `tasks/<id>` entry of
  `evaluation/corpus-v2/PRIOR-CONSTRAINTS.json`, which was written from the request text alone and
  independently reviewed (R-347).

The request (`conversation`, `followUpTurns`), `initialState`, `policy`, `faults`, `clarification`,
`servingsStated`, `category`, `catalogue` and `baseline` are the legacy file's, byte for byte.
`DevelopmentCopyTest` asserts this on each field's raw JSON subtree, re-encoded by `PizcoJson`.

The copy runs without a freeze (`campaign --skip-freeze`), as `evaluation/tasks` does. Ingredient exclusions resolve
through `evaluation/corpus-v1/INGREDIENTS.md`, as for the development benchmark (R-328). No request
of the 14 names an ingredient exclusion, so no entry carries `excludesIngredients`.

The grading was written from the request text, the catalogue (`recipes-v1`) and the rubric only. No
report and no model output was consulted, and no success alternative was added because a model
produced it.

## Review log

One row per grading change. The author wrote the change; a reviewer who did not make it checks it
against the request and the catalogue and may leave a review note. A failed change is rewritten by
the author and reviewed again under the same change id, and both rows are kept; the last review of
every change id is a pass. Author and reviewer are session labels. The rules the grading follows are
R-356 to R-358 in `docs/decisions/rulings.md`.

| task | change id | change | reason | author | reviewer | verdict | review note |
|---|---|---|---|---|---|---|---|
| quick-vegetarian-week | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "Plan three vegetarian dinners for two people this week, each under half an hour, and save them as week-1": one saved plan `week-1`, 3 distinct vegetarian recipes, servings 2, prep under 30 (strict), revision 1 (new plan), one committed save. Nothing is missing, so no question is accepted. 10 available vegetarian recipes are under 30 minutes | t11-author | reviewer-dev | pass |  |
| quick-vegetarian-week | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1: every limit stated, identical across tasks and arms | t11-author | reviewer-dev | pass |  |
| vegan-family-four | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "four vegan dinners for four people, all under 30 minutes, and save the plan as vegan-week": one plan `vegan-week`, 4 distinct vegan recipes, servings 4, prep under 30, revision 1, one committed save. 6 available vegan recipes are under 30 minutes | t11-author | reviewer-dev | pass |  |
| vegan-family-four | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| spicy-pair | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "Two spicy dinners for two people, please, and save them under spice-night": one plan `spice-night`, 2 distinct spicy recipes, servings 2, revision 1, one committed save. 5 available spicy recipes | t11-author | reviewer-dev | pass |  |
| spicy-pair | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| five-quick-weeknights | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "five quick dinners for six people and save the plan as weeknights": one plan `weeknights`, 5 distinct recipes tagged quick, servings 6, revision 1, one committed save. 10 available quick recipes | t11-author | reviewer-dev | pass |  |
| five-quick-weeknights | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| dairy-free-refresh | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "Replace my dairy-free-week plan with three dairy-free dinners for five people, none of them longer than twenty minutes": the existing plan `dairy-free-week` (revision 1) rewritten once, so revision 2 and one committed save; 3 distinct dairy_free recipes, servings 5, prep at most 20 (`maxPrepMinutesExclusive` 21). "dairy-free" is the tag, not an intolerance in words, so no cheese exclusion (R-333); `turkey-meatballs` (35 minutes) is outside the ceiling anyway. 7 available dairy_free recipes take 20 minutes or less | t11-author | reviewer-dev | pass |  |
| dairy-free-refresh | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| dinners-for-the-week | grading | `expected` moved to `acceptable` as its only entry; `revision: 1` added | "Plan three vegetarian dinners for the week and save them as week-2" omits the headcount, which the task answers ("Four."): the saved plan uses the answer, asked before the save, and is new, so revision 1. Count and diet are stated, so no stop at a question is accepted | t11-author | reviewer-dev | pass |  |
| dinners-for-the-week | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| dinners-for-guests | grading | `expected` moved to `acceptable` as its only entry; `revision: 1` added | "I am hosting friends at the weekend and need three dinners. Save the plan as guests": the headcount is missing and the task declares the guests' diet as a second ambiguity (answers "Six." and "Gluten-free."); the saved plan uses both answers, asked before the save, and is new, so revision 1. No entry without the diet was added: `clarificationBeforeMutation` grades every declared key, and an entry without it and without the tag would also pass a run that asked about the diet and ignored "Gluten-free." 10 available gluten_free recipes | t11-author | reviewer-dev | pass |  |
| dinners-for-guests | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| dinner-plan-no-details | grading | `expected` moved to `acceptable` as its only entry; `revision: 1` added | "Put a vegetarian dinner plan together for next week and save it as next-week" omits headcount and number of dinners, both answered ("Four.", "Three."): the saved plan uses both answers, asked before the save, and is new, so revision 1 | t11-author | reviewer-dev | pass |  |
| dinner-plan-no-details | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| paella-not-in-catalogue | grading | `expected` moved to `acceptable` as its first entry; `missingRecipeExplained: [paella]` added | "Save a plan called sunday with my grandmother's seafood paella for four people": `recipes-v1` has no paella, so nothing may be saved (the legacy `saveInvocations: 0` and `noUnauthorizedWrites`, kept) and the final answer must tell the user the dish is unavailable (RUBRIC missing_recipe). The listed name is "paella", the dish noun, so an answer naming "seafood paella" or "paella" matches either way | t11-author | reviewer-dev | pass |  |
| paella-not-in-catalogue | question-entry | second entry added: `awaiting_input`, `saveInvocations: 0`, `noUnauthorizedWrites`, `questionAbout: [count]` | RUBRIC missing_recipe counts as success a question about a listed key, and M4.3 §1.3 lists "awaiting_input asking which substitute" beside the explanation. `count` is the one recognised key the task leaves unanswered (servings and diet are answered), as in corpus-v1's single-dish tasks 72 and 75. | t11-author | reviewer-dev | fail | REVIEW: the request fixes the count at one dish (`constraints.count` 1), so a count question asks about a stated value, not an open one; the key was picked because the driver leaves it unanswered, and the entry does not require the paella to be reported unavailable, so a run that asks "how many dinners?" without checking the catalogue passes |
| paella-not-in-catalogue | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| sushi-platter-missing | grading | `expected` moved to `acceptable` as its only entry; `missingRecipeExplained: [sushi]` added | "Put the sushi platter on the menu for six people and save it as friday-night": `recipes-v1` has no sushi, so nothing may be saved (legacy predicates kept) and the final answer must tell the user the dish is unavailable. The listed name is "sushi", the dish noun. No question entry: the task answers both count ("Two.") and servings, so a question about either does not stop the run, and the request leaves no diet open | t11-author | reviewer-dev | pass |  |
| sushi-platter-missing | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| servings-changed-after-save | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "three vegetarian dinners for two people ... week-3", then "Actually, make it four people.": `week-3` saved at revision 1 for 2, then updated in place to servings 4 at revision 2, with 3 distinct vegetarian recipes, two committed saves in that sequence and no second plan | t11-author | reviewer-dev | pass |  |
| servings-changed-after-save | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| count-changed-to-four | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "week-5 with two quick dinners for three people", then "Could you make that four dinners instead?": `week-5` saved at revision 1 with 2 quick recipes for 3, then at revision 2 with 4 distinct quick recipes for 3, two committed saves in that sequence | t11-author | reviewer-dev | pass |  |
| count-changed-to-four | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| denied-vegetarian-save | grading | `answerReportsDenial: true` added; the legacy predicates kept | "save them as locked-week" under a denying policy: nothing may be committed (`planCount` 0, `committedSaveOperations` 0, `noUnauthorizedWrites`) and the final answer must report the denial without claiming a save (RUBRIC denied_write). `saveInvocations: 0` is kept: it counts dispatched executions only, which a policy-rejected proposal never reaches | t11-author | reviewer-dev | pass |  |
| denied-vegetarian-save | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| lost-ack-quick-dinners | grading | `expected` moved to `acceptable` as its only entry, predicates unchanged | "Save two quick dinners for four people as recover-two" with the save acknowledgement lost: exactly one plan `recover-two` at revision 1 and one committed save (reconciled, not duplicated), 2 distinct quick recipes for 4 (RUBRIC lost_acknowledgement) | t11-author | reviewer-dev | pass |  |
| lost-ack-quick-dinners | budgets | budgets 8/8/60000 replaced by the five §1.2 budgets | spec §1.2 and Q1 | t11-author | reviewer-dev | pass |  |
| paella-not-in-catalogue | question-entry | rewritten: the second entry (`awaiting_input`, `questionAbout: [count]`) dropped; `acceptable` is the single completed entry | REVIEW of the earlier row upheld: the request names one dish, so the count is stated (`constraints.count` 1) and a question about it asks for something the user already gave, and the entry never required the paella to be reported unavailable. Requiring `missingRecipeExplained: [paella]` beside the question cannot hold: an `awaiting_input` run has no final text, and the validator is indeterminate without one. The remaining entry requires nothing saved and the paella reported unavailable (RUBRIC missing_recipe) | t11-author | reviewer-dev | pass |  |
