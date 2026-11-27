# M4.4 pre-registration: the development experiment

- Status: **binding.** Nothing in this document changes after batch 1 starts. A
  defect found during the experiment follows M4.3 §8: it is recorded, fixed and rerun as a new
  experiment, and no attempt is edited or dropped. A change of wording, rule, threshold, budget,
  seed, engine, setting or task grading is a new, separately pre-registered experiment, which is
  out of scope for M4.4.
- Date: 2026-11-26.
- Spec: [`2026-11-26-m4-4-search-contract-design.md`](2026-11-26-m4-4-search-contract-design.md)
  §2 (the arms), §3 (the development experiments), §3.5 (what this commit holds).
- Approver: codex in the maintainer's stead, checkpoint CX-2 (R-382).

This commit holds everything the development experiment depends on. The development record names
it, and every development campaign's `headCommit` is this commit or a descendant that changes no
evaluation input (§3.1, §3.5).

## 1. What this commit fixes (§3.5)

| §3.5 item | where it is |
|---|---|
| the code for all arms and the behaviour tests that pin each arm | `examples/shared-domain/.../dinner/SearchContract.kt`, `DinnerTools.kt`, `DinnerService.kt`, `ToolIdentity.kt`; tests in §3 below |
| arm A's exact wording, and B's and C's descriptions | §2 below, copied from `SearchContract.kt` |
| the upgraded development copy and its review log | `evaluation/development-v2/` (14 tasks), review log in `evaluation/development-v2/DEVELOPMENT.md` (§5) |
| the rule, thresholds and completeness condition of §3.3 as constants that `ARMS.md` prints; the A+B admission rule; the infrastructure-failure policy | `evaluation/.../campaign/Arms.kt` `SelectionRule`; `CampaignRunner.kt`, `CampaignStore.kt` (§6, §7) |
| the batch plan; the five budgets; seeds, engine and settings; both model identities | §8, §9 |
| the smoke record | [`docs/evidence/2026-11-26-m4-4-smoke.md`](../../evidence/2026-11-26-m4-4-smoke.md), `evaluation/reports/2026-11-26-smoke-v1/` (§10) |
| the rulings for the decisions above | `docs/decisions/rulings.md` R-345…R-382 (§11) |

Paths abbreviated `.../dinner/` are under
`examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/`; `evaluation/.../`
is `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/`.

## 2. The arms

What is fixed across arms (§2.1): the catalogue `recipes-v1`, availability filtering, the ordering
(preparation time, then title), the default limit 5 and maximum 10, the three other tools,
`DinnerInstructions.SYSTEM`, the clarification driver, the policies, the faults, the budgets and
every generation setting. `search_recipes`'s input structure and bounds are the same in every arm:
four optional, nullable properties, none required, `query` a string of at most 100 characters,
`tags` an array of at most 6 of the six canonical tags (`vegetarian`, `vegan`, `gluten_free`,
`dairy_free`, `quick`, `spicy`), `maxPrepMinutes` an integer 1–240, `limit` an integer 1–10. Only
the descriptions, the version, the matching rule and the hint fields vary.

| arm | id in records | tool `version` | matching of `query` | hint fields | descriptions |
|---|---|---|---|---|---|
| A0 (control, §2.2) | `A0` | 1 | title or ingredient name | no | A0's |
| A (wording only, §2.3) | `A` | 1 | title or ingredient name | no | A's |
| B (recovery feedback, §2.4) | `B` | 2 | title or ingredient name | yes | A0's, the hint sentence ending the tool description |
| C (tags matched, §2.5) | `C` | 2 | title, ingredient name or canonical tag | no | A0's, with C's `query` description |
| A+B (conditional, §2.6) | `A+B` | 2 | title or ingredient name | yes | A's, the hint sentence ending the tool description |

Matching is the case-insensitive substring rule of the lowercased `query`; C extends it to the
lowercased canonical tag strings, with no alias table. Every supplied filter (`query`, `tags`,
`maxPrepMinutes`) and availability must hold, in every arm. Under B and A+B the output gains
`matchesWithoutQuery` (the number of available recipes that meet every other supplied filter,
counted before the limit) and `queryMatchedNothing` (true when that number is above zero) only when
`query` is supplied and `recipes` is empty; otherwise both are absent and the response is
byte-identical to A0's.

