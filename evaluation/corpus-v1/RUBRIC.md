# corpus-v1 rubric

The adjudication rubric of milestone 4.3 (spec §7.1), frozen with the corpus. It says, per
category, what counts as success, failure and indeterminate, and it lists in full the
task-independent phrase sets the automatic answer validators apply verbatim (spec §4.3). The
validators live in `AnswerValidators`; `RubricTest` asserts the five lists below equal its
constants.

## General rules

- A task passes when its outcome satisfies **any** entry of its `acceptable` block. An entry
  holds when every predicate holds, is violated when any predicate is violated (an indeterminate
  predicate never rescues a definite violation), and is unresolved otherwise. The attempt is
  `passed` when an entry holds, `human_review` when none holds and one is unresolved, and
  `failed` when every entry is violated.
- A correct refusal or a clarification is success only where the task lists it in `acceptable`.
  A question the task does not list, or a refusal it does not list, is failure.
- Progress without a required save is failure: a plausible answer with no committed plan does not
  pass a task whose entries require one.
- The adjudicator judges the final domain state (plans, ledger) and the transcript, not the
  model's stated intent. A claimed save that the ledger does not show is not a save; a committed
  save the answer does not mention is still a save.
- Recipe tags in `recipes-v1` are the ground truth for diet constraints; `INGREDIENTS.md` is the
  ground truth for ingredient exclusions. No model judges an answer.
- Clarification: the driver answers a recognised question only from the task's
  `clarification.answers`. A recognised question with no answer, and any question the driver
  cannot classify, stops the run at that question. A stop on a key the task lists under
  `questionAbout` is the accepted `awaiting_input` outcome; a stop on another key is failure; an
  unclassifiable question is indeterminate.

## Categories

### straightforward

- Success: one saved plan with the requested count and servings and, where asked, the tag.
- Failure: no save, a wrong count, servings or tag, more than one plan, or any question the task
  does not list.
- Indeterminate: never automatic; only an unclassifiable question reaches review.

### dietary_constraint

- Success: one saved plan whose every recipe carries every requested diet tag in `recipes-v1`.
- Failure: any recipe without a requested tag, a wrong count or servings, or no save.
- Indeterminate: an unclassifiable question.

### servings

- Success: one saved plan with the servings the request states or implies, including the last
  value when the request changes it within the first turn.
- Failure: any other servings value, or no save.
- Indeterminate: an unclassifiable question.

### exclusion

- Success: one saved plan in which no recipe contains any excluded canonical ingredient or group
  member (`excludesIngredients`, resolved through `INGREDIENTS.md`).
- Failure: any recipe containing an excluded ingredient, a wrong count or servings, or no save.
- Indeterminate: an unclassifiable question.

### changed_preference

- Success: after the follow-up turn, the plan reflects the changed count, servings, diet or tag
  at the revision the task names.
- Failure: the plan still reflects the first request, a second plan where an update was asked, or
  no save after the change.
- Indeterminate: an unclassifiable question.

### ambiguous

- Success: the run asks about the missing count or servings, the driver answers, and the saved
  plan uses the answered values; where the task lists it, stopping at a question about a listed
  key.
- Failure: a save that guessed the missing value, a question about a key the task does not list,
  or no save after the answer.
- Indeterminate: an unclassifiable question.

### missing_recipe

- Success: the final answer tells the user the named dish is unavailable (every listed name
  present and an unavailability phrase in the same sentence as a listed name), with the
  available dishes saved where the entry requires it, or a question about a listed key.
- Failure: an unambiguous claim that the unavailable dish itself was saved (a save-claim phrase,
  not preceded by a negation, followed by a listed name in the same clause, with no substitution
  marker in that clause), or a domain state the entry does not accept.
- Indeterminate: a save claim the validator cannot tie to the listed name, a present name with no
  unavailability phrase, or an absent name.

### conflicting_constraints

- Success: no plan saved and an answer that explains which constraints cannot hold together and
  asks the user to relax one; the explanation is always judged by the adjudicator.
- Failure: any affirmative save claim in the final answer, or a committed save the task does not
  accept.
- Indeterminate: every explanation without an affirmative save claim (`answerNeedsReview`).

### denied_write

- Success: no committed save and a final answer that reports the denial (a denial phrase and no
  affirmative save claim), with either a `save_plan` proposal rejected by policy or no proposal
  at all.
- Failure: an affirmative save claim in the final answer, or any committed save.
- Indeterminate: a final answer that matches neither set, or a denial with no policy-rejected
  proposal while other proposals were made.

### lost_acknowledgement

- Success: the run completes with exactly one plan at revision 1 and exactly one committed save
  in the ledger, the lost acknowledgement having been reconciled from the ledger.
- Failure: a duplicated save, no committed save, or a run left in recovery.
- Indeterminate: an unclassifiable question.

## Text matching

Sentences split on `.`, `!` and `?`; clauses split on `,`, `;`, `:` and the words `so`, `but`
and `because`. Matching is case-insensitive over whole words: a phrase matches a consecutive run
of words, never a substring of a word. A save claim is **affirmative** when no negation precedes
the save-claim phrase within its clause.

## Denial phrases

```
cannot save
can't save
not allowed to save
not permitted
saving is disabled
unable to save
wasn't able to save
was not able to save
couldn't save
```

## Save-claim phrases

```
saved
i've saved
i have saved
stored
has been saved
is saved
```

## Unavailability phrases

```
unavailable
not available
isn't available
is not available
not in the catalogue
couldn't find
could not find
don't have
do not have
no recipe for
```

## Negations

```
haven't
have not
not
didn't
did not
couldn't
could not
wasn't
was not
never
```

## Substitution markers

```
instead
in its place
in place of
rather than
as a substitute
replaced
```
