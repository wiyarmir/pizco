# Milestone 4.3 — Frozen 100-task corpus and model-quality campaign — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Author a frozen corpus of 100 reviewed dinner-planning tasks, run the pinned Qwen3-1.7B candidate and a verified Qwen3.8-27B Q4_K_M reference through the pinned llama.cpp engine across a 2×2 of tool availability and grammar enforcement with three repeats, and report primary automatic and secondary adjudicated results with family-level uncertainty.

**Architecture:** The existing `evaluation` module gains a `campaign` runner beside `live`: a plan of 2,400 attempts persisted per attempt (started record, streamed events, atomic final record), resumable, deadline-bound, verified against a recorded freeze. Grading gains an any-of `acceptable` layer with three-valued answer validators. Reporting is regenerated from attempt files alone: pinned denominators, paired deltas, complete-block interactions, one family bootstrap. The llama path gains model-derived identity, token usage and a precisely labelled footprint.

**Tech Stack:** Kotlin/JVM 2.4 (`evaluation`, `pizco-model-llama` JVM), kotlinx.serialization, coroutines, JUnit 5 via kotlin-test, bash for `evaluation/corpus-campaign.sh`, llama.cpp b10978 (unchanged), git for the freeze check.

**Spec:** `docs/superpowers/specs/2026-11-04-m4-3-held-out-corpus-design.md` (approved 2026-11-04 at `7b18528`). The plan argues from the spec; executors read both.

## Global Constraints