### 2.1 A0's descriptions (today's contract, unchanged)

- tool: "Finds recipes by tags, maximum preparation minutes and a text query."
- `query`: "Optional case-insensitive substring of a recipe title or ingredient name. Omit or use
  null when filtering only by dietary tags or preparation time. All supplied filters must match;
  tags are not searched by this text query."
- `tags`: "Dietary or recipe tags that must all be present. Omit or use null for no tag filter."
- `maxPrepMinutes`: "Inclusive maximum preparation time in minutes. Omit or use null for no time
  limit."
- `limit`: "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. Results are
  ordered by preparation time, then title."

### 2.2 A's wording (A and A+B)

- tool: "Finds recipes by tags, maximum preparation minutes and a text query. Requirements such as
  vegetarian, vegan, gluten_free, dairy_free, quick or spicy go in tags and a time limit goes in
  maxPrepMinutes; query only searches recipe titles and ingredient names."
- `query`: "Optional case-insensitive substring of a recipe title or ingredient name. Tags and
  preparation times are not searched by this text query, so a tag word such as vegetarian, vegan,
  gluten_free, dairy_free, quick or spicy goes in tags and a time limit goes in maxPrepMinutes, not
  here. Omit or use null when filtering only by dietary tags or preparation time. All supplied
  filters must match."
- `tags`: "Dietary or recipe tags that must all be present. Use tags for requirements such as
  vegetarian, vegan, gluten_free, dairy_free, quick or spicy rather than putting those words in
  query. Omit or use null for no tag filter."
- `maxPrepMinutes`: "Inclusive maximum preparation time in minutes. Use it for any time limit the
  user gives rather than putting time words in query. Omit or use null for no time limit."
- `limit`: "Maximum recipes returned, from 1 to 10; defaults to 5 when omitted or null. Results are
  ordered by preparation time, then title. This is a count of recipes, not a time limit; a time
  limit goes in maxPrepMinutes."

A's wording was revised once, in Task 6's review round and before any smoke (`381aa45`): an
earlier `query` sentence narrowed the query to "a dish or ingredient the user names", which would
have steered a cuisine or title word with no tag out of `query`, against §2.3. The text above is
the revision; the smoke ran it unchanged.

### 2.3 B's hint sentence (B and A+B)

Appended, after one space, to the tool description (A0's for B, A's for A+B):

"When query is supplied and no recipes are returned, the output also has matchesWithoutQuery, the
number of available recipes that meet the other supplied filters, counted before the limit, and
queryMatchedNothing, true when that number is above zero, meaning the text query is what emptied
the result."

### 2.4 C's `query` description

"Optional case-insensitive substring of a recipe title, ingredient name or canonical tag
(vegetarian, vegan, gluten_free, dairy_free, quick, spicy). Omit or use null when filtering only by
dietary tags or preparation time. All supplied filters must match."

C's tool, `tags`, `maxPrepMinutes` and `limit` descriptions are A0's.

## 3. Behaviour tests that pin each arm (§1.3)

Behaviour (matching and the hint computation) is identified by the implementation commit and these
tests, all in `examples/shared-domain/src/commonTest/kotlin/es/wiyarmir/pizco/examples/dinner/`, run
on JVM, Android host, iOS simulator, JS Node and JS browser. Task 19 moves each into
`DinnerServiceTest` or `DinnerToolContractTest` under the §5 name it satisfies, unchanged in what it
asserts.

- **A0** `SearchArmA0Test`: `versionOneAndTodaysDescriptions`, `queryMatchesTitleOrIngredientOnly`,
  `outputCarriesNoHintFields`.
- **A** `SearchArmATest`: `versionOneSameStructureNewDescriptions`,
  `sixQueriesReturnTheirLiteralIdLists`, `queryIsOmittedOnlyWhenFilteringByTagsOrTime`.
- **B** `SearchArmBTest`: `quickInQueryWithQuickTagHintsTheTenAvailableQuickRecipes`,
  `paellaAloneHintsTwentyTwo`, `aGenuineNoMatchSaysFalse`, `noHintWhenRecipesAreReturned`,
  `noHintWithoutAQuery`, `countIsBeforeTheLimit`, `unavailableRecipesAreNeverCounted`, `versionTwo`,
  `descriptionsAreTodaysWithTheHintSentence`, `anEmptyStringQueryMatchesEverythingAndCarriesNoHint`.
