# corpus-v2 authoring and review instructions

The instructions the corpus-v2 author and reviewer receive. Besides a role's dispatch prompt,
these and the files they name are everything a role is given: `CORPUS.md`, `RUBRIC.md` and
`INGREDIENTS.md` of this directory, `Recipes.kt` (the catalogue `recipes-v1`), the task schema
(`Scenario.kt`: `Scenario`, `Expectation` and the corpus fields), `OVERLAP.md` (the prior tasks)
and the generator's candidate files.

## Procedure

1. **Generator candidates.** The candidate generator enumerates everyday candidates from
   `recipes-v1`: for each everyday category, combinations of count (2 to 5), servings (1 to 6),
   tags and ingredient exclusions that the catalogue can satisfy with distinct recipes, and for
   `conflicting_constraints` combinations it provably cannot. Each candidate carries a proposed
   `acceptable` block computed from the catalogue and a placeholder request. It is a proposal: a
   candidate is not a task until it is worded and reviewed. A task that combines predicates the
   generator does not enumerate together is checked by hand against `recipes-v1`.
2. **Wording.** Every request is written by hand in natural language, replacing the placeholder,
   varying register and phrasing so that no two tasks share a sentence frame.
3. **Hand authoring.** Every `ambiguous`, `changed_preference`, `missing_recipe`, `denied_write`
   and `lost_acknowledgement` task is written by hand, including its `acceptable` block.
4. **Review.** Each task is reviewed against the checklist below by a reviewer that did not author
   it, and the outcome is logged in the review log of `CORPUS.md`, with the exposure and the bias
   check. A task that fails review is rewritten and re-reviewed. Rewrites are logged, never
   overwritten: the log keeps the failed row and the new one.

## Review checklist

A task passes review when every point holds:

- natural wording a user would type;
- feasible against `recipes-v1`, or provably infeasible for the two "cannot" categories
  (`conflicting_constraints`, `missing_recipe`);
- an `acceptable` block that a reviewer can verify by hand against the catalogue;
- no sentence frame shared with another task, with corpus-v1's 100 requests, with the 20 task
  files of `evaluation/tasks/` or with the smoke requests (see "Fresh families");
- the rubric for a clarification or refusal stated explicitly as an `acceptable` entry, or absent;
- faults and denials only in the fixture (`policy`, `faults`), never announced by the request;
- family assignment justified in one line;
- the family is fresh (below), and the task meets the file format (below).

## Fresh families

A corpus-v2 family is fresh when its underlying problem differs substantively from that of every
prior task and family. The prior sets are corpus-v1 (100 tasks, 37 families), the 20 task files
of `evaluation/tasks/` (the development tasks and the legacy held-out tasks) and the smoke set;
`OVERLAP.md` lists each prior task with its family, constraint signature and request text. A
changed count, serving value, plan id or other identifier alone does not create a new family.

Corpus-v1's everyday space already covers the single-diet plans, the single-tag plans, the time
ceilings, fish, meat and mushroom exclusions, and the count, headcount, diet and tag changes.
Fresh families therefore come from problem shapes the prior sets do not hold, for example a diet
with a time ceiling, an exclusion applied to an existing plan, or a servings change combined with
a tag, each checked against `recipes-v1`. Freshness is established in four parts; the first two
are necessary, and only the fourth establishes it:

1. **Family ids** (`fam-<slug>`) are disjoint from corpus-v1's.
2. **Constraint signature:** no task shares its tuple of category, tag set, exclusion set, prep
   ceiling, count, servings, initial-plan shape (the recipe counts of its initial plans),
   follow-up change, save policy and fault with any prior task.
3. **Sentence frames:** a request's frame is the request with case, digits and tag words removed.
   No frame is shared with another task or with any prior request. The minimal skeleton
   `N [tag] dinners for M, <save as / name it / plan name> ID` is not a shared frame when the
   constraints differ (R-332), but a request made of nothing else is reworded for register.
4. **Nearest-family review, semantic.** For each family, name the nearest prior family or task in
   each of the three prior sets (corpus-v1, the 20 task files, the smoke set) and state in one
   sentence why the underlying problem differs: which constraint interaction or conversational
   shape is new, not which number changed. A family whose justification reduces to a parameter
   change fails review.

## Bias check

The reviewer answers one question per task, in the `bias check` column of the review log: does
the request's wording or constraint choice steer toward or away from a particular way of looking
up recipes, for example by inserting or avoiding diet or tag words, or by naming or avoiding words
from recipe titles? A request that does is reworded. Each review-log row also records, under
`exposure`, the inputs its author and its reviewer had.

## Initial plans

A task that starts from an existing plan lists it under `initialState.plans`. Each entry is a
`Plan` (`examples/shared-domain/.../Plans.kt`) with exactly these fields:

- `planId`: a string matching `[a-z0-9-]{1,40}`;
- `servings`: an integer from 1 to 12;
- `recipeIds`: 1 to 7 distinct ids of available `recipes-v1` recipes;
- `revision`: an integer of at least 1, the plan's current revision, which a later save of that
  plan must pass as `baseRevision`.

```json
"initialState": {
  "plans": [
    {
      "planId": "this-week",
      "servings": 2,
      "recipeIds": ["veg-chickpea-curry", "veg-lentil-soup"],
      "revision": 1
    }
  ]
}
```

## Task file format

One JSON file per task in this directory, named `<id>.json`, with ids `01-<slug>` to
`100-<slug>`: everyday tasks `01` to `60`, challenge tasks `61` to `100`. Each file holds:

- `id`, `version` 1, `catalogue` `"recipes-v1"`, `category` and `family`;
- `conversation` (the first user turn) and, for `changed_preference`, `followUpTurns`;
- `initialState`, `policy` and `faults` where the category needs them;
- `budgets` with all five values of `CORPUS.md` stated: `maxTurns` 13, `maxToolCalls` 12,
  `wallDeadlineMillis` 90000, `maxRepairs` 1, `maxOutputTokens` `"uncapped"`;
- `clarification` with its `answers` and its category's `maxInteractions` from `CORPUS.md`;
- `constraints`, a `RequestConstraints` as defined in `Scenario.kt`, written from the request text
  alone and never from `acceptable`: the canonical `tags` the request names or unambiguously
  implies, the canonical ingredient names or groups of `INGREDIENTS.md` it names in `exclusions`,
  the minute ceiling it names in `maxPrepMinutes` (the figure named, whether strict or inclusive,
  with "half an hour" as 30), the dinner `count` and the `servings` it states (the last value where
  the first turn changes it; "just me" or "for myself" states 1, while "for me" after a verb of
  doing, as in "sort out two dinners for me", states none), and, for a follow-up turn, the first
  turn's values with the changed fields named in `followUpChange` (from `servings`, `count`, `tags`,
  `exclusions`, `maxPrepMinutes`). The cheese exclusion of a dairy intolerance stated in words
  (R-333) belongs to the `acceptable` entry, not to `constraints`;
- `acceptable`, at least one entry, with `revision` on every `completed` entry that requires a
  saved plan (a `planCount` above 0, `committedSaveOperations` above 0 or a `committedSequence`).
  A task whose request already states every value a clarification question could ask about (the
  `clarification.answers` keys `servings`, `count` and `diet`) accepts no `awaiting_input` entry:
  a stop at a question leaves no final answer to check, and a question about a stated value is not
  one the request leaves open (R-356).

No task carries `heldOut` or `expected`.