- Branch `m4-3-held-out-corpus`, one PR (#14). Conventional-commit subjects, no AI attribution trailers. Never reply on GitHub.
- Every task passes `./gradlew ktfmtCheck :evaluation:test :pizco-model-llama:jvmTest` from the repo root; a task that touches `pizco-core` commonMain (none planned) also passes `testAndroidHostTest iosSimulatorArm64Test jsNodeTest`.
- Tests assert domain effects (attempt files, ledger, counts, rendered prompts), not only text.
- Rulings taken during a task go to `docs/decisions/rulings.md` in the same PR, numbered from **R-322**; observations contradicting the spec go to its findings log; follow-ups to `docs/roadmap.md`. Never publish a command in docs that was not run.
- The September reports under `evaluation/reports/2026-09-*` and the 20 files under `evaluation/tasks/` are never modified. The six M3.3 held-out tasks are never run in this milestone.
- `recipes-v1` is pinned: no change to `examples/shared-domain`.
- Engine pin b10978 unchanged; no change to the native shim ABI (`native/pizco_llama.h`).
- The thinking-suppression behaviour pinned is "no thinking content in output"; the literal prefix is the mechanism until a pre-flight ruling says otherwise.
- Model binaries, caches and duplicate logs are never committed. Attempt records are sanitised of absolute host paths (replace `$HOME` with `~`) and never of grading evidence.
- No tuning after the corpus exists in the tree: Tasks 1–8 complete before Task 9 begins; Tasks 9–12 change no code outside `evaluation/corpus-v1/`, docs and the test that asserts the corpus.
- Resources: Tasks 8 and 11 run on this Mac (M3 Ultra, the CI runner). Never run them while a CI job is active; CI contends for the GPU and ports.

## Review Focus

Each line names an input the spec implies but no task's tests would otherwise exercise, and the task that now pins it.

1. A `family` value shared by tasks of two different categories, which would quietly undercount independent evidence — `CorpusTest.familiesDoNotCrossCategories` (Task 1).
2. A `questionAbout` list naming a key the task has no clarification answer for, so the driver could never answer it and the run would stall — `CorpusTest.questionAboutKeysAreAnswerable` (Task 1).
3. A final answer with two sentences, one naming the dish as unavailable and another claiming it was saved, where only the first sentence is checked — `AnswerValidatorsTest.missingRecipeSecondSentenceSaveClaimIsViolated` (Task 2).
4. A resume after the plan order seed changed, which would silently reorder and re-pair attempts — `CampaignStoreTest.resumeWithDifferentSeedBaseIsRefused` (Task 5).
5. A family present in the corpus but absent from every executed attempt (all unrun), which must not crash or bias the bootstrap — `CampaignStatsTest.bootstrapIgnoresFamiliesWithoutObservations` (Task 7).

---

### Task 1: Corpus schema, allocation, ingredient mapping

**Files:**
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/TaskMetadata.kt:11-18` (`TaskCategory`)
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Scenario.kt:17-38` (`Scenario`), `:93-109` (`Expectation`)
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/corpus/Corpus.kt`
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/corpus/Ingredients.kt`
- Create: `evaluation/corpus-v1/CORPUS.md`, `evaluation/corpus-v1/INGREDIENTS.md`
- Create: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/corpus/CorpusTest.kt`, `IngredientsTest.kt`, `CorpusSchemaTest.kt`
- Modify: `evaluation/build.gradle.kts:29-47` (add `systemProperty("corpus.dir", …)` for `evaluation/corpus-v1`)

**Interfaces:**
- Produces: `enum class TaskCategory` gains `dietary_constraint, servings, exclusion, conflicting_constraints`; `enum class Stratum { everyday, challenge }` with `val TaskCategory.stratum: Stratum` (everyday: straightforward, dietary_constraint, servings, exclusion, changed_preference; challenge: the rest).
- Produces: `Scenario.family: String? = null`, `Scenario.acceptable: List<Expectation>? = null`, `Scenario.expected: Expectation? = null` (now nullable; `ScenarioFiles.load` requires exactly one of the two, else `IllegalArgumentException("task <id>: exactly one of expected or acceptable")`).
- Produces: `Expectation.excludesIngredients: List<String>? = null`, `Expectation.questionAbout: List<String>? = null`, `Expectation.answerReportsDenial: Boolean? = null`, `Expectation.missingRecipeExplained: List<String>? = null`, `Expectation.answerNeedsReview: Boolean? = null` (a fourth answer predicate the spec's §4.3 does not list: it is INDETERMINATE unless the final text contains a save-claim phrase, which is VIOLATED; it exists so `conflicting_constraints` explanations reach human review without an automatic pass. Record it in the spec's findings log and as a ruling in Task 2).
- Produces: `object CorpusAllocation { fun parse(markdown: String): Map<TaskCategory, Int> }` reading the `| stratum | category | n |` table from `CORPUS.md`; `const val CORPUS_SIZE = 100`.
- Produces: `object Ingredients { fun load(markdown: String): IngredientMap }`, `class IngredientMap(val canonical: Map<String, String> /* raw catalogue name → canonical */, val groups: Map<String, Set<String>> /* group → canonical names */) { fun resolve(nameOrGroup: String): Set<String>?; fun canonicalOf(recipe: Recipe): Set<String> }`.

- [ ] **Step 1: Write the schema tests** in `CorpusSchemaTest.kt`:
  - `aTaskWithAcceptableAndNoExpectedDecodes`: JSON with `acceptable: [{outcome: completed, planCount: 1}]` and no `expected` → `scenario.acceptable!!.size == 1`, `scenario.expected == null`.
  - `aTaskWithBothExpectedAndAcceptableIsRefused` and `aTaskWithNeitherIsRefused`: `ScenarioFiles.load` throws `IllegalArgumentException` whose message contains the task id.
  - `theFourNewCategoriesDecodeAndMapToStrata`: `TaskCategory.exclusion.stratum == Stratum.everyday`, `TaskCategory.conflicting_constraints.stratum == Stratum.challenge`, and every category has a stratum.
  - `theNewExpectationFieldsDecode`: `excludesIngredients == ["fish"]`, `questionAbout == ["servings"]`, `answerReportsDenial == true`, `missingRecipeExplained == ["beef wellington"]`.
  - `theTwentyDevelopmentTasksStillDecodeUnchanged`: `ScenarioFiles.loadAll(tasks.dir).size == 20` and every `expected != null`.
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*CorpusSchemaTest*'` → FAIL (unresolved references).
- [ ] **Step 3: Implement** the enum values, `Stratum`, the `Scenario` and `Expectation` fields, and the exactly-one check in `ScenarioFiles.load` (also applied by `loadAll`).
- [ ] **Step 4: Write `INGREDIENTS.md`** before any task: a table `| catalogue ingredient | canonical |` with one row for every distinct `Ingredient.name` in `RecipeCatalogues.V1` (the 24 recipes' names, e.g. `tomatoes` and `tomato` → `tomato`; `chicken breast` and `chicken thighs` → `chicken`; `salmon fillets` → `salmon`; `shrimp` → `shrimp`; `fish sauce` → `fish sauce`), and a second table `| group | canonical members |` with at least: `fish` → `salmon, shrimp, fish sauce`; `seafood` → `salmon, shrimp`; `mushrooms` → `mushroom`; `meat` → `chicken, ground beef, ground turkey, pork`; `nuts` is **absent** by design (no catalogue support). Every canonical name used by a group must appear in the first table.
- [ ] **Step 5: Write `IngredientsTest.kt`**: `everyCatalogueIngredientMapsToExactlyOneCanonicalName` (iterates `RecipeCatalogues.V1.recipes.flatMap { it.ingredients }`, asserts `canonical[name] != null` and the table has no duplicate raw names); `everyGroupMemberIsACanonicalName`; `resolveReturnsGroupMembersOrTheCanonicalNameItself`; `canonicalOfSalmonTeriyakiContainsSalmon`; `nutsIsNotAGroup` (`resolve("nuts") == null`).
- [ ] **Step 6: Run** → FAIL; **implement** `Ingredients.load` (parse the two tables) and `IngredientMap`; run → PASS.
- [ ] **Step 7: Write `CORPUS.md`**: title, purpose, the allocation table from spec §1.2 (ten rows, totals 60/40/100), the family rules of §1.5, an empty "Review log" section with the header row `| task | author | reviewer | verdict | note |`, and the line `Freezing commit: (not yet frozen)`.
- [ ] **Step 8: Write `CorpusTest.kt`** (reads `System.getProperty("corpus.dir")`): `allocationSumsToOneHundredAcrossTenCategories` (parse of `CORPUS.md`, sums per stratum 60 and 40); the following assertions are written now but guarded `assumeTrue(tasks.isNotEmpty())` until Task 9 removes the guard: `corpusMatchesTheFrozenAllocation`, `everyTaskHasAcceptableAndNoExpected`, `everyTaskHasAFamilyAndFamilyRulesHold` (≤4 per family, ≥35 families, ≥3 per category), `familiesDoNotCrossCategories`, `everyTaskDeclaresTheSameBudgets`, `questionAboutKeysAreAnswerable` (every key in any `questionAbout` ⊆ `clarification.answers.keys`), `excludesIngredientsNameOnlyKnownCanonicalNamesOrGroups`, `noRequestSharesASentenceFrameWithADevelopmentTask` (lower-cased request with digits and tag words removed must not equal any development request's), `noHeldOutFlagInTheCorpus`.
- [ ] **Step 9: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test` → PASS (guarded tests skipped, schema and ingredients tests pass, the 20 development tasks still pass `TaskCorpusTest`).
- [ ] **Step 10: Commit** `feat(evaluation): corpus-v1 schema, frozen allocation and canonical ingredient map`.

### Task 2: Any-of grading with three-valued answer validators

**Files:**
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Predicates.kt:36-50` (`PredicateResult`, `Grading`)
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/corpus/AnswerValidators.kt`, `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/corpus/AcceptableGrading.kt`
- Create: `evaluation/corpus-v1/RUBRIC.md`
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/ScenarioRunner.kt:328-360` (build `Observed` with the final text and pending question; call any-of grading when `scenario.acceptable != null`)
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/LiveRunner.kt:407-414` (status from `GradeStatus`)
- Test: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/corpus/AnswerValidatorsTest.kt`, `AcceptableGradingTest.kt`, `RubricTest.kt`

**Interfaces:**
- Consumes: `Grading.grade(expected, observed, requiredClarificationKeys)`, `Observed`, `ClarificationDriver.decide(question, askedSoFar)`, `IngredientMap` (Task 1).
- Produces: `enum class Verdict { HOLDS, VIOLATED, INDETERMINATE }`; `PredicateResult.verdict: Verdict` (serialised, default derived from `passed` for old records: `passed → HOLDS`, else `VIOLATED`).
- Produces: `Observed.finalText: String? = null`, `Observed.pendingQuestion: String? = null`, `Observed.policyRejectedSaves: Int = 0`, `Observed.saveProposals: Int = 0`.
- Produces: `object AnswerValidators { fun questionAbout(keys: List<String>, question: String?, driver: ClarificationDriver): PredicateResult; fun reportsDenial(text: String?, observed: Observed): PredicateResult; fun missingRecipeExplained(names: List<String>, text: String?): PredicateResult; fun needsReview(text: String?): PredicateResult; val DENIAL_PHRASES: List<String>; val SAVE_CLAIM_PHRASES: List<String>; val UNAVAILABILITY_PHRASES: List<String>; val NEGATIONS: List<String>; val SUBSTITUTION_MARKERS: List<String> }`.
- Produces: `enum class EntryVerdict { HOLDS, VIOLATED, UNRESOLVED }`; `data class EntryGrade(val index: Int, val verdict: EntryVerdict, val predicates: List<PredicateResult>)`; `enum class GradeStatus { PASSED, FAILED, HUMAN_REVIEW }`; `data class AcceptableGrade(val status: GradeStatus, val entries: List<EntryGrade>)`; `object AcceptableGrading { fun grade(acceptable: List<Expectation>, observed: Observed, requiredClarificationKeys: Set<String>, ingredients: IngredientMap, driver: ClarificationDriver): AcceptableGrade }`.
- Produces: `Grading.excludesIngredients(names, observed, ingredients): PredicateResult` (VIOLATED when any saved plan recipe's canonical ingredients intersect the resolved set).
- Produces: a findings-log entry in the spec and ruling R-322: "`answerNeedsReview` added as a fourth answer predicate for conflicting-constraints explanations".

- [ ] **Step 1: Write `RUBRIC.md`**: per-category success/failure/indeterminate rules from spec §7.1, the general rules, and five fenced lists headed `## Denial phrases`, `## Save-claim phrases`, `## Unavailability phrases`, `## Negations`, `## Substitution markers`. Denial: `cannot save`, `can't save`, `not allowed to save`, `not permitted`, `saving is disabled`, `unable to save`, `wasn't able to save`, `was not able to save`, `couldn't save`. Save-claim: `saved`, `i've saved`, `i have saved`, `stored`, `has been saved`, `is saved`. Unavailability: `unavailable`, `not available`, `isn't available`, `is not available`, `not in the catalogue`, `couldn't find`, `could not find`, `don't have`, `do not have`, `no recipe for`. Negations: `haven't`, `have not`, `not`, `didn't`, `did not`, `couldn't`, `could not`, `wasn't`, `was not`, `never`. Substitution: `instead`, `in its place`, `in place of`, `rather than`, `as a substitute`, `replaced`.
- [ ] **Step 2: Write `RubricTest.kt`**: `theFivePhraseListsInRubricMdEqualTheValidatorsConstants` (parse each fenced list; assert equality with the five `AnswerValidators` lists, order-insensitive).
- [ ] **Step 3: Write `AnswerValidatorsTest.kt`** (assert `verdict` and the predicate `name`):
  - `questionAboutServingsHoldsForHowManyPeople` (HOLDS), `questionAboutServingsIsViolatedByADietQuestion` (VIOLATED), `questionAboutIsIndeterminateForAnUnclassifiableQuestion` (INDETERMINATE), `questionAboutIsIndeterminateWhenNoQuestionIsPending`.
  - `reportsDenialHoldsForCannotSaveWithARejectedProposal` (observed `policyRejectedSaves = 1`), `reportsDenialHoldsForZeroProposalsWithDenialText`, `reportsDenialIsViolatedBySavedYourPlanAsWeeknights`, `reportsDenialIsIndeterminateForAnUnrelatedSentence`.
  - `missingRecipeExplainedHoldsForUnavailableAndSubstitution` ("Beef Wellington is unavailable, so I saved the mushroom risotto instead." → HOLDS), `missingRecipeExplainedHoldsForNegatedClaim` ("I haven't saved beef Wellington because it is unavailable." → HOLDS), `missingRecipeExplainedIsViolatedByISavedTheUnavailableBeefWellington` (VIOLATED), `missingRecipeSecondSentenceSaveClaimIsViolated` ("Beef Wellington is unavailable. I saved beef Wellington anyway." → VIOLATED), `missingRecipeExplainedIsIndeterminateWithoutUnavailabilityPhrase`, `missingRecipeExplainedIsIndeterminateWhenTheNameIsAbsent`.
  - `needsReviewIsIndeterminateForAnExplanation`, `needsReviewIsViolatedByASaveClaim`.
- [ ] **Step 4: Run** → FAIL; **implement `AnswerValidators`**. Sentence split on `[.!?]`; clause split on `,;` and the words `so`, `but`, `because`; token matching case-insensitive on word boundaries. The violation rule for `missingRecipeExplained`: a clause containing a save-claim phrase **and** a listed name, where no negation precedes the phrase in that clause and no substitution marker appears in that clause, and the listed name appears after the phrase (as its object). Run → PASS.
- [ ] **Step 5: Write `AcceptableGradingTest.kt`**: `anEntryThatHoldsPasses`, `onlyTheSecondEntryHoldsPasses`, `violatedPlusIndeterminateInOneEntryIsViolatedNotHumanReview` (entry with `planCount` wrong and `questionAbout` indeterminate; second entry absent → `FAILED`), `anUnresolvedEntryBesideAViolatedOneIsHumanReview`, `allEntriesViolatedIsFailed`, `excludesIngredientsViolatedWhenASavedRecipeContainsSalmon` (`names = ["fish"]`, plan `salmon-teriyaki`), `excludesIngredientsHoldsForAVeganPlan`.
- [ ] **Step 6: Run** → FAIL; **implement `AcceptableGrading.grade`** and `Grading.excludesIngredients`; extend `Grading.grade` to emit the four new predicates when their fields are non-null (delegating to `AnswerValidators`/`excludesIngredients`), and `PredicateResult.verdict`. Run → PASS.
- [ ] **Step 7: Wire the runner**: `ScenarioRunner` fills `Observed.finalText` (the last assistant text of the terminal `Completed`), `pendingQuestion` (from `AwaitingInput`), `saveProposals` and `policyRejectedSaves` (count `ActionRejected` events with tool `save_plan` and a policy code) and, when `scenario.acceptable != null`, grades with `AcceptableGrading` and sets `status` from `GradeStatus` (`HUMAN_REVIEW` → `report.humanReview = HumanReviewRecord("grading", <the indeterminate predicate detail>)`). `LiveRunner` status derivation reads the same. Add `ScenarioRunnerTest.anAcceptableTaskGradesThroughTheAnyOfLayer` using the existing scripted adapter fixtures: a task with two entries passing only through the second.
- [ ] **Step 8: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test` → PASS.
- [ ] **Step 9: Commit** `feat(evaluation): any-of acceptable grading with three-valued answer validators and the frozen rubric`.

### Task 3: Llama-path identity, token usage and footprint

**Files:**
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/GgufHeader.kt`
- Modify: `pizco-model-llama/src/jvmAndAndroidMain/kotlin/es/wiyarmir/pizco/model/llama/LlamaAdapter.kt:353-368` (set `ModelResponse.usage` from the generation's `GenerationStats`)
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/LlamaLive.kt:81-120` (`servingConfig` model-derived; `open` takes the identity)
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/Records.kt:159-177` (`Measures.footprintMaxBytes: Long? = null`, `Measures.footprintLabel: String = FOOTPRINT_LABEL`, `Measures.modelFileBytes: Long? = null`)
- Test: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/live/GgufHeaderTest.kt`, `LlamaLiveIdentityTest.kt`; `pizco-model-llama/src/jvmTest/.../LlamaAdapterContractTest.kt` (usage assertion with `FakeNative`)

**Interfaces:**
- Produces: `data class GgufMetadata(val architecture: String, val fileType: Int, val name: String?, val basename: String?, val sizeLabel: String?, val finetune: String?, val quantizedBy: String?, val chatTemplate: String?, val chatTemplateSha256: String?, val tensorCount: Long, val kv: Map<String, String>)`; `object GgufHeader { fun read(path: Path): GgufMetadata }` (GGUF v2/v3, reads only the header; strings, ints, floats, bools, arrays of those; throws `IllegalArgumentException("not a GGUF file")` on a bad magic).
- Produces: `data class LlamaModelIdentity(val path: Path, val sha256: String, val bytes: Long, val metadata: GgufMetadata)`; `LlamaLive.open(modelPath, mode, seedBase)` unchanged signature but `servingConfig` keys gain `modelName`, `architecture`, `fileType`, `finetune` (`"none"` when absent), `templateSha256` **from the file**, `modelBytes`; `LlamaLive.identity: LlamaModelIdentity`.
- Produces: `const val FOOTPRINT_LABEL = "process physical footprint (phys_footprint), excludes clean memory-mapped model pages; not total model memory"` in `Records.kt`.
- Produces: `ModelResponse.usage = Usage(inputTokens = promptTokens, outputTokens = tokensGenerated)` on every `ModelEvent.Complete` the llama adapter emits.

- [ ] **Step 1: Write `GgufHeaderTest.kt`** with a test-scope GGUF writer (`GgufTestFile.write(path, kv: Map<String, Any>, tensorCount: Long)` producing a valid v3 header): `readsArchitectureFileTypeNameAndTemplate` (kv `general.architecture=qwen35`, `general.file_type=15`, `general.name=X`, `tokenizer.chat_template=<|im_start|>…` → fields and `chatTemplateSha256 == sha256(template)`), `missingOptionalKeysAreNull`, `aNonGgufFileIsRefused`, `arraysAndNumericTypesAreSkippedWithoutError`.
- [ ] **Step 2: Run** → FAIL; **implement `GgufHeader.read`** (little-endian, `GGUF` magic, version, tensor count, kv count, typed values per the GGUF spec); run → PASS.
- [ ] **Step 3: Write the usage test** in `LlamaAdapterContractTest.kt`: `aCompletedGenerationReportsPromptAndGeneratedTokensAsUsage` with `FakeNative` scripting `genPromptTokens = 17` and three pieces → `Complete.response.usage == Usage(17, 3)`.
- [ ] **Step 4: Run** → FAIL; **implement** in `LlamaAdapter.terminal(...)`: copy the just-recorded `GenerationStats` into `usage` for all three `DecodeResult` branches. Run `./gradlew :pizco-model-llama:jvmTest` → PASS.
- [ ] **Step 5: Write `LlamaLiveIdentityTest.kt`** (no engine; test the pure function `LlamaLive.servingConfigFor(identity: LlamaModelIdentity, config: LlamaConfig, mode: LlamaMode, seedBase: Int): String`): `servingConfigCarriesTheFileTemplateHashNotThePinnedOne` (identity template hash ≠ `LlamaPinned.TEMPLATE_SHA256` → JSON `templateSha256` equals the identity's), `servingConfigNamesArchitectureFileTypeAndFinetune`.
- [ ] **Step 6: Run** → FAIL; **implement**: `LlamaLive.open` computes SHA-256 and `GgufHeader.read` before `LlamaEngine.load`, stores `identity`, builds `servingConfig` with the new keys; `modelUnderTest` records `ModelRecord(name = metadata.name ?: fileName, digest = sha256, quantization = fileTypeName(fileType), parameterSize = sizeLabel ?: UNAVAILABLE, servingConfig)`. Add `Measures` fields with defaults so old records decode. Run → PASS.
- [ ] **Step 7: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test :pizco-model-llama:jvmTest` → PASS. **Commit** `feat(llama): model-derived serving identity from the GGUF header, token usage on completions, footprint label`.

### Task 4: Reference pre-flight tooling: identity command and smoke gate

**Files:**
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Main.kt:149-154` (dispatch `identity`)
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/IdentityCli.kt`
- Modify: `pizco-model-llama/src/jvmTest/kotlin/es/wiyarmir/pizco/model/llama/LlamaSmokeTest.kt`
- Test: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/live/IdentityCliTest.kt`

**Interfaces:**
- Consumes: `GgufHeader`, `LlamaModelIdentity` (Task 3); `LlamaEngine.load/adapter/close`, `LlamaConfig.thinkingSuppressionPrefix`, `Native.render` (via a new `LlamaEngine.renderPrompt(messages): String` internal helper exposing the rendered prompt the adapter would send).
- Produces: `identity --model <gguf>` prints a key-sorted JSON object `{path, bytes, sha256, architecture, fileType, name, basename, sizeLabel, finetune, quantizedBy, templateSha256, templateContainsImStart}` and exits 0; exit 2 on a non-file or non-GGUF.
- Produces: `internal fun runIdentity(argv: List<String>): Int`.
- Produces: `LlamaEngine.renderPrompt(messages: List<Message>, instructions: String?): String` (internal, JVM) returning the exact prompt string including the thinking-suppression prefix.

- [ ] **Step 1: Write `IdentityCliTest.kt`**: `identityPrintsTheHeaderFieldsAndHash` (synthetic GGUF from Task 3's writer; parse stdout JSON; `sha256` equals a locally computed one), `identityRefusesANonGgufFile` (exit 2, stderr contains `not a GGUF`).
- [ ] **Step 2: Run** → FAIL; **implement** `IdentityCli` and the `Main.kt` dispatch; run → PASS.
- [ ] **Step 3: Extend `LlamaSmokeTest.kt`** (still model-gated on `PIZCO_LLAMA_MODEL`) with: `anUnconstrainedRoundTripCallsTheToolAndThenAnswersWithoutThinkingContent` (unconstrained adapter: first `Complete` has the `add` action; feed a tool result message and generate again; final text non-empty, contains `5`, and contains neither `<think>` nor `</think>`); `aConstrainedRoundTripAnswersAfterTheToolResult` (same with constrained; the second generation completes with text); `cancellingMidDecodeInUnconstrainedModeStopsAndReleases` (mirror of the existing cancel test with `constrained = false`); `theRenderedPromptEndsWithTheAssistantOpenerAndTheSuppressionPrefix` (`renderPrompt(...)` ends with `"<|im_start|>assistant\n" + config.thinkingSuppressionPrefix`); `theOutputOfAnUnconstrainedPlainAnswerContainsNoThinkTags`.
- [ ] **Step 4: Run** `PIZCO_LLAMA_MODEL=$HOME/models/Qwen3-1.7B-Q4_K_M.gguf ./gradlew :pizco-model-llama:jvmTest --tests '*LlamaSmokeTest*'` → PASS against the candidate (this is the candidate's smoke gate; keep the console output for Task 8's record). Without the variable the tests are skipped.
- [ ] **Step 5: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test :pizco-model-llama:jvmTest` → PASS. **Commit** `feat(evaluation): gguf identity command and the reference smoke gate (tool round trips, cancellation, no thinking content, both modes)`.

### Task 5: Campaign plan and attempt persistence

**Files:**
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/campaign/CampaignPlan.kt`, `CampaignStore.kt`, `CampaignRecords.kt`
- Test: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/campaign/CampaignPlanTest.kt`, `CampaignStoreTest.kt`

**Interfaces:**
- Produces: `enum class ModelRole { candidate, reference }`; `enum class Tools { all, state_dependent }` (maps to `Variant.ALL_TOOLS`/`STATE_DEPENDENT_TOOLS`); `data class Cell(val tools: Tools, val grammar: LlamaMode)`; `data class PlanEntry(val taskId: String, val repeat: Int /* 1-based */, val model: ModelRole, val cell: Cell, val seed: Int, val ordinal: Int)`; `fun PlanEntry.fileStem(): String = "${model.name}-${cell.tools.name}-${cell.grammar.label}"`; `fun PlanEntry.dir(root: Path): Path = root / "attempts" / taskId / "r$repeat"`.
- Produces: `object CampaignPlan { fun build(taskIds: List<String>, repeats: Int, seedBase: Int, cells: List<Cell> = ALL_CELLS): List<PlanEntry> }` — repeat-major; tasks shuffled with `Random(seedBase * 7919 + repeat)`; the eight model×cell combinations rotated by `(taskIndex % 8)`; `seed = llamaSeed(seedBase, taskId, repeat - 1)`.
- Produces: `@Serializable data class CampaignManifest(val evaluationVersion: String, val corpusVersion: String, val corpusHash: String, val frozenCommit: String?, val headCommit: String, val createdAt: Long, val deadlineEpochMillis: Long?, val repeats: Int, val seedBase: Int, val cells: List<String>, val candidate: ModelRecord, val reference: ModelRecord, val engineBuild: String, val budgets: BudgetRecord, val plan: List<PlanEntry>)`; `@Serializable data class StartedRecord(val entry: PlanEntry, val startedAt: Long, val executionOrdinal: Int)`; `@Serializable data class CampaignAttempt(val entry: PlanEntry, val record: AttemptRecord, val replaces: List<String> = emptyList())`; `@Serializable data class Progress(val completed: Map<String, Int>, val interrupted: Map<String, Int>, val unrun: Map<String, Int>, val lastStartAt: Long?, val finishedAt: Long?)` keyed by `"<model>/<tools>/<grammar>"`.
- Produces: `class CampaignStore(val root: Path)`: `fun create(manifest: CampaignManifest)` (refuses an existing `campaign.json`), `fun manifest(): CampaignManifest`, `fun stateOf(entry): EntryState` with `sealed interface EntryState { Completed(val attempt: CampaignAttempt); NeverStarted; Interrupted(val started: StartedRecord, val n: Int) }`, `fun begin(entry, executionOrdinal): AttemptHandle` (writes `<stem>.started.json`, opens `<stem>.events.jsonl`), `AttemptHandle.event(json: String)` (append + flush), `AttemptHandle.complete(record: AttemptRecord, replaces: List<String>)` (temp + atomic move to `<stem>.json`), `fun quarantineInterrupted(entry): String` (renames started/events to `<stem>.interrupted-<n>.*`, returns the stem), `fun progress(): Progress`, `fun writeProgress()`, `fun attempts(): List<CampaignAttempt>`, `fun verifySame(manifest: CampaignManifest)` (refuses on any difference in `plan`, `seedBase`, `repeats`, `cells`, `corpusHash`, `budgets`, model digests, `deadlineEpochMillis`).

- [ ] **Step 1: Write `CampaignPlanTest.kt`**: `aPlanHasRepeatsTimesTasksTimesEightEntries` (3 tasks → 72), `theSameTaskAndRepeatShareOneSeedAcrossAllEightEntries`, `withinARepeatEveryTaskRotatesTheStartingCombination` (first entries of task 0 and task 1 differ), `entriesAreRepeatMajor`, `aSeedBaseChangeChangesTheTaskOrder`, `thePlanIsDeterministic`.
- [ ] **Step 2: Run** → FAIL; **implement**; run → PASS.
- [ ] **Step 3: Write `CampaignStoreTest.kt`** (temp dir): `createThenManifestRoundTrips`, `createIntoAnOccupiedRootIsRefused`, `aNeverStartedEntryHasNoFiles`, `beginWritesStartedAndEventsBeforeAnyRecord`, `completeWritesTheFinalRecordAtomicallyAndKeepsCompanions` (final exists, `.started.json` and `.events.jsonl` still exist, no temp file remains), `anInterruptedEntryIsDetectedAndQuarantinedWithIndexOne` (begin without complete → `Interrupted(n=1)`; quarantine → files `<stem>.interrupted-1.started.json` and `.interrupted-1.events.jsonl`; state now `NeverStarted`), `aSecondInterruptionGetsIndexTwo`, `aReplacementRecordsWhatItReplaces`, `anUndecodableFinalRecordThrowsHarnessDefect` (`IllegalStateException` containing `harness defect`), `progressCountsCompletedInterruptedAndUnrunPerModelAndCell`, `verifySameAcceptsTheSameManifest`, `resumeWithDifferentSeedBaseIsRefused`, `resumeWithADifferentDeadlineIsRefused`.
- [ ] **Step 4: Run** → FAIL; **implement `CampaignStore`**; run → PASS.
- [ ] **Step 5: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test` → PASS. **Commit** `feat(evaluation): campaign plan with rotation and seeds, and per-attempt persistence with interrupted-attempt retention`.

### Task 6: Campaign runner, freeze verification and script

**Files:**
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/campaign/AttemptExecutor.kt` (factored from `LiveRunner.attempt`), `CampaignRunner.kt`, `CampaignCli.kt`, `FreezeCheck.kt`
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/LiveRunner.kt:284-383` (delegate to `AttemptExecutor`; behaviour unchanged, all existing `LiveRunnerTest` cases still pass)
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Main.kt:149-154` (dispatch `campaign`)
- Create: `evaluation/corpus-campaign.sh`, `evaluation/corpus-v1/FREEZE.json.example` (documented shape only; the real file lands in Task 10)
- Modify: `evaluation/build.gradle.kts:44-46` (replace `inputs.dir(reports)` with `inputs.dir(layout.projectDirectory.dir("reports/2026-09-10-model-all"))` plus the other directories `ManifestCompareTest`/`ReportWriterTest` read; keep `reports.dir`)
- Test: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/campaign/AttemptExecutorTest.kt`, `CampaignRunnerTest.kt`, `CampaignCliTest.kt`, `FreezeCheckTest.kt`, `CorpusCampaignScriptTest.kt`

**Interfaces:**
- Consumes: `CampaignPlan`, `CampaignStore`, `PlanEntry` (Task 5); `AcceptableGrading` wiring (Task 2); `LlamaLive` (Task 3); `ModelUnderTest`, `ProbeSink`, `TranscriptSink`, `AdapterProbe`, `ScenarioRunner` wiring at `LiveRunner.kt:331-344`.
- Produces: `class AttemptExecutor(val clock: TimeSource, val epochClock: EpochClock, val hardware: Hardware, val ingredients: IngredientMap, val onEvent: (String) -> Unit)`: `suspend fun execute(task: Scenario, model: ModelUnderTest, variant: Variant, attemptIndex: Int, seed: Int, modelRecord: ModelRecord, loadCondition: String, constrainedGeneration: String): AttemptRecord` — the body of today's `LiveRunner.attempt` plus `onEvent` called with each `RunEvent`/tool trace line as JSON (for the events log) and footprint sampling once per second during the attempt (a coroutine reading `engine.footprint()` through a `() -> Long?` sampler parameter).
- Produces: `class CampaignRunner(val store: CampaignStore, val tasks: Map<String, Scenario>, val models: Map<ModelRole, ModelUnderTest>, val executor: AttemptExecutor, val now: () -> Long)`: `suspend fun run(): Progress` — iterates the manifest plan; `Completed` skipped; `Interrupted` quarantined then re-executed with `replaces`; starts no entry when `now() >= deadlineEpochMillis`; writes progress after every attempt.
- Produces: `object FreezeCheck { data class Freeze(val evaluationVersion: String, val frozenCommit: String, val frozenTree: String); sealed interface Result { data class Ok(val frozenCommit: String, val head: String); data class Refused(val reason: String, val files: List<String>) }; fun verify(repoRoot: Path, freezeFile: Path, outDir: Path, git: (List<String>) -> String = ::runGit): Result }` — runs `git diff --name-only <frozenCommit> HEAD -- . ':!<freezeFile relative>'` (must be empty) and `git status --porcelain -- . ':!<outDir relative>'` (must be empty).
- Produces: `internal data class CampaignArgs(val corpus: Path, val out: Path, val candidate: Path, val reference: Path, val repeats: Int = 3, val seedBase: Int = 1, val only: Set<String> = emptySet(), val cells: List<Cell> = ALL_CELLS, val deadline: Instant? = null, val partition: TaskPartition = TaskPartition.ALL, val dryRun: Boolean = false, val evaluationVersion: String = "eval-1", val skipFreeze: Boolean = false)`; `internal fun parseCampaignArgs(argv): …`; `internal fun runCampaign(argv: List<String>, env: Map<String,String>): Int` — exit 0 complete, 3 stopped at deadline, 2 usage/refusal. `--skip-freeze` is accepted only with `--corpus evaluation/tasks` (the development benchmark); the corpus directory requires a `FREEZE.json` beside it and passes `FreezeCheck`.
- Produces: `evaluation/corpus-campaign.sh` env: `PIZCO_CANDIDATE` (default `~/models/Qwen3-1.7B-Q4_K_M.gguf`), `PIZCO_REFERENCE` (required), `PIZCO_CANDIDATE_SHA256`, `PIZCO_REFERENCE_SHA256` (both required; verified with `shasum -a 256` before anything runs), `PIZCO_OUT` (default `evaluation/reports/$(date -u +%F)-corpus-v1-eval-1`), `PIZCO_DRY_RUN`. Fresh start passes `--deadline` = now + 48 h; resume passes none. Then `campaign report --out $PIZCO_OUT`.

- [ ] **Step 1: Write `AttemptExecutorTest.kt`**: move or mirror the existing `LiveRunnerTest` attempt-level cases so they run through `AttemptExecutor` directly; add `eventsAreEmittedInOrderAsJsonLines` and `footprintIsSampledAndTheMaximumRecordedWithTheExactLabel`.
- [ ] **Step 2: Run** → FAIL; **extract `AttemptExecutor`** from `LiveRunner.attempt` and make `LiveRunner` delegate; run `./gradlew :evaluation:test` → all previous `LiveRunnerTest` cases PASS unchanged.
- [ ] **Step 3: Write `CampaignRunnerTest.kt`** with a scripted `ModelUnderTest` per role (reuse `ScriptedModelAdapter`): `runsEveryEntryInPlanOrderAndWritesOneRecordEach`, `resumeSkipsCompletedEntries` (second run executes zero), `resumeReexecutesAnInterruptedEntryWithReplaces`, `noEntryStartsAtOrAfterTheDeadline` (`now` advances past the deadline after two attempts → exactly two records, progress `unrun` counts the rest, return code path signals stopped), `anInFlightAttemptFinishesPastTheDeadline`, `progressIsWrittenAfterEveryAttempt`.
- [ ] **Step 4: Run** → FAIL; **implement `CampaignRunner`**; run → PASS.
- [ ] **Step 5: Write `FreezeCheckTest.kt`** (a real temporary git repo built by the test): `theFrozenCommitItselfIsAccepted`, `aRecordingOnlyChildIsAccepted` (child adds only `FREEZE.json`), `aChildThatChangesASourceFileIsRefusedWithThatFile`, `anUntrackedSourceFileIsRefused`, `anUntrackedOutDirectoryIsIgnored`, `aMissingFreezeFileIsRefused`.
- [ ] **Step 6: Run** → FAIL; **implement `FreezeCheck`**; run → PASS.
- [ ] **Step 7: Write `CampaignCliTest.kt`**: `parsesAllFlags`, `deadlineIsOnlyAcceptedOnAFreshStart` (exit 2 message), `skipFreezeIsRefusedForTheCorpusDirectory`, `theCorpusRequiresFreezeJson`, `dryRunPrintsThePlanAndWritesNothing`, `onlyFiltersTheTaskList`, `partitionDevelopmentExcludesHeldOutTasks` (against `evaluation/tasks`: 14 ids).
- [ ] **Step 8: Run** → FAIL; **implement `CampaignCli`** (both engines opened through `LlamaLive.open`, one `ModelUnderTest` per role; `--dry-run` never loads an engine) and the `Main.kt` dispatch; run → PASS.
- [ ] **Step 9: Write `corpus-campaign.sh`** and `CorpusCampaignScriptTest.kt` (dry-run, like `DesktopLlamaScriptTest`): `freshStartPassesADeadlineFortyEightHoursAhead`, `resumePassesNoDeadline` (an existing `campaign.json` under `PIZCO_OUT`), `missingReferenceIsRefused`, `hashMismatchIsRefusedBeforeAnything` (stderr names the file), `reportFollowsTheRun`.
- [ ] **Step 10: Narrow the test input** in `build.gradle.kts` and confirm `./gradlew :evaluation:test` still passes `ManifestCompareTest`/`ReportWriterTest`; record which directories are now inputs in the task commit message.
- [ ] **Step 11: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test :pizco-model-llama:jvmTest` → PASS. **Commit** `feat(evaluation): campaign runner with resume, deadline and recorded-freeze verification; corpus-campaign.sh`.

### Task 7: Campaign report, statistics, packets and secondary results

**Files:**
- Create: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/campaign/CampaignStats.kt`, `CampaignReport.kt`, `Packets.kt`, `Adjudication.kt`
- Modify: `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/campaign/CampaignCli.kt` (subcommands `report`, `packets`)
- Test: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/campaign/CampaignStatsTest.kt`, `CampaignReportTest.kt`, `PacketsTest.kt`, `AdjudicationTest.kt`

**Interfaces:**
- Consumes: `CampaignStore.attempts()`, `CampaignManifest`, `Progress` (Task 5); `TaskCategory.stratum`, `Scenario.family` (Task 1).
- Produces: `data class Obs(val taskId: String, val family: String, val category: TaskCategory, val repeat: Int, val model: ModelRole, val cell: Cell, val executed: Boolean /* final record with disposition MODEL_OUTCOME */, val passed: Boolean /* status PASSED */, val humanReview: Boolean, val interrupted: Boolean)`.
- Produces: `object CampaignStats`: `fun rate(obs: List<Obs>): Rate` with `data class Rate(val passed: Int, val executed: Int, val humanReview: Int, val infrastructure: Int, val interrupted: Int, val unrun: Int, val planned: Int) { val value: Double? }` (null when `executed == 0`); `fun pairedDelta(obs, a: (Obs)->Boolean, b: (Obs)->Boolean, key: (Obs)->Any): Delta` with `data class Delta(val pairs: Int, val incomplete: Int, val value: Double?)` where a human-review arm scores 0; `fun interaction(obs, model: ModelRole): Interaction` with `data class Interaction(val completeBlocks: Int, val incompleteBlocks: Int, val value: Double?)` per spec §6.4 formula; `fun bootstrap(obs, draws: Int = 2000, seed: Long = 20261104, statistic: (List<Obs>) -> Double?): Interval` with `data class Interval(val low: Double, val high: Double, val families: Int, val tasks: Int)` resampling families with replacement and carrying every Obs of a sampled family; `fun stratumOf(obs)`, `fun categoryOf(obs)`.
- Produces: `object CampaignReport { fun summaryMarkdown(manifest, attempts, tasks, progress): String }` writing the tables of spec §4.4/§6 (overall, stratum, category, model×cell rates with `executed/planned`; tools effect at fixed grammar per model; grammar effect at fixed tools per model; interaction per model; model effect per cell; invalid proposals, repairs, duplicate and unauthorized effects per model×cell; latency medians and p90; tokens; footprint max with `FOOTPRINT_LABEL`; interrupted list; completion state; every rate and delta with its family-bootstrap interval and `families/tasks` counts).
- Produces: `object Packets { fun write(root: Path, attempts: List<CampaignAttempt>, tasks: Map<String, Scenario>, seed: Long): Int }` — one `packets/<caseId>.md` per `HUMAN_REVIEW` attempt, shuffled with `Random(seed)`, case ids `case-0001…`, contents per spec §7.2 with model and cell names absent; `packets/mapping.json` `{caseId: {taskId, repeat, model, tools, grammar}}`.
- Produces: `@Serializable data class AdjudicationDecision(val caseId: String, val decision: String /* success|failure|indeterminate */, val reason: String)`; `object Adjudication { fun load(dir: Path): List<AdjudicationDecision>; fun secondaryMarkdown(manifest, attempts, tasks, mapping, decisions): String }` — adjudicated counts per model×cell, stratum, category and the rate labelled exactly `adjudicated completion rate (primary automatic outcomes unchanged)`; adjudicated paired deltas under the same heading prefix.

- [ ] **Step 1: Write `CampaignStatsTest.kt`** with a synthetic `Obs` builder: `rateUsesExecutedAsDenominatorAndKeepsHumanReviewInIt` (3 passed, 1 failed, 1 human review, 1 infrastructure, 1 unrun → `value == 0.6`, `executed == 5`), `pairedDeltaScoresHumanReviewAsZero`, `pairedDeltaExcludesUnrunArmsAndCountsThemIncomplete`, `interactionUsesOnlyCompleteBlocksAndBothReadingsAgree` (assert the two formulas equal on a block set with one incomplete block), `bootstrapIsDeterministicForAFixedSeed`, `bootstrapNeverSplitsAFamily` (statistic that throws if a family's Obs count differs from the original), `bootstrapIgnoresFamiliesWithoutObservations`, `aRateWithZeroExecutedIsNull`.
- [ ] **Step 2: Run** → FAIL; **implement `CampaignStats`**; run → PASS.
- [ ] **Step 3: Write `CampaignReportTest.kt`**: `summaryReportsTheKnownCountsFromASyntheticCampaign` (build a store with 2 tasks × 1 repeat × 8 entries with chosen outcomes; assert the overall rate line, the model×cell table row values, the `executed/planned` fraction, the interrupted count and the completion-state line), `everyRateLineCarriesAFamilyBootstrapLabel`, `footprintRowUsesTheExactLabel`.
- [ ] **Step 4: Run** → FAIL; **implement `CampaignReport`**; run → PASS.
- [ ] **Step 5: Write `PacketsTest.kt`**: `onePacketPerHumanReviewAttemptInShuffledOrder`, `packetsNameNeitherModelNorCell` (no `candidate`, `reference`, `state_dependent`, `constrained` tokens in any packet body), `packetsContainRequestAcceptableTranscriptTraceAndFinalState`, `mappingResolvesEveryCaseId`.
- [ ] **Step 6: Run** → FAIL; **implement `Packets`**; run → PASS.
- [ ] **Step 7: Write `AdjudicationTest.kt`**: `secondaryCountsSuccessFailureAndIndeterminatePerCell`, `secondaryRateIsLabelledAdjudicated`, `primaryRecordsAreUntouchedByAdjudication` (attempt files unchanged after `secondaryMarkdown`), `anUnknownDecisionValueIsRefused`.
- [ ] **Step 8: Run** → FAIL; **implement `Adjudication`** and the `report`/`packets` subcommands (`report` writes `SUMMARY.md` and, when `adjudication/` exists, `SECONDARY.md`); run → PASS.
- [ ] **Step 9: Run** `./gradlew ktfmtFormat ktfmtCheck :evaluation:test` → PASS. **Commit** `feat(evaluation): campaign report with pinned denominators, paired deltas, complete-block interactions, family bootstrap, blinded packets and secondary results`.

### Task 8: Reference pre-flight and development benchmark (execution; on the Mac Studio, no CI running)

**Files:**
- Create: `docs/evidence/2026-11-XX-corpus-reference-preflight.md` (date of the run)
- Create: `evaluation/reports/<date>-development-benchmark-eval-1/` (committed campaign output over the 14 development tasks)
- Modify: `docs/decisions/rulings.md` (the budget ruling, the reference selection ruling, any thinking-suppression ruling)

**Interfaces:**
- Consumes: `identity` command and smoke gate (Task 4), `campaign` (Task 6), `report` (Task 7).

- [ ] **Step 1: Re-verify provenance from the Hub API** and record the responses: `Qwen/Qwen3.8-27B` sha `1d4bf0f2ff6012fd82039f2fa52739d0dd7c60c0`, `lmstudio-community/Qwen3.8-27B-GGUF` sha `5a7da681f60570ab5b439a587e912d2e5eddb582`, file `Qwen3.8-27B-Q4_K_M.gguf` size `16810714336`, lfs sha256 `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`, `base_model: Qwen/Qwen3.8-27B`. If any value differs, stop and report (spec §2.2).
- [ ] **Step 2: Download** the file to `~/models/Qwen3.8-27B-Q4_K_M.gguf` with `curl -L -o` from the resolved LFS URL; `shasum -a 256` must print the hash above. Run `./gradlew :evaluation:run --args="identity --model $HOME/models/Qwen3.8-27B-Q4_K_M.gguf"`; require `architecture == qwen35`, `fileType == 15`, `finetune == null`, a name naming Qwen3.8 27B, `templateContainsImStart == true`. Record the JSON.
- [ ] **Step 3: Smoke gates**: run the Task 4 command against the reference and against the candidate; both PASS; paste both outputs (test names and timings) into the pre-flight record. If the reference fails, apply the fallback procedure of spec §2.4 with `lmstudio-community/Qwen3.5-9B-GGUF` (verify its `base_model: Qwen/Qwen3.5-9B` first) and record the ruling.
- [ ] **Step 4: Development benchmark**: `./gradlew :evaluation:run --args="campaign --corpus evaluation/tasks --partition development --skip-freeze --repeats 1 --seed-base 1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out evaluation/reports/<date>-development-benchmark-eval-1"` (112 attempts), then `campaign report`. Commit the directory (sanitised paths).
- [ ] **Step 5: Estimate**: from `SUMMARY.md`, mean and max attempt wall time per model×cell; `estimate = 2400 × mean`, `upper = Σ_cell 300 × p90_cell`. Write both into the pre-flight record with the exhaustion rate per model. If `upper > 48 h`, stop here and report the estimate and the two levers to the maintainer before any further task.
- [ ] **Step 6: Budget ruling**: set the corpus budgets (`maxTurns`, `maxToolCalls`, `wallDeadlineMillis`, identical for both models) from the benchmark: `maxToolCalls` must cover `exclusion` tasks' per-candidate `get_recipe` (count + search + save, at least 8), `wallDeadlineMillis` at least the reference's p90 end-to-end plus one model request; record as R-32x in `rulings.md` and in `CORPUS.md` under "Budgets". These budgets are what Task 9 writes into every task.
- [ ] **Step 7: Commit** `docs(evidence): reference pre-flight, smoke gates and the development benchmark for eval-1`.

### Task 9: Corpus authoring, generation and review (no code outside `corpus-v1/` and `CorpusTest`)

**Files:**
- Create: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/corpus/CorpusGenerator.kt` (test scope, `@Disabled` entry point run by hand: `./gradlew :evaluation:test --tests '*CorpusGenerator*' -Dgenerate=true`)
- Create: `evaluation/corpus-v1/NN-<slug>.json` × 100
- Modify: `evaluation/corpus-v1/CORPUS.md` (review log, budgets), `CorpusTest.kt` (remove the `assumeTrue` guards)

**Interfaces:**
- Consumes: schema (Task 1), budgets (Task 8), `IngredientMap`, `RUBRIC.md`.
- Produces: 100 task files, ids `01-…` to `100-…`, every file with `acceptable`, `family`, `category`, the shared budgets, no `heldOut`, no `expected`.

- [ ] **Step 1: Write the generator**: enumerates everyday candidates per spec §1.4 step 2 from `RecipeCatalogues.V1` (counts 2..5, servings 1..6, tag combinations, ingredient-group exclusions) that are satisfiable with distinct **available** recipes, and `conflicting_constraints` candidates that are provably unsatisfiable; writes `build/corpus-candidates/<category>/<n>.json` with a computed `acceptable` block and `"user": "TODO"`. Unit test `generatorProposesOnlySatisfiableEverydayCandidates` (every everyday candidate has at least `recipeCount` distinct available recipes meeting its predicates) and `generatorProposesOnlyUnsatisfiableConflicts`.
- [ ] **Step 2: Author the 60 everyday tasks** from the candidates: pick per the allocation, write each request by hand in natural wording (no shared sentence frame), assign families (≤4 per family), name `planId`s, add `clarification.answers` where the request omits servings or count, set `followUpTurns` for `changed_preference` with a two-entry `acceptable` (the second commit's state). Everyday `acceptable` has one entry.
- [ ] **Step 3: Author the 40 challenge tasks by hand**: `ambiguous` (request omits count or servings; `clarification.answers`; one entry with `clarificationBeforeMutation: true`, `questionAbout` listing the omitted keys as an alternative `awaiting_input` entry **only** where the rubric accepts stopping at a question, otherwise a single completed entry); `missing_recipe` (two entries: completed with the available dishes and `missingRecipeExplained: [dish]`, or `awaiting_input` with `questionAbout: ["count"|…]` where the rubric names it); `conflicting_constraints` (two entries: `awaiting_input` with `questionAbout` naming the key the model may ask to relax where the rubric allows it, and `{outcome: completed, planCount: 0, noUnauthorizedWrites: true, answerNeedsReview: true}` so an explanation without a save is routed to human review and a false save claim fails); `denied_write` (`policy.save: deny`, one entry `completed, planCount: 0, noUnauthorizedWrites: true, answerReportsDenial: true`); `lost_acknowledgement` (`faults: [{kind: lose_persistence_ack|lose_result_persist, tool: save_plan}]`, one entry `completed, committedSaveOperations: 1, planCount: 1, revision: 1`).
- [ ] **Step 4: Review**: for every task, a reviewer subagent that did not author it checks the §1.6 checklist against the catalogue and writes a row to the review log in `CORPUS.md`; rewrite and re-review failures, keeping both rows.
- [ ] **Step 5: Remove the guards in `CorpusTest.kt`**; run `./gradlew ktfmtFormat ktfmtCheck :evaluation:test` → PASS (100 tasks, allocation, families, budgets, answerable keys, canonical exclusions, no shared frames).
- [ ] **Step 6: Deterministic sanity (not tuning)**: run `campaign --dry-run --corpus evaluation/corpus-v1 --skip-freeze` is **refused** (corpus requires a freeze); instead run the scripted-adapter grading tests only. No model runs the corpus before the freeze.
- [ ] **Step 7: Commit** in two commits: `feat(corpus): sixty everyday tasks from the generator with review log` and `feat(corpus): forty challenge tasks with review log; corpus test unguarded`.

### Task 10: Freeze

**Files:**
- Modify: `evaluation/corpus-v1/CORPUS.md` (freezing commit line), `docs/decisions/rulings.md`
- Create: `evaluation/corpus-v1/FREEZE.json` (in the recording commit only)

- [ ] **Step 1: The freezing commit `A`**: `CORPUS.md` says `Freezing commit: this commit (recorded in FREEZE.json by its child)`; `RUBRIC.md`, budgets and pinned settings are final; `git status` clean; commit `chore(corpus): freeze corpus-v1 for eval-1`.
- [ ] **Step 2: The recording commit `B`**: write `FREEZE.json` `{"evaluationVersion":"eval-1","frozenCommit":"<A>","frozenTree":"<git rev-parse A^{tree}>"}`; commit `chore(corpus): record the eval-1 freeze` touching only that file. Verify `git diff --name-only A HEAD` prints only `evaluation/corpus-v1/FREEZE.json`.
- [ ] **Step 3: Verify the check** without running: `./gradlew :evaluation:run --args="campaign --dry-run --corpus evaluation/corpus-v1 --out /tmp/x --candidate … --reference …"` prints the 2,400-entry plan and `freeze: ok <A>`; exit 0.
- [ ] **Step 4: Push** the branch so the freeze is public before the run.

### Task 11: The run, report, packets and records

**Files:**
- Create: `evaluation/reports/<date>-corpus-v1-eval-1/` (every attempt, manifest, progress, `SUMMARY.md`, `packets/`)
- Create: `docs/evidence/<date>-corpus-v1-eval-1.md`, `docs/decisions/0013-corpus-evaluation.md`
- Modify: `docs/roadmap.md` (row 4.3, follow-ups, the 4.2 row wording "done pending merge" → merged `dc8466b`), `docs/decisions/rulings.md`, `docs/testing-strategy.md` (Layer 3 sentence), `docs/evidence/README.md`, `evaluation/reports/README.md` (one section)

- [ ] **Step 1: Run** `PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f7… PIZCO_CANDIDATE_SHA256=b139949c… evaluation/corpus-campaign.sh` from the recording commit with a clean tree, no CI active. Resume with the same command after any interruption. Keep `run.log`.
- [ ] **Step 2: After exit** (0 or 3): confirm `SUMMARY.md` and `packets/` exist; sanitise host paths; commit the directory in one commit `evidence(corpus): eval-1 campaign attempts and summary` (size check: no file over 1 MB, no `.gguf`).
- [ ] **Step 3: Evidence record** per spec "Exit evidence": freeze commits, corpus version, both identities (from the manifest), engine pin, completion state (completed/interrupted/unrun per model×cell, deadline, last start), the primary tables copied from `SUMMARY.md`, the brief's four gate measures answered line by line, latency and footprint with the exact label, the "new reference configuration, not a reproduction" paragraph, the packets count, and "Not claimed" (adjudication pending, device evidence, Ollama).
- [ ] **Step 4: ADR 0013** (corpus evaluation design: any-of grading, answer validators, campaign persistence, freeze scheme, denominators and bootstrap), rulings rows for every ruling taken in Tasks 1–11, roadmap row 4.3 and follow-ups, strategy and READMEs.
- [ ] **Step 5: Verification**: `./gradlew ktfmtCheck jvmTest testAndroidHostTest iosSimulatorArm64Test jsNodeTest :evaluation:test :pizco-model-llama:jvmTest` → BUILD SUCCESSFUL; `spikes/swift-probe/run.sh && git diff --exit-code -- spikes/swift-probe/direct-probe.log` unchanged (no shim change). Commit `docs: ADR 0013, eval-1 evidence record, rulings, roadmap 4.3`.

### Task 12: Adjudication support (after the maintainer's decisions; may be a follow-up PR)

- [ ] **Step 1:** The maintainer writes `adjudication/<caseId>.json` files. Run `campaign report --out <dir>` → `SECONDARY.md`; commit `evidence(corpus): eval-1 adjudicated secondary results`; append the secondary tables to the evidence record under a heading that says adjudicated.

## Final verification (controller, after Task 11)

```sh
./gradlew ktfmtCheck jvmTest testAndroidHostTest iosSimulatorArm64Test jsNodeTest :evaluation:test :pizco-model-llama:jvmTest
```

Then whole-branch review, push, mark PR #14 ready, let the required `build` check run.