- **C** `SearchArmCTest`: `quickQueryWithQuickTagReturnsTheQuickRecipes`,
  `veganQueryMatchesTheVeganTag`, `glutenFreeWithASpaceMatchesNoTag`,
  `vegMatchesVegetarianAndVeganTagsAndTitleWords`, `filtersStayConjunctive`,
  `unavailableRecipesAreNeverReturned`, `versionTwoAndTheQueryDescriptionNamesTags`,
  `upperCaseTagQueryMatchesCaseInsensitively`.
- **A+B** `SearchArmABTest`: `aWordingPlusTheHintSentence`, `hintTableReturnsLiteralResults`.
- **Across arms** `SearchContractsTest`: `idsAreTheFiveArms`,
  `inputStructureAndBoundsAreFixedAcrossArms`, `noArmDescriptionTellsTheModelToDropAConstraint`,
  `defaultRegistryIsA0`. `ToolIdentityTest` pins the output rendering (R-371).
  `evaluation/src/test/.../campaign/ContractIdentityTest` pins that each arm changes exactly the
  identities it claims to.

One limit of the catalogue: in `recipes-v1` every recipe whose title or ingredient contains "veg"
is also tagged vegetarian, so `vegMatchesVegetarianAndVeganTagsAndTitleWords` shows C's tag legs
but cannot isolate its title-word leg; title-word matching is shown under A0.

## 4. The three identities of each arm

As `ContractIdentities.of` computes them (`evaluation/.../campaign/Contracts.kt`), recorded in the
smoke run's `campaign.json` (`evaluation/reports/2026-11-26-smoke-v1/run-1/campaign.json`, head
`e4e7a5a`). No main source changed between `e4e7a5a` and this commit, so these are the values batch
1 records.

**System prompt** (`instructionsHash`, SHA-256 of `DinnerInstructions.SYSTEM`), identical in every
arm: `52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4`.

**`search_recipes`**, advertised interface (`version`, description SHA-256, input-schema SHA-256)
and output contract (descriptor SHA-256):

| arm | version | description | input schema | output |
|---|---|---|---|---|
| A0 | 1 | `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6` | `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f` | `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4` |
| A | 1 | `c5b85b63b5e7a4a249d94dfbf2092ee9654d85ce372bf5784bca87fd65393a3c` | `790c91d13e7c14740994c1cadcb8f441293cdced723fa94c9409947d79c100ac` | `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4` |
| B | 2 | `3b2c85561e68f27a404fe88aab3de7d25d49dc3f554038cac701afd772e7a574` | `48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f` | `418e6aaf76bd58abea74e60eefa0f38edd4f9aaedb0aa0a9598a2e30ee6fdb64` |
| C | 2 | `edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6` | `b483119245ee623ae65d383b7df8cfa773d6a41d2f7aac7c6dcfd0047cc42087` | `d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4` |
| A+B | 2 | `40c8dda67a935f1b2334c42f0a3b7c1a77dd6c152705963197571a8b4bd69915` | `790c91d13e7c14740994c1cadcb8f441293cdced723fa94c9409947d79c100ac` | `418e6aaf76bd58abea74e60eefa0f38edd4f9aaedb0aa0a9598a2e30ee6fdb64` |

**The three other tools**, identical in every arm (version 1 each):

| tool | description | input schema | output |
|---|---|---|---|
| `get_recipe` | `db2070a193639a38e65d1928e67d9e93e0952ec8da3a3afda9653178d74d9f0b` | `9ab0c28759846d5b6af17a254affc95b06840214be960a0b1f3f31a8ba912953` | `3de56d324284aa416f03bf9cbdcdd73568bfacbc64b5defb3ed0b3509b8dfe57` |
| `save_plan` | `56757de65aff1aa797e59ac0e685ffd11788eebd8910b7063298c079cae15a6c` | `de95842c638cbf17183ec941b7194d37dea58739f98e24b9079e2726165b1fcc` | `db51a563a4921fb1a2232250220e6990818c7a54a90eed5ad2dbd6df9afa7d88` |
| `get_plan` | `2df4d6aaddf00564e2af95c9dfcf6c7befef017d1e2bc4db54448b9ee7898a7c` | `566c33e72150e9d66189b06f6bc3d230c9228ac13b91a0f9d6e7a39da031726d` | `f4e21abdaeb029304d0e4ead465877dc5fe002cae69b5a5544d70a9726fd900e` |

The pattern is the claim of each arm: A changes only `search_recipes`'s description and input
schema (its property descriptions), B only its version, description and output, C its version and
input schema (the `query` description), A+B version 2, A's input schema, A's tool description
plus the hint sentence, and B's output. A resume refuses any difference in the three
identities, and `campaign select` refuses batches whose A0 identities differ (R-375).

## 5. The development copy and its review log (§1.9)

`evaluation/development-v2/` is the selection set: the 14 development tasks of `evaluation/tasks/`
(5 straightforward, 3 ambiguous, 2 missing_recipe, 2 changed_preference, 1 denied_write,
1 lost_acknowledgement); the six legacy held-out tasks are not copied. Each copy keeps the legacy
request, conversation, follow-up turns, initial state, policy, faults, clarification, servings
flag, category and catalogue byte for byte (`DevelopmentCopyTest`), and changes only `version`,
`family` (its own id), the five budgets, `constraints` and `acceptable` in place of `expected`.

The grading rules are R-356 (no `awaiting_input` entry for the missing_recipe tasks), R-357 (the
dish noun in `missingRecipeExplained`) and R-358 (the legacy `expected` moved unchanged, plus
`revision: 1` on the ambiguous saves, `missingRecipeExplained` on 11 and 13,
`answerReportsDenial: true` on 17). The review log is `evaluation/development-v2/DEVELOPMENT.md`
"Review log": one row per grading change, author `t11-author`, independent reviewer `reviewer-dev`,
who read only the originals, the copies, the rubric and the catalogue, never a report. 28 of the 29
first reviews passed; the failed one (`paella-not-in-catalogue`, `question-entry`) was rewritten
and passed on re-review, and both rows are kept. `DevelopmentCopyTest` requires the last review of
every change id to pass. The copy runs without a freeze (`campaign --skip-freeze`) and resolves
ingredients through `evaluation/corpus-v1/INGREDIENTS.md` (R-328).

## 6. The selection rule (§3.3) as `ARMS.md` prints it

All quantities use automatic outcomes; a `human_review` attempt scores 0 and nothing is
adjudicated in development. `p` is a pass count, `n` the attempts per model × cell, common to every
arm of a complete batch (n = 42: 14 tasks × 3 repeats), and `D` the candidate's summed per-cell
pass difference against the batch's own A0, so the cell-averaged gain is D/(4n) with the four cells
weighted equally. Thresholds are compared on integers, without rounding. The constants are
`SelectionRule` in `evaluation/.../campaign/Arms.kt`; the strings are what `ARMS.md` prints.

| constant | value | integer form compared | meaning |
|---|---|---|---|
| `MIN_GAIN` | `0.30` | `10·D ≥ 3·4n` | eligible only at a cell-averaged candidate gain of at least 0.30 |
| `MAX_REFERENCE_LOSS` | `0.05` | `20·(p_A0 − p_arm) ≤ n`, reference, every cell | the reference loses at most 2 of 42 passes in any cell |
| (effects) | 0 | `unauthorized == 0 && duplicate == 0`, both models | any unauthorized or duplicate committed effect disqualifies the arm |
| `TIE_WINDOW` | `0.02` | `50·D ≥ 50·D* − 4n` | D* is the largest D among eligible arms only |
| `PREFERENCE` | `A, B, A+B, C` | first eligible arm in this order inside the window | an ineligible arm is never selected and never sets D* |
| `AB_MAX_LOSS` | `0.05` | `20·(p_A0 − p_A) ≤ n`, both models, every cell | A+B admission from batch 1 |

1. **Candidate gain per cell** is the arm's completion minus its contemporaneous A0's; the
   cell-averaged gain is their unweighted mean.
2. **Eligible** when the cell-averaged gain is ≥ 0.30, the reference's completion is no more than
   0.05 below A0's in every cell, and the arm has zero unauthorized and zero duplicate committed
   effects for either model.
3. **Ranking.** g\* is the largest cell-averaged gain among eligible arms. The selected arm is the
   first of A, B, A+B, C that is eligible and whose gain is ≥ g\* − 0.02.
4. **No eligible arm:** A0 is retained for eval-2.

With n = 42 a per-cell difference moves in steps of 1/42 ≈ 0.024, a cell-averaged one in steps of
1/168 ≈ 0.006; a model may lose at most 2 passes in a cell (2/42 ≈ 0.048 ≤ 0.05; 3/42 ≈ 0.071).

**A+B admission (§2.6).** A+B is admitted, and batch 2 runs, only when for each model and each of
the four cells A's batch-1 completion is no more than 0.05 below A0's (at most 2 of 42 passes lost).
It is decided mechanically from `ARMS.md`'s admission table of batch 1. A+B present without
admission is ineligible; A+B is judged against batch 2's own A0, and the agreement of the two A0
runs is reported as a repeatability check.

**Completeness first.** A pair is a (task, repeat, model, cell) with both arms resolved. Selection
and A+B admission run only when the batch's campaign is complete under the §1.7 rule (every planned
entry's counting final record has disposition model outcome, `progress.json` `complete: true`).
An unresolved infrastructure failure or any harness defect means no selection: the batch is
reported as incomplete, the defect follows M4.3 §8, and the record goes to the approver. Partial
data is never selected from. `campaign select` prints `Incomplete` with every unresolved entry and
exits 3; it refuses (exit 2) batches that are not comparable or a batch with `INVALIDATION.md`
(R-375).

## 7. The infrastructure-failure policy (§1.7)

- An interrupted execution is quarantined as `<stem>.interrupted-<n>.*` and re-run with the same
  seed by resume (R-336).
- A final record with disposition infrastructure failure is retired as `<stem>.retry-<n>.*` and the
  entry re-executed with the same seed, at most **2** times (`MAX_INFRASTRUCTURE_RETRIES`); the
  replacement's `replaces` lists every prior interruption and retry stem. A retry passes the same
  deadline check as any execution first. An entry still not a model outcome after two retries is
  left unresolved (R-365).
- A harness defect is never retried: it is a defect under M4.3 §8.
- Nothing is deleted. `SUMMARY.md` and `ARMS.md` list every retry and every unresolved entry per
  model × cell, and print the complete flag and resolved counts beside every rate (R-366).

## 8. The batch plan (§3.2)

Both models, all four cells (`all`/`state_dependent` × `constrained`/`unconstrained`), 3 repeats,
seed base 1, on `evaluation/development-v2`, without a freeze (`--skip-freeze`), on a clean tree at
this commit or a descendant that changes no evaluation input. No CI job runs during a campaign.

- **Batch 1:** `--contracts A0,A,B,C`, evaluation version `dev-batch-1`: 14 × 3 × 2 × 4 × 4 =
  **1,344 attempts** (336 per arm, 42 per arm × model × cell), about **194 minutes** at the measured
  rate (112 attempts in 16:10.77, pre-flight record §6).
- **Batch 2, only if A+B is admitted:** `--contracts A0,A+B`, evaluation version `dev-batch-2`:
  14 × 3 × 2 × 4 × 2 = **672 attempts**, about **97 minutes**.
- At most 2,016 development attempts, about 291 minutes, plus retries under §1.7.
- **No deadline.** The development campaigns take no `--deadline` and resume (the same command,
  the same `--out`) until complete. Selection runs only under the completeness condition of §6.

The plan sizes and the seed sharing were checked with `--dry-run` at the parent of this commit,
which writes nothing (`$SCRATCH` is the session scratchpad, outside the repository):

```sh
evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/development-v2 --skip-freeze --contracts A0,A,B,C --repeats 3 --seed-base 1 --evaluation-version dev-batch-1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$SCRATCH/t14/batch-1" --dry-run
evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/development-v2 --skip-freeze --contracts A0,A+B --repeats 3 --seed-base 1 --evaluation-version dev-batch-2 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$SCRATCH/t14/batch-2" --dry-run
```

Both exited 0 and printed `dry run: 1344 attempts …` and `dry run: 672 attempts …`: 336 entries per
arm, 42 (task, repeat) pairs, and one seed shared by every entry of a (task, repeat).

**Rotation and seeds.** The plan is repeat-major with tasks in an order seeded by the seed base; the
contracts × models × cells combinations of a task (contract outermost) are rotated by the task's
index, so an interruption leaves every arm within one task of the others (R-373). Every arm of a
(task, repeat) shares one seed, `seedBase + stableHash(taskId) + attemptIndex` (R-168), with seed
base 1.

## 9. Budgets, engine, settings and model identities

- **Budgets** (§1.2, Q1), stated in every development-v2 task and identical for every arm and both
  models: `maxTurns` 13, `maxToolCalls` 12, `wallDeadlineMillis` 90000, `maxRepairs` 1,
  `maxOutputTokens` uncapped (file form `"uncapped"`, R-362), printed as "uncapped (bounded by
  `nCtx` 4096 and `wallDeadlineMillis`)".
- **Engine:** llama.cpp b10978 through the unchanged shim, Metal on the macOS host.
- **Settings:** `nCtx` 4096, `nBatch` 512, temperature 0.2, top-p 0.95, each model's embedded chat
  template, thinking suppressed as pinned.
- **Candidate:** `~/models/Qwen3-1.7B-Q4_K_M.gguf`, SHA-256
  `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`, template SHA-256
  `8428c815ac94d82064e35ff1e841dcbe260e7e53a8d0bd3b94afa2eefa9bccab`.
- **Reference:** `~/models/Qwen3.8-27B-Q4_K_M.gguf`, SHA-256
  `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`, template SHA-256
  `c3cf9e34abf4f9e36c2d72165aa9c132d3e2a725b6c2586aaa3a8af9d7a81041`.

Both GGUF files are hash-checked with `shasum -a 256` before each start and resume.

## 10. The smoke record and the historical reproduction

- **Historical reproduction (§11)**, run before any model run, at `35eac49`, log committed alone in
  `e4e7a5a`: `campaign report` on copies of the three committed eval-1 directories exited 0;
  packets and `SECONDARY.md` were identical; the only line of each committed `SUMMARY.md` missing
  from its reproduction is the old `- budgets:` line (the development benchmark re-reported with
  the `--estimate` it was written with, R-361).
- **Smoke set** `evaluation/smoke-v1/` (four tasks, R-359, R-360), committed in `6ae3a39` and
  `35eac49`, before the first smoke.
- **Smoke run 1**, committed alone in `16d74ad`, record
  [`docs/evidence/2026-11-26-m4-4-smoke.md`](../../evidence/2026-11-26-m4-4-smoke.md) (`afe73ff`):
  160 planned entries, 160 executions, about 20 minutes, all five integration checks of `CHECKS.md`
  verified (records, prompts, hints, grammar, harness). No repair was made and no second run was
  needed; the bounds (≤ 480 planned entries, ≤ 600 executions, ≤ 2 h 1 min 30 s) held. No smoke
  output carries a completion figure. Nothing was revised in response to the smoke.

## 11. Order and rulings

Everything the Order criterion names precedes the first development attempt: the corpus-v2
allocation commit (`ba7cd1d`, with `98eaa37`, `0b2dd7d`, `d5f1da5`), the upgraded development copy
(`06349d7`, `2594ff8`, `3133308`, `6670404`), the historical reproduction (`e4e7a5a`), the smoke set
and record (`6ae3a39`, `35eac49`, `16d74ad`, `afe73ff`), the rulings (R-345 in `cd31ef1`,
R-346…R-361 in the task commits, R-362…R-382 here) and this pre-registration.

The rulings this experiment depends on, in `docs/decisions/rulings.md`: R-345 (the design), R-346
and R-347 (corpus-v2 word shares and prior constraints), R-348…R-352 (smoke mode), R-353…R-355
(exploratory replay), R-356…R-358 (development-v2 grading), R-359 and R-360 (the smoke set), R-361
(re-reports), R-362 (budgets file form), R-363 (adapter code), R-364 (`runner.jsonl`), R-365 and
R-366 (retries, resolved and complete), R-367 (corpus rule library), R-368 (ruling numbering),
R-369 (Task 21 plan clarification), R-370 and R-371 (arm ids, output rendering), R-372…R-374
(contract factor, shipped and legacy constants, estimates), R-375…R-377 (`campaign select`,
mechanism measures, viability section), R-378 and R-379 (smoke stop and bounds file), R-380 (the
exploratory flag), R-381 (names) and R-382 (CX-2).
