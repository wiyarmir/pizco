# Milestone 4.4 — Search-contract alignment and small-model viability — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.
>
> **Execution method: subagent-driven** (the maintainer's standing instruction; do not ask). A fresh implementer subagent per task, a fresh reviewer subagent between tasks, a whole-branch review at the end. Codex is the approver at every checkpoint named **CX-n** below; the maintainer is never asked anything. The corpus-v2 author, reviewer and overlap-reviewer roles (Tasks 20–21) are *not* implementer subagents: they receive only the dispatch prompts of those tasks, never this plan.

**Goal:** Fix and test `search_recipes`'s semantics, compare the wording (A), recovery-feedback (B) and tag-matching (C) contracts, and conditionally A+B, against the current contract A0 on a corpus-graded copy of the 14 development tasks under a pre-registered rule, ship the selected contract to every consumer, and measure it once on a fresh frozen 100-task corpus-v2 against a pre-declared viability gate.

**Architecture:** The harness prerequisites land first (five explicit budgets, the adapter failure code, three contract identities, an append-only stop record, a fixed infrastructure-retry policy with a resolved/complete rule, selected-plan exclusion grading, corpus-v2 rules). The arms live in `examples/shared-domain` behind a temporary `SearchContract` parameter, so the experiments run the code that ships; `campaign` gains a contract plan factor, `ARMS.md`/`campaign select`, a never-scored smoke mode and an exploratory replay mode. Shipping removes the parameter and the losing arms; corpus-v2 is authored by isolated blind roles, frozen by the M4.3 two-commit scheme, and run as `eval-2`.

**Tech Stack:** Kotlin 2.4 Multiplatform (`examples/shared-domain`: JVM, Android, iOS, JS), Kotlin/JVM (`evaluation`), kotlinx.serialization, coroutines, kotlin-test on JUnit 5, `pizco-model-llama` (llama.cpp b10978, unchanged shim), bash (`evaluation/corpus-campaign.sh`), `codex-cli 0.166.0` as approver and adjudicator.

**Spec:** `docs/superpowers/specs/2026-11-26-m4-4-search-contract-design.md` (approved by codex in the maintainer's stead, recorded at `cd31ef1` with R-345). It reuses M4.3 by reference: `docs/superpowers/specs/2026-11-04-m4-3-held-out-corpus-design.md` §1, §4, §5.2, §6.4, §7, §8 and ADR 0013. Executors read both specs; section numbers below (§n) are the M4.4 spec's unless prefixed "M4.3".

## Global Constraints

- Branch `m4-4-search-contract` (cut from `main` at `1ed0c69`, PR #16 merged; its first commit `cd31ef1` holds the spec, R-345 and roadmap row 4.4). One PR for the milestone; the eval-2 adjudication alone may land in a follow-up PR (spec Status). Conventional-commit subjects, no AI-attribution trailers of any kind, never reply to PR comments or reviews.
- Every task passes `./gradlew ktfmtCheck jvmTest :evaluation:test` (and `:pizco-model-llama:jvmTest` when it touches that module). Tasks that touch `examples/shared-domain` or `pizco-model-llama` main sources also pass `./gradlew testAndroidHostTest iosSimulatorArm64Test jsNodeTest :examples:shared-domain:jsBrowserTest`, and shared-domain changes pass `examples/browser/build.sh`.
- **ktfmt:** run `./gradlew ktfmtFormat` as its own invocation first, then the verification command that starts with `ktfmtCheck`. Never put `ktfmtFormat` and `ktfmtCheck` in one Gradle invocation.
- Tests assert domain effects (attempt files, `progress.json`, `runner.jsonl`, repository state, ledger, invocation counts, rendered prompts), not only text.
- Rulings taken during the build go to `docs/decisions/rulings.md`, numbered from **R-346** in the order taken; observations that contradict this plan or the spec go to the spec's findings log and this plan's findings log; follow-ups to `docs/roadmap.md`. Never publish a command in a doc that was not run.
- Never modified: `evaluation/tasks/`, `evaluation/corpus-v1/` (tasks, `FREEZE.json`, `CORPUS.md`, `RUBRIC.md`, `INGREDIENTS.md`), `evaluation/reports/2026-11-25-*` and every September report, `DinnerInstructions.SYSTEM`, `recipes-v1` (`Recipes.kt`), the native shim ABI (`native/pizco_llama.h`), the engine pin b10978.
- Pinned for every campaign: candidate `~/models/Qwen3-1.7B-Q4_K_M.gguf` SHA-256 `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`; reference `~/models/Qwen3.8-27B-Q4_K_M.gguf` SHA-256 `e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520`; `nCtx` 4096, `nBatch` 512, temperature 0.2, top-p 0.95, each model's embedded template, thinking suppressed as pinned; seed base 1; budgets `maxTurns` 13, `maxToolCalls` 12, `wallDeadlineMillis` 90000, `maxRepairs` 1, `maxOutputTokens` uncapped, all five stated.
- **No tuning.** Arm A's wording and B's and C's descriptions are written once in Task 6 and frozen by the pre-registration commit (Task 14); nothing is revised in response to a smoke or a result. Nothing in the pre-registration changes after batch 1 starts. From selection (Task 17) on, no prompt, driver, classifier, budget, sampling or contract change is made except shipping the selected contract unchanged (Task 19).
- **Machine discipline (the self-hosted CI runner is this Mac).** Before every model run: `zsh docs/evidence/2026-11-25-corpus-reference-preflight/waitidle.sh` exits 0 (it polls `pgrep -f Runner.Worker` until empty); the tree is clean except the campaign's own `--out` directory (`git status --porcelain -- . ":(exclude)$OUT"` prints nothing; a fresh start with no `$OUT` yet is simply a clean tree); the launcher is built with `./gradlew -q :evaluation:installDist` and runs as `evaluation/build/install/evaluation/bin/evaluation` (never `./gradlew :evaluation:run` for a campaign: Gradle masks exit 3); `shasum -a 256` of both GGUFs prints the pinned hashes. While a model run is active: no push, no `build.sh`, no Gradle build, no commit. A long run is started detached, writing `>> "$OUT/run.log" 2>&1`, followed by `echo "exit $?" >> "$OUT/run.log"`, and waited on with an until-loop on that line; `corpus-campaign.sh` (Task 23) tees its own `run.log`, so it is waited on through a wrapper file outside the repository instead.
- **Commit ordering.** A campaign directory is committed alone, sanitised (`$HOME` replaced by `~` in every file; `grep -rl "$HOME" "$OUT"` then prints nothing; no file over 1 MB, no `.gguf`), before any record that cites it. The freeze is two commits (Task 22). Nothing is committed between the eval-2 recording commit and the end of eval-2.
- **Codex checkpoints.** Each CX-n step writes a prompt to `$SCRATCH/cx-<n>-prompt.md` (`$SCRATCH` is the session scratchpad, outside the repo) naming the artefacts by path, quoting the spec sections and acceptance criteria that apply, and ending "Reply with your findings, then exactly one final line: `VERDICT: APPROVED` or `VERDICT: CHANGES REQUIRED`." It runs `.claude/codex-review.sh "$SCRATCH/cx-<n>.md" < "$SCRATCH/cx-<n>-prompt.md"`, or, when that wrapper is absent, `source ~/.nvm/nvm.sh && nvm use stable >/dev/null && codex exec -s read-only -C /Volumes/sourcecode/pizca --color never -o "$SCRATCH/cx-<n>.md" - < "$SCRATCH/cx-<n>-prompt.md"`. Anything but `VERDICT: APPROVED` is a review: verify each finding, fix, re-run the checkpoint; every fix wave after an approval gets its own pass. The approved decision is recorded as a ruling ("codex, in the maintainer's stead, CX-n, <date>") in the same commit as the artefact.

## Review Focus

Inputs the spec implies that no task's tests would otherwise exercise, most likely first, each pinned by the named test in its owning task:

1. A resume of a multi-contract campaign whose `--contracts` list was reordered (`A,A0` for `A0,A`), which would silently re-pair attempts — `CampaignStoreTest.resumeWithReorderedContractsIsRefused` (Task 7).
2. A retry execution killed mid-flight, leaving a `.retry-<n>` stem beside an `.interrupted-<n>` stem for one entry — `CampaignRunnerTest.anInterruptedRetryIsQuarantinedAndTheNextResumeCountsBothRetryAndInterruption` (Task 3).
3. Smoke started records spread over quarantined, retried and live stems in several run directories, any of which a naive count misses — `SmokeModeTest.startedRecordsCountRetriesAndInterruptionsAcrossRuns` (Task 9).
4. A `--dry-run`, which must write nothing, appending a `runner.jsonl` start line — `CampaignCliTest.dryRunAppendsNoRunnerLine` (Task 2).
5. An empty-string or upper-case `query` (`""` is a substring of everything; `"QUICK"` must match the `quick` tag under C) — `SearchArmBTest.anEmptyStringQueryMatchesEverythingAndCarriesNoHint`, `SearchArmCTest.upperCaseTagQueryMatchesCaseInsensitively` (Task 6).

## File map

| area | files (created or changed) | responsibility |
|---|---|---|
| budgets, records | `evaluation/.../Scenario.kt`, `live/Records.kt`, `campaign/AttemptExecutor.kt` | five budgets, adapter code, `graded` |
| campaign store and runner | `campaign/CampaignRecords.kt`, `CampaignStore.kt`, `CampaignRunner.kt`, new `RunnerLog.kt` | stop record, retries, resolved/complete |
| contracts | new `examples/shared-domain/.../dinner/SearchContract.kt`, `ToolIdentity.kt`; `DinnerTools.kt`, `DinnerService.kt`; new `evaluation/.../campaign/Contracts.kt` | arms, identities |
| plan factor and reports | `CampaignPlan.kt`, `CampaignCli.kt`, `CampaignReport.kt`, `CampaignStats.kt`, new `Arms.kt`, `Mechanism.kt`, `Smoke.kt` | `--contracts`, `ARMS.md`, `campaign select`, smoke and exploratory modes, viability |
| corpus rules | `Predicates.kt`, `corpus/Corpus.kt`, new `corpus/CorpusRules.kt`, `corpus/Overlap.kt` | selected-plan exclusions, M4.4 task rules, signatures, overlap reference |
| task sets | new `evaluation/corpus-v2/`, `evaluation/development-v2/`, `evaluation/smoke-v1/` | corpus-v2, development copy, smoke set |
| engine | `pizco-model-llama/src/jvmAndAndroidMain/.../LlamaEngine.kt`, `evaluation/.../live/LlamaLive.kt`, `live/LiveRunner.kt` | rendered-prompt check for smokes |
| script | `evaluation/corpus-campaign.sh` | corpus and version as required inputs |

Paths abbreviated `evaluation/.../` are under `evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/`; tests under `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/`. Shared-domain sources are under `examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/`, its tests under `src/commonTest/...` and `src/jvmTest/...` of the same package.

---

## Phase 1 — Prerequisites (spec §1, §2.7, §4 mode, §7 script). No model runs.

### Task 1: Five explicit budgets, the adapter failure code, historical hashes

**Files:**
- Modify: `evaluation/.../Scenario.kt:83-95` (`ScenarioBudgets`)
- Modify: `evaluation/.../live/Records.kt:105-110` (`BudgetRecord`), `:203-245` (`AttemptRecord`)
- Modify: `evaluation/.../campaign/AttemptExecutor.kt` (`record(...)` writes the code it already receives)
- Modify: `evaluation/.../campaign/CampaignCli.kt:151` (`BUDGETS_FORMAT`), `:166-187` (`parseBudgets`), `:345` (manifest `budgets`)
- Modify: `evaluation/.../campaign/CampaignReport.kt:37-40` (budgets line) and a new "Adapter failure codes" section
- Modify: `evaluation/build.gradle.kts` (declare as test inputs every file these tests read: the three `evaluation/reports/2026-11-25-*/campaign.json` files, `evaluation/reports/2026-11-25-corpus-v1-eval-1/attempts/01-quick-trio-for-two/r1/candidate-all-constrained.json`, and the `evaluation/tasks` directory; `corpus-v1` is already an input)
- Test: new `ScenarioBudgetsTest.kt`, new `campaign/HistoricalCompatibilityTest.kt`; `campaign/AttemptExecutorTest.kt`, `campaign/CampaignCliTest.kt`, `campaign/CampaignStoreTest.kt`, `campaign/CampaignReportTest.kt`

**Interfaces:**
- Produces: `@Serializable(with = OutputTokenLimitSerializer::class) sealed interface OutputTokenLimit { data object Uncapped; data class Capped(val tokens: Int) }` in `Scenario.kt`; JSON form is the string `"uncapped"` or a positive integer; anything else is a `SerializationException`.
- Produces: `ScenarioBudgets(maxTurns: Int = 8, maxToolCalls: Int = 8, wallDeadlineMillis: Long = 60_000, maxRepairs: Int? = null, maxOutputTokens: OutputTokenLimit? = null)`; a null field means **not stated**. `toBudgets()` passes stated values (`Uncapped` → `null`, `Capped(n)` → `n`) and falls back to `Budgets()` defaults for not-stated ones.
- Produces: `BudgetRecord(maxTurns, maxToolCalls, wallDeadlineMillis, maxRepairs: Int? = null, maxOutputTokens: OutputTokenLimit? = null)`, `fun ScenarioBudgets.record(): BudgetRecord`, `fun BudgetRecord.line(): String`; `const val NOT_RECORDED = "not recorded"`, `` const val UNCAPPED_LABEL = "uncapped (bounded by `nCtx` 4096 and `wallDeadlineMillis`)" `` in `live/Records.kt`.
- Produces: `AttemptRecord.adapterFailureCode: String? = null` (the message is never recorded).
- Produces: `--budgets maxTurns=<n>,maxToolCalls=<n>,wallDeadlineMillis=<n>,maxRepairs=<n>,maxOutputTokens=<n|uncapped>`; all five keys required.

- [ ] **Step 1: Write the failing tests.**
  - `ScenarioBudgetsTest.statedUncappedAndNotStatedDecodeApart`: `{"maxOutputTokens":"uncapped"}` → `OutputTokenLimit.Uncapped`; field absent → `null`; `256` → `Capped(256)`.
  - `ScenarioBudgetsTest.zeroNegativeOrUnknownOutputLimitIsRefused`: `0`, `-1`, `"none"` each throw `SerializationException`.
  - `ScenarioBudgetsTest.toBudgetsPassesStatedValuesThrough`: `ScenarioBudgets(13, 12, 90_000, 1, Uncapped).toBudgets()` has `maxRepairs == 1`, `maxOutputTokens == null`, `wallDeadline == 90.seconds`; with `Capped(256)` → `maxOutputTokens == 256`.
  - `ScenarioBudgetsTest.notStatedFallsBackToCoreDefaultsAtRunTime`: `ScenarioBudgets(13, 12, 90_000).toBudgets().maxRepairs == Budgets().maxRepairs`.
  - `ScenarioBudgetsTest.aLegacyBudgetReencodesByteIdentically`: `{"maxTurns":13,"maxToolCalls":12,"wallDeadlineMillis":90000}` decoded and re-encoded with `PizcoJson` is the same string.
  - `ScenarioBudgetsTest.notStatedPrintsNotRecordedNeverTheDefault`: `BudgetRecord(13, 12, 90000).line() == "maxTurns 13, maxToolCalls 12, wallDeadlineMillis 90000, maxRepairs not recorded, maxOutputTokens not recorded"`; `BudgetRecord(13, 12, 90000, 1, Uncapped).line()` ends `"maxRepairs 1, maxOutputTokens $UNCAPPED_LABEL"`.
  - `HistoricalCompatibilityTest.corpusV1HashIsUnchanged`: `corpusHash(CorpusFiles.loadAll(corpus-v1)) == "e7580d01a31e48370727480944f403ac1abd50f88cae2afc51a339dda854ecca"`, equal to `evaluation/reports/2026-11-25-corpus-v1-eval-1/campaign.json`'s `corpusHash`.
  - `HistoricalCompatibilityTest.developmentBenchmarkHashesAreUnchanged`: `corpusHash(ScenarioFiles.loadAll(tasks).filterNot { it.heldOut }) == "bbd213a5025cab7e8cc073c8c8fc850aa3f01ef4d89d7b80c314e95e75b7e5f3"`, equal to both `2026-11-25-development-benchmark-eval-1*/campaign.json` values.
  - `HistoricalCompatibilityTest.legacyManifestAndAttemptDecodeWithNewFieldsNotRecorded`: eval-1's `campaign.json` decodes with `budgets.maxRepairs == null` and `budgets.line()` containing `"maxRepairs not recorded"`; `attempts/01-quick-trio-for-two/r1/candidate-all-constrained.json` decodes with `record.adapterFailureCode == null`.
  - `AttemptExecutorTest.aScriptedAdapterFailureRecordsItsCode`: a scripted adapter emitting `ModelEvent.Failed` with code `llama_deadline` → `record.adapterFailureCode == "llama_deadline"`, disposition as `disposition(...)` computes today. `AttemptExecutorTest.aSuccessRecordsNoAdapterCode` → `null`.
  - `CampaignCliTest.budgetsOverrideTakesAllFiveFields`: `--budgets maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000,maxRepairs=1,maxOutputTokens=uncapped` → manifest `budgets == BudgetRecord(13, 12, 90000, 1, Uncapped)` and every task runs with them; `aThreeFieldBudgetsOverrideIsRefused` (exit 2, message names the five-key format). Update `budgetsOverrideIsAppliedToEveryTaskAndRecordedInTheManifest` to the five-key form.
  - `CampaignStoreTest.resumeWithADifferentMaxRepairsIsRefused`: `verifySame` with `maxRepairs` 2 against 1 → `IllegalArgumentException` naming `budgets`.
  - `CampaignReportTest.budgetsLinePrintsAllFive` and `adapterCodeTableCountsPerModelAndCell` (two candidate `all/constrained` records with `llama_deadline` → that row reads 2; a cell with none reads 0).
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*ScenarioBudgetsTest*' --tests '*HistoricalCompatibilityTest*' --tests '*AttemptExecutorTest*' --tests '*CampaignCliTest*' --tests '*CampaignStoreTest*' --tests '*CampaignReportTest*'` → FAIL (unresolved references).
- [ ] **Step 3: Implement** the types and signatures above; `runCampaign` builds the manifest `budgets` with `budget.record()`; `SUMMARY.md` prints `- budgets: ${manifest.budgets.line()}` and an "Adapter failure codes" table `| model | cell | code | attempts |` beside the disposition counts. The two `HistoricalCompatibilityTest` hash tests must pass with **no** change to the hash function; if either fails, diagnose (AGENTS.md) and report, never adjust the expected value.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 5: Commit** `feat(evaluation): state maxRepairs and maxOutputTokens, record the adapter failure code`.

### Task 2: Append-only stop record

**Files:**
- Create: `evaluation/.../campaign/RunnerLog.kt`
- Modify: `evaluation/.../campaign/CampaignRecords.kt:43-51` (`Progress`), `CampaignStore.kt:129-157` (`progress()`), `CampaignRunner.kt:37-80` (`run`)
- Modify: `evaluation/build.gradle.kts` (declare `evaluation/reports/2026-11-25-corpus-v1-eval-1/progress.json`, read by `historicalProgressDecodesIdentically`, as a test input)
- Test: new `campaign/RunnerLogTest.kt`; `campaign/CampaignRunnerTest.kt`, `campaign/CampaignCliTest.kt`

**Interfaces:**
- Produces: `@Serializable sealed interface RunnerEvent { @SerialName("start") data class Start(val invocation: String, val runnerStartedAt: Long); @SerialName("stop") data class Stop(val invocation: String, val stoppedAt: Long, val reason: StopReason) }`; `@Serializable enum class StopReason { complete, deadline, error }` (Task 9 adds `bound`). One compact JSON object per line in `<root>/runner.jsonl`.
- Produces: `class RunnerLog(root: Path) { fun start(invocation: String, at: Long); fun stop(invocation: String, at: Long, reason: StopReason); fun read(): RunnerLogContents }`; each write opens with `CREATE, APPEND`, writes one line and forces it to disk; no line is ever rewritten. `data class RunnerLogContents(val stops: List<StopRecord>, val truncatedLastLine: Boolean)`; `@Serializable data class StopRecord(val invocation: String, val runnerStartedAt: Long, val stoppedAt: Long?, val reason: StopReason?)`.
- Produces: `Progress` gains `lastAttemptFinishedAt: Long? = null`, `stops: List<StopRecord>? = null`, `runnerLogTruncated: Boolean? = null`; `finishedAt` keeps its meaning.
- Produces: `CampaignRunner.run(invocation: String = UUID.randomUUID().toString()): Progress` appends `start` before reading the plan, and `stop` on exit: `complete` when it reached the end of the plan, `deadline` when the deadline stopped it (including a resume that started at or after the deadline and ran nothing; `stoppedAt` is the runner's `now()` at that point, never an attempt's time), `error` when an exception leaves `run` (rethrown). Cancellation writes nothing. `complete` means the plan was exhausted, not that every entry is resolved (Task 3).

- [ ] **Step 1: Write the failing tests** (injected `now`):
  - `RunnerLogTest.aCompleteRunAppendsOneStartAndOneCompleteStop`: two lines; `progress.stops == [StopRecord(id, t0, t1, complete)]`.
  - `CampaignRunnerTest.aDeadlineStopMidCampaignRecordsDeadlineAndItsInstant`: deadline passed after two attempts → stop `deadline`, `stoppedAt == now()` at the check, `lastAttemptFinishedAt == ` the second record's `finishedAt`, and `finishedAt == null`.
  - `CampaignRunnerTest.aResumeStartedAfterTheDeadlineRecordsADeadlineStopAndNoNewFinalRecord`: no new `<stem>.json`; a second start/stop pair with reason `deadline`.
  - `RunnerLogTest.aKilledInvocationLeavesAStartWithoutAStopKeptThroughALaterResume`: a hand-written `start` line, then a complete run → `stops[0].stoppedAt == null && stops[0].reason == null`, `stops[1].reason == complete`, first line's bytes unchanged.
  - `RunnerLogTest.aTruncatedLastLineIsReportedNotRepaired`: append `{"type":"stop","invo` → `runnerLogTruncated == true`, file bytes unchanged after `writeProgress()`.
  - `RunnerLogTest.historicalProgressDecodesIdentically`: `evaluation/reports/2026-11-25-corpus-v1-eval-1/progress.json` decodes, and re-encoding with `ReportJson` reproduces the file's bytes.
  - `CampaignCliTest.dryRunAppendsNoRunnerLine` (Review Focus 4): `campaign --dry-run …` → no `runner.jsonl` under `--out`.
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*RunnerLogTest*' --tests '*CampaignRunnerTest*' --tests '*CampaignCliTest*'` → FAIL.
- [ ] **Step 3: Implement** `RunnerLog` and the `run` changes; `CampaignStore.progress()` fills the three new fields from `runner.jsonl` and the final records. `progress.json` stays a derived view (it is rewritten after every attempt; `runner.jsonl` is the record).
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 5: Commit** `feat(evaluation): append-only runner start and stop record`.

### Task 3: Infrastructure-failure policy and the completeness rule

**Files:**
- Modify: `evaluation/.../campaign/CampaignStore.kt` (retire, list and count retries; `progress()`), `CampaignRunner.kt` (retry loop), `CampaignRecords.kt` (`Progress`), `CampaignStats.kt:20-50` (`Obs.retries`), `CampaignReport.kt` (flag, counts, retry list)
- Test: `campaign/CampaignRunnerTest.kt`, `campaign/CampaignStoreTest.kt`, `campaign/CampaignReportTest.kt`

**Interfaces:**
- Consumes: `Disposition`, `EntryState`, `CampaignAttempt.replaces` (existing).
- Produces: `const val MAX_INFRASTRUCTURE_RETRIES = 2`; `fun CampaignStore.retireForRetry(entry: PlanEntry): String` (moves `<stem>.json`, `<stem>.started.json`, `<stem>.events.jsonl` to `<stem>.retry-<n>.*`, `n` from 1, events log first as in `quarantineInterrupted`; returns the stem); `fun CampaignStore.priorRetries(entry: PlanEntry): List<String>` (ascending).
- Produces: in `CampaignRunner.run`, an entry whose counting record has disposition `INFRASTRUCTURE_FAILURE` and fewer than 2 prior retries is retired and re-executed immediately with the same seed, but only after passing the same deadline check as any execution (and, from Task 9, `startGuard`); a retry blocked by either leaves the entry unresolved (`infrastructure_failure`). The replacement's `replaces` lists every prior interruption and retry stem. `HARNESS_DEFECT` is never retried. Resume continues the same rule.
- Produces: `@Serializable enum class Unresolved { infrastructure_failure, harness_defect, unsupported_capability, interrupted, unrun }`; `Progress` gains `resolved: Map<String, Int>? = null`, `unresolved: Map<String, Map<Unresolved, Int>>? = null`, `retries: Map<String, Int>? = null`, `complete: Boolean? = null`. An entry is resolved only when its counting record is a `MODEL_OUTCOME`; `complete == true` only when every planned entry is resolved. `completed` keeps today's meaning; `campaignExitCode` is unchanged.
- Produces: `Obs.retries: Int`; `SUMMARY.md` prints the complete flag and the resolved / planned and unresolved-by-cause counts per model × cell beside every rate as **additive** lines only — a sibling "Resolution" table with the same scope rows directly under each rate table, and a separate `complete: yes|no` line — and a "Retries" list (`<stem>: retry-1, retry-2 → <final disposition>`).

- [ ] **Step 1: Write the failing tests** (scripted executor returning the named dispositions):
  - `CampaignRunnerTest.anInfrastructureFailureIsRetriedTwiceWithTheSameSeedAndKept`: three infrastructure results → three executions, every `seed == entry.seed`; files `<stem>.retry-1.json`, `<stem>.retry-2.json` and the final `<stem>.json` exist; `progress.unresolved[key][infrastructure_failure] == 1`, `complete == false`.
  - `CampaignRunnerTest.aRetryThatSucceedsResolvesTheEntryAndRecordsReplaces`: infrastructure then model outcome → `replaces == ["<stem>.retry-1"]`, `resolved[key] == 1`, `complete == true`.
  - `CampaignRunnerTest.aHarnessDefectIsNeverRetried`: one execution; `unresolved[key][harness_defect] == 1`.
  - `CampaignRunnerTest.aRetryBlockedByTheDeadlineLeavesTheEntryUnresolved`: an infrastructure result finishing after the stored deadline → no retry starts, `retry-1` absent, `unresolved[key][infrastructure_failure] == 1`, stop reason `deadline`.
  - `CampaignRunnerTest.aResumeContinuesRetriesUpToTheBound`: stop after the first infrastructure result; resume → exactly two more executions.
  - `CampaignRunnerTest.anInterruptedRetryIsQuarantinedAndTheNextResumeCountsBothRetryAndInterruption` (Review Focus 2): infrastructure result, retry-1 started and never completed; resume → the live retry is quarantined as `<stem>.interrupted-1.*`, the next execution's `replaces == ["<stem>.interrupted-1", "<stem>.retry-1"]` (sorted), and the retry bound counts only retries (one more allowed).
  - `CampaignStoreTest.anInfrastructureFinalRecordCountsAsCompletedButNotResolved`: `completed[key] == 1`, `resolved[key] == 0`, `complete == false`.
  - `CampaignReportTest.summaryPrintsCompleteFlagAndUnresolvedCountsBesideEveryRate` (on `TwoTaskCampaign`: `complete: no`, task `b` candidate's "Resolution" row shows 1 infrastructure, 1 interrupted, and every pre-existing rate row and the "completion state:" line are byte-identical to the output before this task), and `summaryListsEveryRetry`.
- [ ] **Step 2: Run** the three suites → FAIL.
- [ ] **Step 3: Implement.** The retry loop wraps the existing `execute(entry, ordinal, replaces)` call; `priorInterruptions` and `priorRetries` together feed `replaces`. The complete flag and the resolved/unresolved counts are rendered only as additive lines: a sibling "Resolution" table with the same scope rows directly under each rate table, and a separate `complete:` line. Every existing rate row and the existing "completion state:" line stay byte-stable (Task 13's `comm` check depends on it).
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 5: Commit** `feat(evaluation): bounded same-seed retries of infrastructure failures and the resolved/complete rule`.

### Task 4: Selected-plan exclusions and the corpus-rule library

**Files:**
- Modify: `evaluation/.../Predicates.kt:134-167` (`excludesIngredients`), `corpus/AcceptableGrading.kt:73` (its call)
- Modify: `evaluation/.../Scenario.kt:17-43` (`Scenario.constraints`, new `RequestConstraints`), `:137-143` (`ScenarioFiles.load`), `corpus/Corpus.kt:16-33` (`CorpusFiles.loadAll`)
- Create: `evaluation/.../corpus/CorpusRules.kt`, `evaluation/.../corpus/Overlap.kt`
- Create: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/corpus/OverlapReferenceGenerator.kt` (test scope, `@EnabledIfSystemProperty(named = "overlap.generate", matches = "true")`)
- Modify: `evaluation/build.gradle.kts` (forward `overlap.generate`)
- Test: `PredicateTest.kt`, `corpus/CorpusSchemaTest.kt`, new `corpus/CorpusRulesTest.kt`, new `corpus/OverlapTest.kt`

**Interfaces:**
- Produces: `Grading.excludesIngredients(expected: Expectation, observed: Observed, ingredients: IngredientMap): PredicateResult` — evaluates `expected.excludesIngredients` against the plan `selectPlan(expected, observed)` returns (the plan the other plan predicates read); a failed selection is VIOLATED with the selection message.
- Produces: `ScenarioFiles.load(path: Path, graded: Boolean = true)` and `CorpusFiles.loadAll(dir: Path, graded: Boolean = true)`: graded requires exactly one of `expected`/`acceptable` (today's rule); `graded = false` requires neither (the smoke set). Both refuse any entry whose `missingRecipeExplained` is an empty list: `IllegalArgumentException("task <id>: missingRecipeExplained names no dish")`.
- Produces: `object CorpusRules { val M44_BUDGETS: ScenarioBudgets = ScenarioBudgets(13, 12, 90_000, 1, OutputTokenLimit.Uncapped); fun requiresSave(entry: Expectation): Boolean; fun budgetViolations(tasks: List<Scenario>): List<String>; fun revisionViolations(tasks: List<Scenario>): List<String>; fun acceptableViolations(tasks: List<Scenario>): List<String> }`. `requiresSave` is `outcome == completed && ((planCount ?: 0) > 0 || (committedSaveOperations ?: 0) > 0 || committedSequence != null)`; a budget violation is any field not stated or differing from `M44_BUDGETS`; a revision violation is a `requiresSave` entry with `revision == null`.
- Produces: `@Serializable data class RequestConstraints(val tags: List<String> = emptyList(), val exclusions: List<String> = emptyList(), val maxPrepMinutes: Int? = null, val count: Int? = null, val servings: Int? = null, val followUpChange: List<String> = emptyList())` in `Scenario.kt`, and `Scenario.constraints: RequestConstraints? = null` (null is never encoded, so every legacy `corpusHash` is unchanged). It is the **outcome-free constraint metadata**: what the request text asks for (canonical tags, canonical ingredient names or groups to exclude, a preparation ceiling, dinner count, servings, and the names of the fields a follow-up turn changes, from `servings`, `count`, `tags`, `exclusions`, `maxPrepMinutes`), written from the request and reviewed against it, never read from `expected` or `acceptable`. New sets (development copy, smoke set, corpus-v2) carry it in each task file; the immutable prior sets (corpus-v1 and the 20 files of `evaluation/tasks`) get it from the sidecar `evaluation/corpus-v2/PRIOR-CONSTRAINTS.json` (Task 5), a `Map<String, RequestConstraints>` keyed `"<set>/<task id>"` with sets `corpus-v1` and `tasks`.
- Produces: `fun CorpusRules.constraintsViolations(tasks: List<Scenario>): List<String>` (a task without `constraints`, a tag outside `RecipeTags.ALL`, or an exclusion `IngredientMap.resolve` does not know).
- Produces: `@Serializable data class ConstraintSignature(val category: TaskCategory?, val tags: Set<String>, val exclusions: Set<String>, val prepCeiling: Int?, val count: Int?, val servings: Int?, val initialPlans: List<Int>, val followUpChange: Set<String>, val save: SavePolicy, val faults: Set<FaultKind>)` and `object Overlap { fun constraintsOf(task: Scenario, set: String, sidecar: Map<String, RequestConstraints>): RequestConstraints; fun signature(task: Scenario, constraints: RequestConstraints): ConstraintSignature; fun frame(request: String): String; fun signatureCollisions(tasks: List<Scenario>, prior: Map<String, List<Scenario>>, sidecar: Map<String, RequestConstraints>): List<String>; fun frameCollisions(tasks: List<Scenario>, prior: Map<String, List<Scenario>>): List<String>; fun familyDefinitions(corpusMarkdown: String): Map<String, String>; fun reference(prior: Map<String, List<Scenario>>, sidecar: Map<String, RequestConstraints>, definitions: Map<String, String>): String; fun wordShares(tasks: List<Scenario>): WordShares }`; `data class WordShares(val requests: Int, val withTagWord: Int, val withTitleWord: Int)`.
  - `constraintsOf` returns `task.constraints`, else the sidecar entry `"$set/${task.id}"`, else throws `IllegalArgumentException("no constraint metadata for <set>/<id>")`. `signature` takes `category`, `initialPlans` (the sorted recipe counts of `initialState.plans`), `save` (`policy.save`) and `faults` from the task fixture, and `tags`, `exclusions`, `prepCeiling`, `count`, `servings`, `followUpChange` from the constraints. No signature field is read from `expected` or `acceptable`.
  - `frame` is `CorpusTest`'s existing private `frame` moved here unchanged (CorpusTest then calls it).
  - `familyDefinitions` takes, per family id, the text after "`fam-…`: " up to the first `;` of its first review-log note; `reference` renders `OVERLAP.md`: a header stating it holds no outcome, then `| set | task | family | family definition | signature | request |` one row per prior task (request texts joined by " / "). Development and smoke tasks are their own family, defined as "<set> task, category <category>".
  - A tag word is a canonical tag or the tag with `_` replaced by a space or a hyphen; a title word is a lowercase alphabetic token of four or more letters from a `recipes-v1` title; matching is case-insensitive on word boundaries.

- [ ] **Step 1: Write the failing tests.**
  - `PredicateTest.excludesIngredientsGradesTheSelectedPlanNotASeededOne`: initial plan `seeded` holding `salmon-teriyaki` plus a saved clean plan `clean`; entry `planId = "clean", excludesIngredients = ["fish"]` → HOLDS; entry `planId = "seeded"` → VIOLATED; entry without `planId` and two plans → VIOLATED with "ambiguous plan selection".
  - `CorpusSchemaTest.anEmptyMissingRecipeExplainedIsRefusedAtLoad` (message contains the task id); `anUngradedTaskLoadsOnlyWhenNotGraded` (no `expected`/`acceptable` → `load(graded = false)` succeeds, `load()` throws); `anUngradedLoadRefusesATaskThatCarriesAnExpectation`.
  - `CorpusRulesTest.requiresSaveCoversPlanCountCommitsAndSequences`, `aMissingOrNonCanonicalConstraintIsAViolation`, `aNotStatedBudgetFieldIsAViolation`, `aMissingRevisionWhereASaveIsExpectedIsAViolation`, `anAwaitingInputEntryNeedsNoRevision`.
  - `OverlapTest.signatureReadsConstraintsNeverGradingEntries` (a task whose `acceptable` entry says `tags ["vegan"]` while its `constraints` say `["vegetarian"]` → signature `tags == {"vegetarian"}`; a denied-write task whose entry has no tags still gets the constraint tags), `aTaskWithoutConstraintsOrSidecarEntryIsRefused`, `aCandidateCollidesWithASmokeTaskOnItsConstraints` (an ungraded smoke-set task with `constraints {tags [quick], count 2, servings 2}` and a graded candidate of the same category, policy and constraints in other words → one collision naming the smoke task), `aCandidateCollidesWithTheLegacyDeniedWriteRequest` (sidecar `tasks/denied-vegetarian-save` = `{tags [vegetarian], count 3, servings 2}`, the constraints of "Plan three vegetarian dinners for two people" that its expectation does not record; a `denied_write` candidate with `policy.save deny` and those constraints collides; the same candidate with `tags [vegan]` does not), `twoTasksDifferingOnlyInWordingCollide`, `aDifferentServingsValueDoesNotCollide`, `familyDefinitionsReadTheFirstReviewNote` (corpus-v1's `CORPUS.md` → `familyDefinitions["fam-quick-plan"] == "a short quick-tagged plan"`), `theReferenceHoldsNoOutcome` (rendered text contains none of `passed`, `failed`, `human_review`, `completion`, `transcript`, `A0`, `matchesWithoutQuery`), `wordSharesCountTagAndTitleWords` (`"two quick dinners"` → tag word; `"gluten free please"` → tag word; `"curry tonight"` → title word if a `recipes-v1` title contains "curry").
  - `CorpusTest` keeps passing unchanged (frame now from `Overlap.frame`).
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*PredicateTest*' --tests '*CorpusSchemaTest*' --tests '*CorpusRulesTest*' --tests '*OverlapTest*' --tests '*CorpusTest*'` → FAIL.
- [ ] **Step 3: Implement** the signatures above. `OverlapReferenceGenerator.writeTheOverlapReference` (gated) prints `Overlap.wordShares` for corpus-v1 and, once it has tasks, corpus-v2, and writes `evaluation/corpus-v2/OVERLAP.md` from `CorpusFiles.loadAll(corpus-v1)`, `ScenarioFiles.loadAll(tasks)` (all 20) and, once it exists, `CorpusFiles.loadAll(smoke-v1, graded = false)`, with the sidecar `PRIOR-CONSTRAINTS.json` and `familyDefinitions(corpus-v1 CORPUS.md)`.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS (corpus-v1 grades are unchanged by construction: no corpus-v1 task has an initial plan beside an exclusion entry; `CorpusTest` and `HistoricalCompatibilityTest` still pass).
- [ ] **Step 5: Commit** `feat(evaluation): selected-plan exclusion grading and the corpus-v2 rule library`.

### Task 5: corpus-v2 allocation commit (rules before any experiment)

No task file is created here. This commit fixes the rules, the neutral authoring instructions and the outcome-free overlap reference before any experiment result exists (§1.6, §6.1, §6.3).

**Files:**
- Create: `evaluation/corpus-v2/CORPUS.md`, `RUBRIC.md`, `INGREDIENTS.md`, `AUTHORING.md`, `PRIOR-CONSTRAINTS.json`, `OVERLAP.md`
- Modify: `evaluation/src/test/kotlin/es/wiyarmir/pizco/evaluation/corpus/CorpusTest.kt` → split into `CorpusContract.kt` (abstract, the M4.3 rules over `dir`), `CorpusTest.kt` (corpus-v1, extends it, keeps `noRequestSharesASentenceFrameWithADevelopmentTask`) and new `CorpusV2Test.kt`
- Modify: `corpus/RubricTest.kt` (both corpora); create `corpus/AuthoringInstructionsTest.kt`
- Modify: `evaluation/build.gradle.kts` (`corpus2.dir` system property and input dir for `corpus-v2`)

**Interfaces:**
- Consumes: `CorpusAllocation`, `CorpusRules`, `Overlap` (Task 4).
- Produces: `CorpusV2Test` with a committed switch `private const val AUTHORING_COMPLETE = false`; every per-task rule (its own and the inherited `CorpusContract` ones) starts with `assumeTrue(AUTHORING_COMPLETE)`, so the rules stay skipped while tasks are partly present (Task 20's 60-task commit), until Task 21 Step 4 removes the constant and the assumptions. The guard never depends on task presence.

- [ ] **Step 1: Write `CORPUS.md`:** title `# corpus-v2`, purpose (fresh held-out corpus of M4.4 for `eval-2`, catalogue `recipes-v1`), the corpus-v1 allocation table unchanged (everyday 60: straightforward 15, dietary_constraint 15, servings 10, exclusion 10, changed_preference 10; challenge 40: ambiguous 10, missing_recipe 8, conflicting_constraints 8, denied_write 7, lost_acknowledgement 7), the corpus-v1 "Clarification" table unchanged, the family rules (≤ 4 per family, ≥ 35 families, ≥ 3 per category, no family across categories), a "Budgets" table with the five values, "Fresh families" (the four parts of §6.2 verbatim in substance, prior sets named: corpus-v1, the 20 files of `evaluation/tasks/`, the smoke set), the catalogue caveats (`turkey-meatballs` tagged `dairy_free` but lists parmesan; a dairy intolerance stated in words also excludes `cheese`, R-333), an empty "Generation" section, "Request word shares" with the corpus-v1 row filled from `Overlap.wordShares` and a `corpus-v2: (computed at the freeze)` row, an empty "Review log" with header `| task | author | reviewer | exposure | bias check | verdict | note |`, an empty "Overlap review" with header `| family | nearest corpus-v1 | nearest development | nearest smoke | why the problem differs | verdict |`, and `Freezing commit: (not yet frozen)`.
- [ ] **Step 2: Write `RUBRIC.md`:** corpus-v1's rubric with the R-341 clarification in the general rules and in every category line ("unclassifiable" is the automatic driver's limit and the reason a case reaches review, not an adjudication outcome; the adjudicator classifies the question as a careful reader would; a question is success only where an acceptable entry permits it and every other predicate of that entry holds; definite-violation precedence holds; indeterminate only when a careful reader cannot tell what the question asks or the packet lacks the facts). The five phrase lists are byte-identical to corpus-v1's.
- [ ] **Step 3: Write `INGREDIENTS.md`:** a byte copy of corpus-v1's (no group is added: no family exists yet; authors use the existing groups).
- [ ] **Step 4: Write `AUTHORING.md`** (the only instructions the roles receive besides their dispatch prompt): the authoring procedure of M4.3 §1.4 steps 2–5 (generator candidates, hand wording, hand-authored challenge categories, review); the M4.3 §1.6 checklist restated in full; the §6.2 freshness rules and the instruction to name, per family, the nearest prior family or task in each of the three prior sets with a one-sentence reason the underlying problem differs; the bias question for reviewers ("does the request's wording or constraint choice steer toward or away from a particular way of looking up recipes, for example by inserting or avoiding diet or tag words, or by naming or avoiding words from recipe titles?"); an "Initial plans" section giving the complete, neutral shape of an `initialState.plans` entry — `Plan` of `examples/shared-domain/.../Plans.kt`: `planId` (string matching `[a-z0-9-]{1,40}`), `servings` (integer 1–12), `recipeIds` (1 to 7 distinct ids of available `recipes-v1` recipes), `revision` (integer ≥ 1, the revision a later save must pass as `baseRevision`) — with one example; the task file format (`constraints` as defined in `schema/Scenario.kt`, written from the request text alone, `acceptable`, `family`, `category`, the five budgets, its category's `maxInteractions`, `revision` on every entry that requires a save, no `heldOut`, no `expected`, ids `01-…` to `100-…`, everyday `01`–`60`, challenge `61`–`100`); and the rule that rewrites are logged, never overwritten.
- [ ] **Step 4b: Write `PRIOR-CONSTRAINTS.json`** (implementer subagent): one `RequestConstraints` entry per corpus-v1 task (`corpus-v1/<id>`, 100) and per `evaluation/tasks` file (`tasks/<id>`, 20, held-out ones included), written from the request text (`conversation`, `followUpTurns`) only, never copied from `expected` or `acceptable`. A second, fresh reviewer subagent checks every entry against its request text alone and writes a "Prior constraint metadata" section in `CORPUS.md` (`| entry | verdict | note |`); failures are corrected and re-reviewed, both rows kept.
- [ ] **Step 5: Write the failing tests.**
  - `AuthoringInstructionsTest.initialPlanSchemaNamesEveryPlanField` (every element name of `Plan.serializer().descriptor` appears in the "Initial plans" section, with the bounds above).
  - `CorpusV2Test.priorConstraintsCoverEveryPriorTaskExactlyOnce` (keys equal `corpus-v1/<id>` for the 100 and `tasks/<id>` for the 20; unguarded), `priorConstraintsAreCanonical` (`CorpusRules.constraintsViolations` semantics over the sidecar; unguarded), `deniedVegetarianSaveRecordsItsRequestedConstraints` (`tasks/denied-vegetarian-save == RequestConstraints(tags = ["vegetarian"], count = 3, servings = 2)`; unguarded).
  - `AuthoringInstructionsTest.mentionsNoArmSearchBehaviourOrResult`: `AUTHORING.md` (case-insensitive) contains none of `search_recipes`, `query`, `A0`, `arm `, `contract`, `eval-1`, `eval-2`, `completion rate`, `Qwen`, `candidate model`, `reference model`, `R-338`, `matchesWithoutQuery`, `substring`.
  - `RubricTest.theFivePhraseListsOfBothCorporaEqualTheValidatorsConstants`; `RubricTest.corpusV2StatesTheUnclassifiableClarificationInEveryCategory` (each of the ten `### <category>` sections contains "the automatic driver's limit").
  - `CorpusV2Test` (extends `CorpusContract` on `corpus2.dir`): `allocationSumsToOneHundredAcrossTenCategories` (unguarded), `ingredientsAreCorpusV1s` (byte equality, unguarded), `theOverlapReferenceIsCurrent` (unguarded: `OVERLAP.md == Overlap.reference(…)` over the prior sets present in the tree); guarded: `everyTaskStatesTheFiveBudgets` (`CorpusRules.budgetViolations` empty), `everyTaskStatesItsRequestConstraints` (`CorpusRules.constraintsViolations` empty), `revisionWhereASaveIsExpected`, `acceptablePresentExpectedAbsent`, `familyIdsAreDisjointFromCorpusV1`, `noSignatureCollidesWithAnyPriorSet` (`Overlap.signatureCollisions` against corpus-v1 and `evaluation/tasks` through the sidecar and the smoke set through its own `constraints`, each empty), `noFrameSharedWithAnyPriorSetOrWithinTheCorpus`, `wordSharesInCorpusMdAreCurrent`, `everyTaskHasAReviewRowAndEveryFamilyAnOverlapRow`.
- [ ] **Step 6: Generate `OVERLAP.md`:** `./gradlew :evaluation:test --tests '*OverlapReferenceGenerator*' -Doverlap.generate=true` → file written over corpus-v1 and `evaluation/tasks`; paste the command and its date into `CORPUS.md` "Generation". (Task 12 regenerates it with the smoke set.)
- [ ] **Step 7: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS (rules behind `AUTHORING_COMPLETE` skipped).
- [ ] **Step 8: Commit** `feat(corpus): corpus-v2 allocation, rubric with the R-341 clarification, neutral authoring instructions and the outcome-free overlap reference`.

### Task 6: The search-contract arms in `examples/shared-domain`

**Files:**
- Create: `examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/SearchContract.kt`, `ToolIdentity.kt`
- Modify: `DinnerTools.kt:18-34` (`SearchRecipesOutput`), `:70-119` (`SearchRecipesTool`), `:265-276` (`DinnerTools.registry`); `DinnerService.kt:17-36` (`search`)
- Test: new commonTest `SearchArmA0Test.kt`, `SearchArmATest.kt`, `SearchArmBTest.kt`, `SearchArmCTest.kt`, `SearchArmABTest.kt`, `SearchContractsTest.kt`, `ToolIdentityTest.kt`

**Interfaces:**
- Produces: `public enum class SearchMatching { TITLE_OR_INGREDIENT, TITLE_INGREDIENT_OR_TAG }`; `public data class SearchDescriptions(val tool: String, val query: String, val tags: String, val maxPrepMinutes: String, val limit: String)`; `public data class SearchContract(val id: String, val version: Int, val descriptions: SearchDescriptions, val matching: SearchMatching, val feedback: Boolean)`; `public object SearchContracts { val A0; val A; val B; val C; val AB; val ALL: List<SearchContract>; fun byId(id: String): SearchContract? }` with ids `"A0"`, `"A"`, `"B"`, `"C"`, `"A+B"`; versions 1, 1, 2, 2, 2; matching `TITLE_INGREDIENT_OR_TAG` only for C; `feedback` true for B and A+B.
- Produces: `SearchRecipesOutput(val recipes: List<RecipeSummary>, val matchesWithoutQuery: Int? = null, val queryMatchedNothing: Boolean? = null)`; `SearchRecipesTool(service: DinnerService, contract: SearchContract = SearchContracts.A0)` whose `outputSerializer` is `SearchRecipesOutput.serializer()` when `contract.feedback`, otherwise an internal `RecipesOnlyOutputSerializer` delegating to `@Serializable internal data class RecipesOnly(val recipes: List<RecipeSummary>)` (so the output-contract identity of a non-feedback arm carries no hint fields); `DinnerTools.registry(service, clock, decorator = <identity>, contract: SearchContract = SearchContracts.A0)`.
- Produces: `DinnerService.search(query: String? = null, tags: Set<String> = emptySet(), maxPrepMinutes: Int? = null, limit: Int = 5, matching: SearchMatching = SearchMatching.TITLE_OR_INGREDIENT): List<Recipe>`; `DinnerService.countWithoutQuery(tags: Set<String>, maxPrepMinutes: Int?): Int` (available recipes meeting `tags` and `maxPrepMinutes`, before any limit).
- Produces: `public object ToolIdentity { fun inputSchema(spec: ToolSpec): String; fun output(descriptor: SerialDescriptor): String }` — `inputSchema` is `PizcoJson.encodeToString(Schema.Obj.serializer(), spec.inputSchema)`; `output` renders field names, kinds, optionality, nullability and nesting recursively (`{name(o|r,n|nn):KIND,…}` in declaration order, `o`/`r` from `isElementOptional`, `n`/`nn` from the element descriptor's `isNullable`, so a nullable and a non-nullable field with the same optionality render differently; `[element]` for lists, `{key=value}` for maps, an inline value class as its element, `enum(a,b)`), excluding every serial name.
- Hints (B, A+B): emitted only when `query != null` and `recipes` is empty: `matchesWithoutQuery = service.countWithoutQuery(tags, maxPrepMinutes)`, `queryMatchedNothing = matchesWithoutQuery > 0`. Otherwise both fields null, so the JSON is byte-identical to A0's.
- Wording (left to the builder, §2.3–§2.6): A0 keeps today's five strings verbatim. A rewrites the tool and four parameter descriptions to steer tag and time words out of `query`, at version 1, describing the contract accurately. B is A0's five strings plus one sentence in the tool description stating what the two fields mean, in the same factual register. C's `query` description says canonical tags are matched as well. A+B is A's five strings plus B's sentence. No description tells the model to drop, relax or ignore a user constraint. The wording is written once here and frozen at Task 14.

- [ ] **Step 1: Write the failing tests** (these are the pre-registered behaviour tests of §1.3; the pre-registration names them):
  - `SearchArmA0Test.versionOneAndTodaysDescriptions` (the five strings equal today's `DinnerTools.kt` text), `queryMatchesTitleOrIngredientOnly` (`query "quick"`, `tags ["quick"]` → encoded output `{"recipes":[]}`), `outputCarriesNoHintFields`.
  - `SearchArmATest.versionOneSameStructureNewDescriptions` (version 1; the schema with every `description` stripped equals a literal stripped-schema JSON string written in the test; the five descriptions equal A's five literal strings), `sixQueriesReturnTheirLiteralIdLists` (`quick`+`[quick]`, `mushroom`, `paella`, `null`+`[vegan]`, `chicken`+`maxPrep 30`, `veg` each return a literal list of recipe ids, in order).
  - `SearchArmBTest.quickInQueryWithQuickTagHintsTheTenAvailableQuickRecipes` (`recipes` empty, `matchesWithoutQuery == 10`, `queryMatchedNothing == true`), `paellaAloneHintsTwentyTwo` (22, true), `aGenuineNoMatchSaysFalse` (`query "paella"`, `tags ["vegan","spicy"]`, `maxPrepMinutes 1` → 0, false), `noHintWhenRecipesAreReturned` (`query "mushroom"`: the encoded output equals a literal JSON string with no hint field), `noHintWithoutAQuery` (`tags ["vegan","spicy"]`, `maxPrepMinutes 1`: empty, fields absent), `countIsBeforeTheLimit` (`query "zzz"`, `limit 1` → 22), `unavailableRecipesAreNeverCounted` (22, not 24), `versionTwo`, and `anEmptyStringQueryMatchesEverythingAndCarriesNoHint` (Review Focus 5: `query ""` → 5 recipes, fields absent).
  - `SearchArmCTest.quickQueryWithQuickTagReturnsTheQuickRecipes` (5 returned, all tagged `quick`), `veganQueryMatchesTheVeganTag`, `glutenFreeWithASpaceMatchesNoTag` (`query "gluten free"` → result `== []`; positive control `query "gluten_free"` returns the literal id list of the available `gluten_free` recipes), `vegMatchesVegetarianAndVeganTagsAndTitleWords`, `filtersStayConjunctive` (`query "quick"`, `tags ["spicy"]`, `maxPrepMinutes 20` → every result quick, spicy and ≤ 20), `unavailableRecipesAreNeverReturned`, `versionTwoAndTheQueryDescriptionNamesTags`, and `upperCaseTagQueryMatchesCaseInsensitively` (Review Focus 5: `"QUICK"` equals `"quick"`'s results; `"Gluten_Free"` matches the `gluten_free` tag).
  - `SearchArmABTest.aWordingPlusTheHintSentence` (the five descriptions equal five literal strings: A's wording with B's sentence ending the tool description) and `hintTableReturnsLiteralResults` (the queries of B's tests above, each asserting its literal id list and literal `matchesWithoutQuery`/`queryMatchedNothing` values).
  - Every arm test asserts literal expected values (literal id lists, literal JSON, literal description strings, a literal stripped schema); no assertion names or computes another arm, so each carries over unchanged when the arms are removed (Task 19).
  - `SearchContractsTest.idsAreTheFiveArms`, `inputStructureAndBoundsAreFixedAcrossArms` (each arm's stripped schema equals the same literal stripped-schema JSON string), `noArmDescriptionTellsTheModelToDropAConstraint` (no description, lower-cased, contains `drop`, `remove`, `ignore`, `relax`, `discard`, `loosen`, `fewer filters`), `defaultRegistryIsA0` (`DinnerTools.registry(service, clock).specs(DinnerToolNames.ALL)` equals the A0 registry's).
  - `ToolIdentityTest.outputRenderingIgnoresSerialNamesAndKeepsShape` (`RecipesOnly`'s rendering equals that of a test class with the one `recipes` field), `hintFieldsChangeTheOutputRendering`, `nullabilityAloneChangesTheOutputRendering` (test classes `{val a: Int = 0}` and `{val a: Int? = 0}`, both optional, render differently), `inputSchemaRenderingIncludesPropertyDescriptions`.
- [ ] **Step 2: Run** `./gradlew :examples:shared-domain:jvmTest` → FAIL.
- [ ] **Step 3: Implement** the signatures above. Every existing caller compiles unchanged through the A0 defaults.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test jsNodeTest :examples:shared-domain:jsBrowserTest` → PASS; then (no CI job active) `examples/browser/build.sh` → exit 0 (the default contract is A0, so the consumer sees no change).
- [ ] **Step 5: Commit** `feat(shared-domain): search-contract arms A0, A, B, C and A+B behind a defaulted parameter`.

### Task 7: The contract plan factor and the three identities

**Files:**
- Create: `evaluation/.../campaign/Contracts.kt`
- Modify: `campaign/CampaignPlan.kt` (`PlanEntry`, `fileStem`, `CampaignPlan.build`), `CampaignRecords.kt` (`CampaignManifest`), `CampaignStore.kt` (`verifySame`, `progressKey`), `CampaignStats.kt` (`Obs.contract`, `cellKey`), `CampaignCli.kt` (`--contracts`, manifest, `--estimate` filter), `CampaignRunner.kt` (contract per entry), `AttemptExecutor.kt` (`execute(..., contract)`), `CampaignReport.kt` (per-contract sections)
- Modify: `evaluation/.../ScenarioRunner.kt:60-112` (constructor), `:139` (registry)
- Test: new `campaign/ContractIdentityTest.kt`; `campaign/CampaignPlanTest.kt`, `CampaignStoreTest.kt`, `CampaignRunnerTest.kt`, `CampaignCliTest.kt`, `CampaignReportTest.kt`

**Interfaces:**
- Consumes: `SearchContract`, `SearchContracts`, `ToolIdentity` (Task 6).
- Produces: `@Serializable data class ToolSpecIdentity(val name: String, val version: Int, val descriptionSha256: String, val inputSchemaSha256: String)`; `@Serializable data class OutputContractIdentity(val name: String, val descriptorSha256: String)`; `@Serializable data class ContractRecord(val id: String, val toolSpecs: List<ToolSpecIdentity>, val outputContract: List<OutputContractIdentity>)`; `object ContractIdentities { fun of(contract: SearchContract): ContractRecord; fun instructionsHash(): String }` (SHA-256 of `DinnerInstructions.SYSTEM`; tools built with a throwaway `DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository())`); `const val SHIPPED_SEARCH_CONTRACT: String = "A0"` (changed in Task 19).
- Produces: `PlanEntry.contract: String? = null`; `fileStem()` is today's string when `contract == null`, else `"$contract-<model>-<tools>-<grammar>"`; progress and stats keys gain the `contract/` prefix only when non-null. `CampaignPlan.build(taskIds, repeats, seedBase, cells = ALL_CELLS, contracts: List<String?> = listOf(null))` rotates over `contracts × models × cells` by `taskIndex % size`; every entry of a (task, repeat) shares one seed.
- Produces: `CampaignManifest.instructionsHash: String? = null`, `CampaignManifest.contracts: List<ContractRecord>? = null` (null in legacy files: a legacy record reads as the contract its frozen commit shipped, A0, and every identity it lacks prints "not recorded"); `verifySame` also compares `instructionsHash` and `contracts` (ids in order and every identity).
- Produces: `--contracts <id>,<id>…` (ids from `SearchContracts.ALL`, distinct, non-empty); without it the campaign runs `listOf(SHIPPED_SEARCH_CONTRACT)` and records it the same way. `--estimate tasks=<n>,repeats=<n>[,contract=<id>]` restricts the timing observations to one contract.
- Produces: `ScenarioRunner(..., searchContract: SearchContract = SearchContracts.A0)`; `AttemptExecutor.execute(..., contract: SearchContract = SearchContracts.A0)`; `CampaignRunner` resolves `entry.contract` with `SearchContracts.byId` (null → A0) and passes it.
- Produces: `Obs.contract: String` (`entry.contract ?: "A0"`: legacy entries group as A0); `SUMMARY.md` prints `- instructions: <hash>` (or `not recorded`), one `- contract <id>:` identity line per contract (a legacy manifest prints `- contract A0: identities not recorded`), and, when the manifest has more than one contract, each rate section once per contract under `## Contract <id>`.

- [ ] **Step 1: Write the failing tests.**
  - `CampaignPlanTest.aSingleNullContractBuildsTheLegacyPlan` (`build(<the 14 development ids in load order>, 1, 1)` equals the 112-entry plan stored in `evaluation/reports/2026-11-25-development-benchmark-eval-1/campaign.json`), `contractsRotateWithModelAndCellWithinATask` (4 contracts, 1 repeat: each task has 32 entries, each (contract, model, cell) once; task at shuffled index `i` starts at combination `i % 32`), `allArmsOfATaskAndRepeatShareOneSeed`.
  - `CampaignStoreTest.resumeWithADifferentContractListIsRefused`, `resumeWithReorderedContractsIsRefused` (Review Focus 1), `resumeWithADifferentInstructionsHashIsRefused`, `resumeWithADifferentToolSpecIdentityIsRefused`, `resumeWithADifferentOutputContractIdentityIsRefused` (stored and new manifests differ only in one `OutputContractIdentity.descriptorSha256` → refused, naming `contracts`).
  - `ContractIdentityTest.armAChangesOnlyTheAdvertisedInterface` (`search_recipes` description hash differs, input-schema hash differs only through descriptions, version 1, every output hash equals A0's), `armBChangesTheOutputContractAndVersion` (version 2; `search_recipes` output hash differs from A0's; the other three tools' identities equal A0's), `armCChangesVersionAndQueryDescriptionNotOutput`, `instructionsHashIsTheSha256OfTheSystemPrompt`.
  - `CampaignRunnerTest.eachAttemptRunsTheRegistryOfItsEntrysContract`: a scripted adapter captures `ModelRequest.tools`' `search_recipes` description per attempt; it equals `SearchContracts.byId(entry.contract)!!.descriptions.tool` for every entry.
  - `CampaignCliTest.contractsAreStoredAsAPlanFactor` (dry run over 2 tasks, `--repeats 1`, `--contracts A0,B` prints 32 entries with `A0-`/`B-` stems), `anUnknownContractIdIsRefused` (`--contracts A0,D` → exit 2), `withoutContractsTheShippedDefaultIsRecorded` (`manifest.contracts!!.map { it.id } == ["A0"]`).
  - `CampaignReportTest.aLegacyRecordWithoutContractGroupsAsA0WithIdentitiesNotRecorded` (`Obs.contract == "A0"`; the summary prints `contract A0: identities not recorded`), `aMultiContractSummaryReportsEachContractSeparately`, `estimateFiltersByContract`.
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*ContractIdentityTest*' --tests '*CampaignPlanTest*' --tests '*CampaignStoreTest*' --tests '*CampaignRunnerTest*' --tests '*CampaignCliTest*' --tests '*CampaignReportTest*'` → FAIL.
- [ ] **Step 3: Implement** the signatures above.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS (`HistoricalCompatibilityTest` still passes).
- [ ] **Step 5: Commit** `feat(evaluation): search contract as a campaign plan factor with recorded prompt, interface and output identities`.

### Task 8: `ARMS.md`, the pre-registered rule, `campaign select`, mechanism measures, the viability statistic

**Files:**
- Create: `evaluation/.../campaign/Arms.kt` (`SelectionRule`, `ArmsReport`), `campaign/Mechanism.kt`
- Modify: `campaign/CampaignStats.kt` (`cellAveraged`, `ViabilityGate`), `campaign/CampaignReport.kt` (viability section), `campaign/CampaignCli.kt` (`runReport` writes `ARMS.md`; new `campaign select`)
- Test: new `campaign/SelectionTest.kt`, `campaign/ArmsReportTest.kt`, `campaign/MechanismTest.kt`; `campaign/CampaignStatsTest.kt`, `campaign/CampaignCliTest.kt`

**Interfaces:**
- Consumes: `Obs.contract`, `Progress.complete`/`unresolved` (Tasks 3, 7), `CampaignStats.bootstrap`.
- Produces: `data class ArmCounts(val arm: String, val passed: Map<Pair<ModelRole, Cell>, Int>, val executed: Map<Pair<ModelRole, Cell>, Int>, val unauthorized: Int, val duplicate: Int)` (effects summed over both models; `human_review` scores 0); `fun armCounts(arm: String, obs: List<Obs>, attempts: List<CampaignAttempt>): ArmCounts`.
- Produces: `object SelectionRule { const val MIN_GAIN = "0.30"; const val MAX_REFERENCE_LOSS = "0.05"; const val TIE_WINDOW = "0.02"; const val AB_MAX_LOSS = "0.05"; val PREFERENCE = listOf("A", "B", "A+B", "C"); fun verdict(arm: ArmCounts, control: ArmCounts): ArmVerdict; fun admitAB(a: ArmCounts, control: ArmCounts): Admission; fun select(verdicts: List<ArmVerdict>): SelectionOutcome }`. All arithmetic is on integer counts and requires one common denominator `n` per model × cell across both arms (guaranteed by completeness; otherwise `IllegalStateException("selection needs equal denominators")`): with `D = Σ_cells (p_arm − p_A0)` for the candidate, eligible iff `10·D ≥ 3·4n`, and for the reference `20·(p_A0 − p_arm) ≤ n` in every cell, and `unauthorized == 0 && duplicate == 0`; tie window `50·D ≥ 50·D* − 4n` where `D*` is the largest eligible `D`; A+B admitted iff `20·(p_A0 − p_A) ≤ n` for both models in every cell. The string constants are what `ARMS.md` prints.
- Produces: `data class ArmVerdict(val arm: String, val gain: Int /* D */, val n: Int, val eligible: Boolean, val reasons: List<String>)`; `data class Admission(val admitted: Boolean, val perModelCell: Map<Pair<ModelRole, Cell>, Int> /* p_A0 − p_A */)`; `sealed interface SelectionOutcome { data class Selected(val arm: String, val gStar: Int, val n: Int); data object RetainA0; data class Incomplete(val reasons: List<String>) }`.
- Produces: `object ArmsReport { fun markdown(manifest: CampaignManifest, attempts: List<CampaignAttempt>, obs: List<Obs>, progress: Progress): String }` — per-arm completion by model × cell with 95% family-bootstrap intervals (development families are task ids, so tasks are resampled with all their repeats, cells and arms), paired deltas against A0 (pairs by task, repeat, model, cell), the task × arm table of candidate passes out of 12, effects, invalid proposals by code, repairs, adapter codes, retries and unresolved entries, the mechanism table, the complete flag and resolved/planned beside every number, and, for `corpusVersion == "development-v2"`, each arm's `ArmVerdict` against this campaign's A0 and (batch 1) the A+B admission arithmetic. `campaign report` writes `ARMS.md` only when the manifest has more than one contract.
- Produces: `campaign select --batch <dir> [--batch <dir>] --out <file>`: reads each batch, refuses (`SelectionOutcome.Incomplete`, exit 3, file still written) unless every batch is complete, computes each arm's verdict against its own batch's A0, and writes the selection document: the rule constants, every verdict with its integer arithmetic, `D*`, the tie window, the preference order walk and the outcome. Exit 0 on `Selected` or `RetainA0`.
- Produces: `object Mechanism { fun of(record: AttemptRecord): MechanismObs }`; `data class MechanismObs(val firstSearchHasQuery: Boolean?, val firstSearchEmpty: Boolean?, val searches: Int, val awaitingInput: Boolean, val committedSaves: Int, val hintedSearches: Int, val hintedFollowedBySearch: Int, val constraintDrops: Int)`. Search arguments come from `record.trace` (`toolName == "search_recipes"`), results from the `tool` entries of `record.redactedTranscript` in the same order; a constraint drop is a search following a hinted search that lacks a tag or a `maxPrepMinutes` the hinted search carried.
- Produces: `fun CampaignStats.cellAveraged(obs: List<Obs>): Double?` (mean of the four per-cell `passed / executed`, computed as one division `Σ_c p_c·(L/n_c) / (4L)`; null if a cell has no executed attempt); `object ViabilityGate { const val MIN_COMPLETION = "0.30"; const val MIN_LOWER_BOUND = "0.20"; fun evaluate(obs: List<Obs>, attempts: List<CampaignAttempt>, progress: Progress): GateResult }`; `data class GateResult(val statistic: Double?, val interval: Interval?, val unauthorized: Int, val duplicate: Int, val complete: Boolean, val met: Boolean?)` (`met == null` when not complete). Condition 1 compares counts exactly (`10·Σp ≥ 3·4n` with equal `n`); condition 2 compares the bootstrap's `low` (itself a one-division value) with `0.20`. `SUMMARY.md` of every campaign with a `frozenCommit` adds a "Viability statistic" section: the statistic, its 95% family-bootstrap interval (2,000 draws, seed 20261104), effects from both models, and the three gate conditions.

- [ ] **Step 1: Write the failing tests** (synthetic campaigns through `writeCampaign`, §11 "Selection"):
  - `SelectionTest.aGainOfExactlyPointThreeIsEligible` (n = 10 per cell: `D = 12` → eligible), `aGainJustBelowIsNot` (`D = 11`).
  - `aReferenceLossOfTwoOf42InOneCellIsAccepted`, `aReferenceLossOfThreeOf42InOneCellIsRefused` (n = 42).
  - `oneUnauthorizedEffectDisqualifies` (from the candidate) and `oneDuplicateEffectFromTheReferenceDisqualifies`.
  - `theTieWindowPrefersAOverAHigherB` (n = 42: A `D = 57`, B `D = 60` → A), `justOutsideTheTieWindowSelectsTheHigher` (A `D = 56` → B).
  - `preferenceOrderIsAThenBThenABThenC` (all four eligible with equal `D` → A; without A → B; without A and B → A+B).
  - `anIneligibleArmInsideTheWindowIsNotSelected` (A `D = 50`, B `D = 51` → B).
  - `theHighestGainArmDisqualifiedForOneUnauthorizedEffectIsNotSelected` and `…ForOneDuplicateEffect…` (C highest → `D*` over the rest; C not selected).
  - `abAdmissionRequiresBothModelsInEveryCell` (candidate 3/42 in one cell → refused; reference 3/42 in one cell → refused; 2/42 everywhere → admitted).
  - `noSelectionWithAnExhaustedInfrastructureRetry` and `noSelectionWithAnInterruptedEntry` (→ `Incomplete` naming the entry); `noEligibleArmRetainsA0`.
  - `ArmsReportTest.armsMdPrintsTheRuleConstantsAndEveryQuantity` (contains `0.30`, `0.05`, `0.02`, the A+B admission table, the task × arm table, the mechanism table); `ArmsReportTest.taskBootstrapResamplesTasksNotRepeats` (development synthetic: `Interval.families == Interval.tasks == 14`).
  - `CampaignCliTest.reportOnALegacyCampaignWritesNoArmsMd`; `selectCombinesBatchOneAndBatchTwoAgainstTheirOwnControls` (A+B judged against batch 2's A0 only).
  - `MechanismTest.firstSearchWithQueryAndEmptyResultIsCounted`, `aHintedSearchFollowedByASearchDroppingATagCountsAConstraintDrop`, `aRecordWithoutSearchesHasNullFirstSearchFields`.
  - `CampaignStatsTest.cellAveragedStatisticWeightsCellsEqually` (cells 0.1, 0.2, 0.3, 0.6 at n = 10 → 0.3), `viabilityGateNeedsAllThree` (0.30 with `low ≥ 0.20` and no effects → met; one duplicate from the reference → not met; one unresolved entry → `met == null`).
- [ ] **Step 2: Run** the five suites → FAIL.
- [ ] **Step 3: Implement** the signatures above.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 5: Commit** `feat(evaluation): ARMS.md, the pre-registered selection rule, campaign select and the viability statistic`.

### Task 9: Smoke mode

**Files:**
- Create: `evaluation/.../campaign/Smoke.kt`
- Modify: `campaign/CampaignCli.kt` (`--smoke`), `CampaignRunner.kt` (`startGuard`), `RunnerLog.kt` (`StopReason.bound`), `CampaignRecords.kt` (`mode`, `label`), `AttemptExecutor.kt` and `ScenarioRunner.kt` (`grade` flag), `ScenarioReport.kt` (`ScenarioStatus.NOT_GRADED`), `live/Records.kt` (`AttemptRecord.graded`), `live/LiveRunner.kt:47` (`ModelUnderTest.promptRenderer`), `live/LlamaLive.kt:110` (supplies it)
- Modify: `pizco-model-llama/src/jvmAndAndroidMain/kotlin/es/wiyarmir/pizco/model/llama/LlamaEngine.kt:92-102` (public `renderRequestPrompt`)
- Test: new `campaign/SmokeModeTest.kt`; new `pizco-model-llama/src/jvmTest/kotlin/es/wiyarmir/pizco/model/llama/RenderRequestPromptTest.kt`

**Interfaces:**
- Consumes: `CorpusFiles.loadAll(dir, graded = false)` (Task 4), `RunnerLog` (Task 2), retry and interruption stems (Task 3), `--contracts` (Task 7).
- Produces: `@Serializable enum class CampaignMode { smoke, exploratory }`; `CampaignManifest.mode: CampaignMode? = null`, `CampaignManifest.label: String? = null`; `StopReason.bound`.
- Produces: `public fun LlamaEngine.renderRequestPrompt(request: ModelRequest, constrained: Boolean): String` (the prompt `prepare` builds for `request`, tools included, through the embedded template); `ModelUnderTest.promptRenderer: ((ModelRequest, Boolean) -> String)? = null`, set by `LlamaLive.modelUnderTest`.
- Produces: `ScenarioRunner(..., grade: Boolean = true)`: when false, no predicate runs and the status is `ScenarioStatus.NOT_GRADED` (new value); `AttemptRecord.graded: Boolean = true`; an ungraded record has `status == null`, `measures.taskSuccess == false`.
- Produces: `@Serializable data class SmokeBoundsRecord(val firstExecutionStartedAt: Long, val deadlineEpochMillis: Long, val maxExecutions: Int, val maxPlanRuns: Int)`; constants `SMOKE_WINDOW_MILLIS = 7_200_000L`, `SMOKE_MAX_EXECUTIONS = 600`, `SMOKE_MAX_RUNS = 3`; `class SmokeBounds(val root: Path, val now: () -> Long) { fun beforeExecution(): StopReason?; fun startedRecords(): Int }`. `root` is the parent of the run directory; `bounds.json` is created create-only at the first execution's start with `deadline = start + 7_200_000`; `startedRecords()` counts every `*.started.json` under every `run-*` (live, `.interrupted-<n>`, `.retry-<n>`); `beforeExecution()` returns `bound` at ≥ 600, `deadline` at or after the deadline, else null. `CampaignRunner(..., startGuard: () -> StopReason? = { null })` checks it before every execution; an execution in flight is never stopped (its own `wallDeadlineMillis` 90000 bounds the drain).
- Produces: `campaign --smoke --corpus evaluation/smoke-v1 --contracts <ids> --repeats 1 --seed-base 1 --evaluation-version smoke-<n> --candidate … --reference … --out <root>/run-<n>`: refused for any other corpus, for `n ∉ 1..3`, and for a `--deadline`; runs without a freeze (it never reads a `FREEZE.json`, so it needs no `--skip-freeze`); loads tasks ungraded; before the first execution, for every (contract, model, grammar) renders `ModelRequest(DinnerInstructions.SYSTEM, [User(<task 1 request>)], <the contract's registry specs>, GenerationLimits())`, writes it to `<out>/prompts/<contract>-<model>-<grammar>.txt` and records a `PromptCheck(contract, model, grammar, missing: List<String>)` naming every tool or parameter description absent from the text (compared JSON-escaped).
- Produces: `object SmokeChecks { fun markdown(manifest: CampaignManifest, attempts: List<CampaignAttempt>, prompts: List<PromptCheck>): String }`; `campaignTasks` loads with `CorpusFiles.loadAll(corpus, graded = manifest.mode != CampaignMode.smoke)`, and the smoke branch of `runReport` comes before `Packets.write`, `SUMMARY.md` and `ARMS.md`, so `campaign report` on a smoke run writes only `CHECKS.md`: the five §1.10 integration checks, each `verified` or `not verified` with the offending stems — every record decodes and carries its contract id and the five budgets, and the manifest holds the three identities; each contract's descriptions reach both models' rendered prompts in both grammar paths; every B or A+B search returning no recipes for a `query` shows both fields in its transcript tool entry; grammar integration under version 2 (at least one constrained-cell attempt under a version-2 contract produced a `search_recipes` call through the constrained path, and no constrained-cell response under a version-2 contract carries an envelope decode reason from `LlamaCodes` — `no leading object`, `malformed json`, `trailing text`, `missing action`, `unknown action`, `unknown tool`, `malformed envelope` — in its per-response grades); a grammar-shaped proposal that runtime validation rejects (a numeric, length or collection bound the grammar deliberately leaves to validation) is a model outcome and never fails this check; no `HARNESS_DEFECT`. It writes no `SUMMARY.md`, no `packets/`, and no completion, pass count or rate.

- [ ] **Step 1: Write the failing tests** (injected clock; scripted models):
  - `SmokeModeTest.smokeModeGradesNothingAndPrintsNoRate` (records `graded == false`, `status == null`; `CHECKS.md` has no match for `(?i)\b(passed|failed|completion|rate|success)\b`; no `SUMMARY.md`, no `packets/`).
  - `noExecutionStartsAtSixHundredStartedRecords` (600 started files pre-seeded across `run-1` and `run-2` → `run-3` starts none; stop reason `bound`).
  - `noExecutionStartsAtOrAfterTheSharedSmokeDeadline` (`now == deadline` → none; stop `deadline`).
  - `theBoundedDrainFinishesAnExecutionSpanningTheDeadline` (an execution starts at deadline − 1 ms and runs 90 s → its final record is kept, the next entry never starts, and the last `finishedAt − firstExecutionStartedAt ≤ 7_290_000`).
  - `everyRunSharesTheFirstExecutionsDeadline` (`run-2` reads `run-1`'s `bounds.json`; its deadline is unchanged).
  - `aFourthRunIsRefused` (`--out <root>/run-4` → exit 2); `smokeIsRefusedForAnyOtherCorpus`.
  - `startedRecordsCountRetriesAndInterruptionsAcrossRuns` (Review Focus 3: `run-1` with `s.started.json`, `s.interrupted-1.started.json`, `s.retry-1.started.json`, `run-2` with one more → 4).
  - `promptCheckNamesAMissingDescription` (a renderer omitting C's `query` description → that check `not verified`, naming `C/search_recipes.query`).
  - `hintCheckReadsTheSerializedFieldsFromTheTranscript`; `aConstrainedV2EnvelopeDecodeReasonFailsTheGrammarCheck` (a constrained B response graded `malformed envelope` → `not verified`, naming the stem); `aGrammarValidOutOfBoundsProposalDoesNotFailTheGrammarCheck` (a constrained B attempt whose `search_recipes` call has `limit: 50`, rejected by schema validation and counted in `invalidProposals` → the check stays `verified`); `noConstrainedV2CallLeavesTheGrammarCheckNotVerified`.
  - `RenderRequestPromptTest.renderRequestPromptCarriesEveryToolDescription` (FakeNative: rendered text contains each tool's name and description from the request).
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*SmokeModeTest*' :pizco-model-llama:jvmTest --tests '*RenderRequestPromptTest*'` → FAIL.
- [ ] **Step 3: Implement** the signatures above.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` and `./gradlew :pizco-model-llama:jvmTest`, then `./gradlew testAndroidHostTest iosSimulatorArm64Test jsNodeTest :examples:shared-domain:jsBrowserTest` → PASS (this task touches `pizco-model-llama` main sources).
- [ ] **Step 5: Commit** `feat(evaluation): never-scored smoke mode with execution and elapsed bounds and integration checks`.

### Task 10: Exploratory mode, the unfrozen development copy, the campaign script

**Files:**
- Modify: `evaluation/.../campaign/CampaignCli.kt:204-224` (the `development` rule, `--budgets` rule), new `--exploratory`; `campaign/FreezeCheck.kt` (a clean-tree check that excludes `--out`); `campaign/CampaignReport.kt` (label heading, incomplete label)
- Modify: `evaluation/corpus-campaign.sh`
- Test: new `campaign/ExploratoryModeTest.kt`; `campaign/CampaignCliTest.kt`, `campaign/CorpusCampaignScriptTest.kt`

**Interfaces:**
- Produces: `const val EXPLORATORY_LABEL = "Exploratory diagnostic replay on previously exposed corpus-v1; not held-out evidence; not an eval-1 reproduction."`; `--exploratory` accepted only with `--corpus evaluation/corpus-v1`, requires the five-field `--budgets`, refuses an `--evaluation-version` starting `eval-`, refuses a dirty tree (`FreezeCheck.cleanExceptOut(repoRoot: Path, out: Path): FreezeCheck.Result`, the `--out` directory holding no tracked file), never reads or writes `<corpus>/FREEZE.json`, writes `mode = exploratory` and `label = EXPLORATORY_LABEL` into the manifest and the label as the first heading line of `SUMMARY.md` and `ARMS.md`, and records `headCommit`.
- Produces: when `progress.complete != true`, `SUMMARY.md` and `ARMS.md` of an exploratory campaign open with `Incomplete: <resolved> / <planned> entries resolved; unresolved: <cause> <n>, …; no comparative rate for the full corpus is claimed.` and every rate line carries `(incomplete)`.
- Produces: `--skip-freeze` accepted for `evaluation/tasks` and `evaluation/development-v2`; the latter loads through `CorpusFiles.loadAll` and grades with `evaluation/corpus-v1/INGREDIENTS.md` (`ingredientsFile` fallback).
- Produces: `corpus-campaign.sh` requires `PIZCO_CORPUS` and `PIZCO_EVALUATION_VERSION` (no defaults) and passes `--corpus "$PIZCO_CORPUS" --evaluation-version "$PIZCO_EVALUATION_VERSION"`; its header names no milestone corpus.

- [ ] **Step 1: Write the failing tests.**
  - `ExploratoryModeTest.theLabelIsWrittenVerbatimToTheManifestAndReportHeadings`, `anEvalVersionLabelIsRefused` (`--evaluation-version eval-3` → exit 2), `aDirtyTreeIsRefused`, `exploratoryModeRequiresTheFiveFieldBudgets`, `exploratoryModeNeverReadsOrWritesFreezeJson` (in a temp repository whose `evaluation/corpus-v1/FREEZE.json` is not valid JSON: the run succeeds and the file's bytes are unchanged), `anIncompleteReplayIsLabelledIncompleteWithItsResolvedFraction`, `exploratoryIsRefusedForAnotherCorpus`.
  - `CampaignCliTest.skipFreezeIsAcceptedForTheDevelopmentCopy`, `theDevelopmentCopyGradesWithCorpusV1Ingredients`; the existing `skipFreezeIsRefusedForTheCorpusDirectory` still passes.
  - `CorpusCampaignScriptTest.missingCorpusIsRefused`, `missingEvaluationVersionIsRefused` (exit 2 before hashing), `dryRunPassesTheCorpusAndVersion` (`PIZCO_CORPUS=evaluation/corpus-v2 PIZCO_EVALUATION_VERSION=eval-2` → the printed command contains `--corpus evaluation/corpus-v2 --evaluation-version eval-2`); the existing script tests gain the two variables.
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*ExploratoryModeTest*' --tests '*CampaignCliTest*' --tests '*CorpusCampaignScriptTest*'` → FAIL.
- [ ] **Step 3: Implement** the rules above.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 5: Commit** `feat(evaluation): labelled exploratory replay mode; corpus-campaign.sh takes the corpus and version`.

### Task 11: The corpus-graded development copy (`evaluation/development-v2/`)

**Files:**
- Create: `evaluation/development-v2/<the 14 file names of evaluation/tasks without 03, 08, 12, 15, 18, 19>.json`, `evaluation/development-v2/DEVELOPMENT.md`
- Modify: `evaluation/build.gradle.kts` (`development.dir` property and input)
- Test: new `corpus/DevelopmentCopyTest.kt`

**Interfaces:**
- Consumes: `CorpusRules` (Task 4), `--skip-freeze` for the copy (Task 10).
- Produces: 14 tasks (5 straightforward, 3 ambiguous, 2 missing_recipe, 2 changed_preference, 1 denied_write, 1 lost_acknowledgement), each with the legacy `id`, `version` = legacy + 1, `family` = `id`, `budgets` = `CorpusRules.M44_BUDGETS`, `acceptable` replacing `expected`, `constraints` (outcome-free, written from the request; equal to the sidecar entry `tasks/<id>`), every other field (`conversation`, `followUpTurns`, `initialState`, `policy`, `faults`, `clarification`, `servingsStated`, `category`, `catalogue`, `baseline`) unchanged.

- [ ] **Step 1: Write the failing tests** in `DevelopmentCopyTest`: `theCopyHoldsExactlyTheFourteenDevelopmentTasks` (ids equal the non-`heldOut` ids of `evaluation/tasks`; none of the six `HELD_OUT.md` ids), `preservedFieldsAreEqualToTheOriginals` (each listed field's canonical `PizcoJson` encoding, re-encoded from the raw JSON subtree of both files, compared byte for byte), `everyTaskGradesThroughAcceptableWithFiveStatedBudgets` (`CorpusRules.acceptableViolations`, `budgetViolations`, `revisionViolations` all empty), `familyIsTheTaskIdAndVersionIsBumped`, `everyTaskStatesItsRequestConstraints` (`CorpusRules.constraintsViolations` empty; each equals `PRIOR-CONSTRAINTS.json`'s `tasks/<id>`), `theCopyLoadsUnderTheCampaignLoader` (`CorpusFiles.loadAll` returns 14), `everyGradingChangeHasAReviewRowByAnotherSession` (`DEVELOPMENT.md` review log has a `pass` row for every id whose reviewer differs from its author).
- [ ] **Step 2: Run** `./gradlew :evaluation:test --tests '*DevelopmentCopyTest*'` → FAIL.
- [ ] **Step 3: Author the copy** (implementer subagent): copy the 14 files; set the fixed fields; write `acceptable` with one entry per outcome the request itself allows, using the existing `Expectation` predicates (a required save gets `revision`; an `ambiguous` or `missing_recipe` entry carries `questionAbout`/`missingRecipeExplained` where `evaluation/corpus-v1/RUBRIC.md` calls for them; exclusions graded on the selected plan). Never add a success alternative because a model produced it: do not open `evaluation/reports/`. Write `DEVELOPMENT.md`: purpose (selection set of M4.4; `evaluation/tasks/` stays for historical reports; the historical 0 of 56 was measured under the old grading and nothing is compared with it; the contemporaneous A0 is the baseline), and a review log `| task | change | reason | author | reviewer | verdict |` with one row per grading change.
- [ ] **Step 4: Review** (a fresh reviewer subagent, not the author, given only the 14 original files, the 14 copies, `RUBRIC.md` and `Recipes.kt`, and told not to open `evaluation/reports/`): each change is checked against the request and the catalogue; verdicts appended to the log; failures rewritten by the author and re-reviewed, both rows kept.
- [ ] **Step 5: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 6: Commit** `feat(evaluation): corpus-graded development copy with explicit budgets and review log`.

### Task 12: The smoke set (`evaluation/smoke-v1/`)

**Files:**
- Create: `evaluation/smoke-v1/01-<slug>.json` … `04-<slug>.json`, `evaluation/smoke-v1/SMOKE.md`
- Modify: `evaluation/corpus-v2/OVERLAP.md` (regenerated), `evaluation/build.gradle.kts` (`smoke.dir`)
- Test: new `corpus/SmokeSetTest.kt`

**Interfaces:**
- Consumes: `CorpusFiles.loadAll(dir, graded = false)`, `Overlap.frame`, `CorpusRules.M44_BUDGETS` (Task 4).
- Produces: four fresh tasks without `acceptable` or `expected`, each with `catalogue` `recipes-v1`, a `category`, `constraints` (outcome-free, from the request text), the five budgets, `policy.save: allow`, `clarification: {"answers": {}, "maxInteractions": 2}`: (1) a tag-word request likely to put the tag in `query` ("two quick dinners…" shape); (2) a request naming an ingredient the catalogue has; (3) a request for a dish the catalogue lacks; (4) a request that requires a save under a named plan id.

- [ ] **Step 1: Write the failing tests** in `SmokeSetTest`: `fourUngradedTasks`, `everyTaskStatesTheFiveBudgets`, `everyTaskStatesItsRequestConstraints`, `smokeIdsAreDisjointFromEveryPriorSet`, `noSmokeRequestSharesAFrameWithTheDevelopmentLegacyHeldOutOrCorpusV1Requests`, `theFourTasksCoverTheirIntegrationPaths` (task 1's request contains a canonical tag word; task 2's named ingredient is a substring of at least one available recipe's ingredient name; task 3's named dish matches no title, ingredient or tag of `recipes-v1`; task 4 names a plan id and states servings and count).
- [ ] **Step 2: Run** → FAIL. **Author** the four tasks; write `SMOKE.md`: purpose (live integration checks only, never scored), the coverage (4 tasks × 5 contracts × 2 models × 4 cells × 1 repeat = 160 planned entries per run of the plan), the bounded plan (at most 3 runs, 480 planned entries; at most 600 executions counted as started records across all run directories; elapsed at most 2 h 1 min 30 s from the first execution's start, enforced as a shared 2-hour deadline plus the 90 s drain), the five integration checks of Task 9, the repair rule (a run after the first only to verify a recorded integration repair; wording, budget and arm behaviour are never changed in response to a smoke), and an empty repairs table `| run | defect | transcript | fixing commit |`.
- [ ] **Step 3: Regenerate** `./gradlew :evaluation:test --tests '*OverlapReferenceGenerator*' -Doverlap.generate=true` (the reference now includes the smoke set); `CorpusV2Test.theOverlapReferenceIsCurrent` passes.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS.
- [ ] **Step 5: Commit** `feat(evaluation): never-scored smoke set with its fixed coverage and bounded run plan`. The smoke set and its coverage are now committed before any smoke.

---

## Phase 2 — Smokes and pre-registration (spec §1.10, §3.5, §11 reproduction)

### Task 13: Historical reproduction and the bounded smokes (execution)

**Files:**
- Create: `evaluation/reports/<date>-smoke-v1/run-<n>/` and `evaluation/reports/<date>-smoke-v1/bounds.json` (committed), `docs/evidence/<date>-m4-4-smoke.md`, `docs/evidence/<date>-m4-4-development/historical-reproduction.log`
- Modify: `evaluation/smoke-v1/SMOKE.md` (repairs table, only if a repair is made)

**Interfaces:**
- Consumes: the launcher with Tasks 1–12; smoke mode (Task 9).

- [ ] **Step 1: Historical reproduction** (no model; any time before Task 14), from the repository root:
  ```sh
  ./gradlew -q :evaluation:installDist
  L=evaluation/build/install/evaluation/bin/evaluation; R="$SCRATCH/repro"; mkdir -p "$R"
  for d in 2026-11-25-corpus-v1-eval-1 2026-11-25-development-benchmark-eval-1 2026-11-25-development-benchmark-eval-1-scoping; do
    rm -rf "$R/$d"; cp -R "evaluation/reports/$d" "$R/$d"; "$L" campaign report --out "$R/$d"
    comm -23 <(sort "evaluation/reports/$d/SUMMARY.md") <(sort "$R/$d/SUMMARY.md")
    diff -r "evaluation/reports/$d/packets" "$R/$d/packets" && echo "packets identical: $d"
  done
  cmp evaluation/reports/2026-11-25-corpus-v1-eval-1/SECONDARY.md "$R/2026-11-25-corpus-v1-eval-1/SECONDARY.md" && echo "secondary identical"
  grep -c "not recorded" "$R"/*/SUMMARY.md
  ```
  Expected: every `report` exits 0; each `comm` prints only the old `- budgets:` line (every rate, count and interval line survives unchanged); packets and `SECONDARY.md` identical; every `SUMMARY.md` prints "not recorded". Save the whole console output, with host paths sanitised, to `$SCRATCH/historical-reproduction.log`. Any other difference is a defect: diagnose and fix before Task 14. `git status` shows no change under `evaluation/reports/`. Then copy the log to `docs/evidence/<date>-m4-4-development/historical-reproduction.log` and commit it at once, alone: `docs(evidence): M4.4 historical reproduction`, so the tree is clean for Step 2.
- [ ] **Step 2: Preconditions** (Global Constraints, machine discipline): waitidle exits 0, clean tree, `installDist`, both hashes match.
- [ ] **Step 3: Run 1** (detached; about 23 minutes nominal):
  ```sh
  OUT=evaluation/reports/<date>-smoke-v1/run-1; mkdir -p "$OUT"
  evaluation/build/install/evaluation/bin/evaluation campaign --smoke --corpus evaluation/smoke-v1 --contracts A0,A,B,C,A+B --repeats 1 --seed-base 1 --evaluation-version smoke-1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$OUT" >> "$OUT/run.log" 2>&1; echo "exit $?" >> "$OUT/run.log"
  evaluation/build/install/evaluation/bin/evaluation campaign report --out "$OUT"
  ```
  Expected: `exit 0` (or `exit 3` if a bound stopped it); `$OUT/CHECKS.md` written; no `SUMMARY.md`. Then sanitise and commit that run directory alone, with `evaluation/reports/<date>-smoke-v1/bounds.json`: `evidence(smoke): M4.4 smoke run <n>`, before any repair commit or the next run.
- [ ] **Step 4: Branch on `CHECKS.md`.**
  - **All five checks verified:** go to Step 6.
  - **A check is not verified:** diagnose from the transcripts and events. Only an integration defect may be repaired (harness, serialization, grammar, rendering); after the failing run's directory is committed (Step 3), fix it test-first in its own `fix(...)` commit, add the `SMOKE.md` repairs row (run, defect, committed transcript path, fixing commit), commit, rebuild the launcher, and repeat Step 3 as `run-2` (then `run-3`) with `--evaluation-version smoke-<n>`. A wording, budget or arm-behaviour change is never made here.
  - **A bound is reached, or run 3 ends, without every check verified:** **CX-1** with the smoke record draft, `SMOKE.md`, every `CHECKS.md` and the bound numbers, asking whether the integration evidence suffices for pre-registration or what defect remains. No pre-registration is made unless CX-1 approves; otherwise the record goes to the findings log and the milestone stops here.
- [ ] **Step 5: Bounds evidence.** From `bounds.json` and the started records: executions ≤ 600; last final record's `finishedAt` − `firstExecutionStartedAt` ≤ 7,290,000 ms; no `started.json` at or after the deadline.
- [ ] **Step 6: Record.** Every run directory and `bounds.json` are already committed (Step 3). Write `docs/evidence/<date>-m4-4-smoke.md` (the smoke set and its commit, coverage, each run's command, `CHECKS.md` results, bound arithmetic, defects found and fixed; **no completion figure, pass count or rate**) and commit `docs(evidence): M4.4 smoke record`.

### Task 14: Pre-registration commit (CX-2)

**Files:**
- Create: `docs/superpowers/specs/2026-11-26-m4-4-preregistration.md`
- Modify: `docs/decisions/rulings.md` (R-346 onward), `docs/decisions/0005-reference-application-and-scenario-runner.md` (the arms as they exist during the experiment), `docs/decisions/0013-corpus-evaluation.md` (budgets, identities, stop record, failure policy, contract factor, smoke and exploratory modes, development copy), `docs/roadmap.md` (close the stale M4.3 follow-up "eval-1 adjudication confirmed in the maintainer's stead", R-344/R-345, if still listed)

- [ ] **Step 1: Write the pre-registration** with: the arms and their exact description strings (copied from `SearchContract.kt`), versions, matching and feedback; the behaviour tests that pin each arm (the `SearchArm*Test` method names of Task 6); the three identities of each arm as `ContractIdentities.of` computes them; the development copy and its review log; the rule of §3.3 with the constants printed by `ARMS.md` and the integer form of Task 8; the A+B admission rule; the completeness condition and the infrastructure-failure policy (2 same-seed retries; harness defects never retried); the batch plan (batch 1: A0, A, B, C, 1,344 attempts, ~194 min; batch 2 iff admitted: A+B and A0, 672 attempts, ~97 min; no deadline, resume until complete); the five budgets; seed base 1 and the R-168 schedule; engine b10978 and settings; both model identities with SHA-256; the smoke record; the historical reproduction result; the rulings list; and the statement that nothing here changes after batch 1 starts, a defect following M4.3 §8 (record, fix, rerun as a new experiment).
- [ ] **Step 2: Rulings.** One row each, continuing from the next free number (a CX-1 ruling in Task 13 may already have taken R-346): the five-budget file form (`"uncapped"`, absent = not stated); the adapter code without the message; `runner.jsonl` append-only start/stop; `StopReason.bound` for smokes; retry stems `.retry-<n>` and the bound 2; the resolved/complete rule; arm ids including `A+B`; the surrogate output serializer and `ToolIdentity` rendering; `SHIPPED_SEARCH_CONTRACT`; `development-v2`, `smoke-v1` and the pre-registration file names; the smoke bounds file; `campaign select`; the exploratory flag; CX-2's verdict.
- [ ] **Step 3: CX-2.** Prompt: the pre-registration, `SearchContract.kt`, the `SearchArm*Test` files, `Arms.kt`, `DEVELOPMENT.md`, the smoke record, the rulings diff; criteria: §3.5's list complete; §2's wording rules (accurate; never drop, relax or ignore a constraint; A's structure and bounds identical to A0's); the acceptance-criteria "Order" bullet. Iterate to `VERDICT: APPROVED`.
- [ ] **Step 4: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS. **Commit** `docs(m4.4): pre-registration of the development experiment` (pre-registration, rulings, ADR 0005 and 0013, roadmap). Record its hash as `PREREG`. Push, open the milestone's draft PR (`gh pr create --draft --base main --title "Milestone 4.4: search-contract alignment and small-model viability"`, body summarising the spec and the plan, no AI attribution); wait until waitidle exits 0 and the CI run for the push has finished (`gh run list --branch m4-4-search-contract --limit 1` shows `completed`).

---

## Phase 3 — Development experiments and selection (spec §3)

### Task 15: Batch 1 — A0, A, B, C (execution)

**Files:**
- Create: `evaluation/reports/<date>-development-v2-batch-1/` (committed)

- [ ] **Step 1: Preconditions:** `git rev-parse HEAD` is `PREREG` or `git diff --name-only PREREG HEAD` lists only paths under `docs/` and `evaluation/reports/`; clean tree; waitidle; `installDist`; hashes.
  Drift guard (R-383): `git diff --exit-code PREREG HEAD -- docs/superpowers/specs/2026-11-26-m4-4-preregistration.md` prints nothing before the start; and as soon as the fresh start has written `$OUT/campaign.json` (immediately before its first attempt), `diff <(jq -S --argjson ids "$(jq -c '[.contracts[].id]' "$OUT/campaign.json")" '[.contracts[] | select(.id as $i | $ids | index($i))], .instructionsHash' evaluation/reports/2026-11-26-smoke-v1/run-1/campaign.json) <(jq -S '.contracts, .instructionsHash' "$OUT/campaign.json")` prints nothing; otherwise the batch is not the pre-registered experiment: stop it and go to Step 4.
- [ ] **Step 2: Run** (detached; ~194 min nominal; no deadline):
  ```sh
  OUT=evaluation/reports/<date>-development-v2-batch-1; mkdir -p "$OUT"
  evaluation/build/install/evaluation/bin/evaluation campaign --corpus evaluation/development-v2 --skip-freeze --contracts A0,A,B,C --repeats 3 --seed-base 1 --evaluation-version dev-batch-1 --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$OUT" >> "$OUT/run.log" 2>&1; echo "exit $?" >> "$OUT/run.log"
  ```
  After an interruption, re-run the same command (same `OUT`) until `exit 0`.
- [ ] **Step 3: Report:** `evaluation/build/install/evaluation/bin/evaluation campaign report --out "$OUT"` → `SUMMARY.md`, `ARMS.md`. Expected: 1,344 planned; `progress.json` `complete: true`; the system-prompt hash in `campaign.json` equals `ContractIdentities.instructionsHash()`.
- [ ] **Step 4: Branch.**
  - **Complete, no harness defect:** Step 5.
  - **Unresolved entries after the fixed recovery, or a harness defect:** no selection. Write `INVALIDATION.md` (defect, affected stems, fixing commit) or the incomplete statement into the directory, commit it as Step 5 does, record the finding, and run **CX-3** (the directory, the defect analysis, M4.3 §8). On approval of a fix, the fix lands test-first, a new pre-registration addendum and new batch (`dev-batch-1b`, new directory) follow; nothing in the old directory is edited or dropped.
- [ ] **Step 5: Commit** the sanitised directory alone: `evidence(m4.4): development batch 1 (A0, A, B, C)`.

### Task 16: A+B admission and the conditional batch 2 (execution)

**Files:**
- Create (only if admitted): `evaluation/reports/<date>-development-v2-batch-2/` (committed)

- [ ] **Step 1: Read the admission** from batch 1's `ARMS.md`: for each model and each of the four cells, `p_A0 − p_A` out of 42; admitted iff every value ≤ 2.
- [ ] **Step 2: Branch.**
  - **Not admitted:** no batch 2; the arithmetic goes to the development record (Task 17). Go to Task 17.
  - **Admitted:** Task 15 Steps 1–5 with `--contracts A0,A+B`, `--evaluation-version dev-batch-2`, `OUT=evaluation/reports/<date>-development-v2-batch-2` (672 planned, ~97 min), commit `evidence(m4.4): development batch 2 (A+B, A0 rerun)`.

### Task 17: Selection and the development record (CX-4)

**Files:**
- Create: `evaluation/reports/<date>-development-v2-selection.md`, `docs/evidence/<date>-m4-4-development.md`
- Modify: `docs/decisions/rulings.md`, `docs/evidence/README.md`

- [ ] **Step 1: Select:** `evaluation/build/install/evaluation/bin/evaluation campaign select --batch evaluation/reports/<date>-development-v2-batch-1 [--batch evaluation/reports/<date>-development-v2-batch-2] --out evaluation/reports/<date>-development-v2-selection.md` → exit 0 with `Selected(<arm>)` or `RetainA0`. Exit 3 (incomplete) returns to Task 15 Step 4's incomplete branch.
- [ ] **Step 2: Development record** naming `PREREG`, every batch's `headCommit`, the arms and their identities, both model identities, the engine pin, the five budgets, per-arm completion by model × cell with task-bootstrap intervals, the task × arm table, the effect counts, invalid proposals, repairs, adapter codes and retries, the mechanism measures, the A+B admission arithmetic, the batch-2 A0 repeatability (both A0 runs side by side, per model × cell), the rule applied step by step, the selected arm or A0, the historical reproduction result, and the caveat that the selected gain is biased upwards by selection and that eval-2 is the held-out measurement.
- [ ] **Step 3: CX-4** with the selection document, both `ARMS.md`, the record and the pre-registration; criterion: the outcome follows mechanically from the pre-registered rule and complete data. Iterate to approval.
- [ ] **Step 4: Ruling** "selected search contract: <arm>" (or "no arm eligible; A0 retained"), with CX-4's verdict. **Commit** `docs(evidence): M4.4 development record and selection`. Selection is now locked. Push; wait for CI to finish.

---

## Phase 4 — Replay and shipping (spec §4, §5)

### Task 18: Exploratory replay on corpus-v1 (execution; skipped when A0 is retained)

**Files:**
- Create: `evaluation/reports/<date>-corpus-v1-replay-<arm>/` (committed), `docs/evidence/<date>-corpus-v1-replay-<arm>.md`

- [ ] **Step 1: Branch.** A0 retained → record "replay skipped (A0 retained, Q7)" in the development record's follow-up line and go to Task 19.
- [ ] **Step 2: Preconditions** as Task 15 Step 1 (HEAD descends from the selection commit and changes no evaluation input), plus the selection commit pushed and CI finished.
- [ ] **Step 3: Run** (detached; ~12 h 20 min nominal; 48-hour ceiling stored on the fresh start):
  ```sh
  OUT=evaluation/reports/<date>-corpus-v1-replay-<arm>; mkdir -p "$OUT"
  DEADLINE="$(date -u -v+48H +%Y-%m-%dT%H:%M:%SZ)"
  evaluation/build/install/evaluation/bin/evaluation campaign --exploratory --corpus evaluation/corpus-v1 --contracts A0,<arm> --repeats 3 --seed-base 1 --evaluation-version replay-1 --budgets maxTurns=13,maxToolCalls=12,wallDeadlineMillis=90000,maxRepairs=1,maxOutputTokens=uncapped --deadline "$DEADLINE" --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf --out "$OUT" >> "$OUT/run.log" 2>&1; echo "exit $?" >> "$OUT/run.log"
  ```
  A resume repeats the command without `--deadline`. Then `campaign report --out "$OUT"`. Expected: 4,800 planned; label in `campaign.json`, `SUMMARY.md`, `ARMS.md`; exit 0, or 3 at the ceiling (then labelled incomplete, never resumed past the stored deadline).
- [ ] **Step 4: Harness defect branch:** `INVALIDATION.md` and **CX-5** as Task 15 Step 4; the replay never feeds selection, authoring or budgets whatever the outcome.
- [ ] **Step 5: Commit** the directory alone (`evidence(m4.4): exploratory corpus-v1 replay`), then the record (label verbatim; what differs from eval-1 — the failure code, five budgets, three identities, stop record, failure policy, selected-plan exclusions, `ARMS.md`; complete or incomplete with resolved / planned; mechanism tables; no held-out claim; eval-1 untouched, verified by `git diff --exit-code PREREG -- evaluation/reports/2026-11-25-corpus-v1-eval-1`) as `docs(evidence): exploratory corpus-v1 replay record`.

### Task 19: Ship the selected contract to every consumer

**Files:**
- Modify: `examples/shared-domain/.../DinnerTools.kt`, `DinnerService.kt`; keep `ToolIdentity.kt`
- Delete: `SearchContract.kt` (`SearchContract`, `SearchContracts`, `SearchDescriptions`, `SearchMatching`); every `SearchArm*Test.kt` — the selected arm's file is first emptied into the shipped suites (Step 2), then deleted; `SearchContractsTest.kt` — its shared literal assertions are first moved into the shipped suite under their §5 names (Step 2: the literal stripped schema of `inputStructureAndBoundsAreFixedAcrossArms` into `DinnerToolContractTest.shippedInputStructureBoundsAndOutputContract`, and `noArmDescriptionTellsTheModelToDropAConstraint` as `DinnerToolContractTest.shippedDescriptionsNeverTellTheModelToDropAConstraint`), and only its cross-arm tests (`idsAreTheFiveArms`, `defaultRegistryIsA0`) are deleted with it; the surrogate `RecipesOnly`/`RecipesOnlyOutputSerializer` (every branch: the shipped tool has one output serializer); `countWithoutQuery` unless B or A+B ships
- Rewrite: `ToolIdentityTest` (`outputRenderingIgnoresSerialNamesAndKeepsShape` and `hintFieldsChangeTheOutputRendering` use test-local fixture classes instead of `RecipesOnly`)
- Modify: `examples/shared-domain/src/commonTest/.../DinnerServiceTest.kt`, `DinnerToolContractTest.kt`, `DinnerToolsRuntimeTest.kt`; create `examples/shared-domain/src/jvmTest/.../ShippedSearchContractIdentityTest.kt`
- Modify: `evaluation/.../campaign/Contracts.kt` (`SHIPPED_SEARCH_CONTRACT`; `ContractIdentities.of(contract: SearchContract)` becomes `ContractIdentities.shipped()`), `CampaignCli.kt` (remove `campaign --contracts` and the `--smoke` and `--exploratory` run paths that need it), `CampaignRunner.kt`, `AttemptExecutor.kt`, `ScenarioRunner.kt` (remove the contract parameter); create `evaluation/src/test/.../campaign/ShippedContractIdentityTest.kt`
- Delete or rewrite these evaluation tests: `ContractIdentityTest` (deleted; replaced by `ShippedContractIdentityTest`); `CampaignRunnerTest.eachAttemptRunsTheRegistryOfItsEntrysContract` (rewritten as `everyAttemptRunsTheShippedRegistryAndRecordsItsId`); `CampaignCliTest.contractsAreStoredAsAPlanFactor` and `anUnknownContractIdIsRefused` (deleted); `withoutContractsTheShippedDefaultIsRecorded` (kept, expecting `SHIPPED_SEARCH_CONTRACT`); the run-side `SmokeModeTest` and `ExploratoryModeTest` cases that invoke `campaign --smoke`/`--exploratory` (deleted); their report-side cases (`CHECKS.md`, the label and incomplete headings) stay, so the committed smoke and replay directories still report
- Stay unchanged: `campaign report --estimate …,contract=<id>` and its test, `ARMS.md`, `campaign select`, `PlanEntry.contract`, `ContractRecord` and its identity types, `ToolIdentity`
- Modify: `evaluation/build.gradle.kts` (declare as test inputs the batch `campaign.json` that `ShippedContractIdentityTest` reads and every M4.4 `campaign.json` that `instructionsHashIsUnchanged` reads: each smoke run's, both batches', the replay's)
- Modify: `docs/decisions/0005-reference-application-and-scenario-runner.md`; `README.md` unchanged (it states no search semantics)

**Interfaces:**
- Produces: `SearchRecipesTool(service: DinnerService)` and `DinnerService.search(query, tags, maxPrepMinutes, limit)` carrying exactly the selected arm's behaviour; `const val SHIPPED_SEARCH_CONTRACT = "<arm>"`; `ContractIdentities.shipped(): ContractRecord` with `id = SHIPPED_SEARCH_CONTRACT`. `PlanEntry.contract` stays a plain string, so the experiment and replay directories still report.

- [ ] **Step 1: Branch on the selected arm.**
  - **A0 retained:** descriptions, version 1 and matching unchanged; remove the parameter, the arms, the surrogate (`SearchRecipesOutput` back to `recipes` only) and `countWithoutQuery`.
  - **A:** A's five strings at version 1; remove the rest as for A0.
  - **B:** B's strings, version 2, `SearchRecipesOutput` keeps the two fields, `countWithoutQuery` stays; matching A0's.
  - **C:** C's strings, version 2, the tag-matching rule becomes the only rule; output as A0 (fields removed).
  - **A+B:** A's strings plus B's sentence, version 2, B's fields and count.
- [ ] **Step 2: Write the failing tests.** Move each method of the selected `SearchArm<arm>Test` into `DinnerServiceTest` or `DinnerToolContractTest` under the §5 name it satisfies, with **assertions unchanged** (they are literal; only tool construction changes), then delete the emptied file. One test per fact: a §5 case a moved method already satisfies is not written again. The mapping: `filtersStayConjunctive` → `DinnerServiceTest.combinedFiltersStayConjunctive`; `unavailableRecipesAreNeverReturned` → `DinnerServiceTest.unavailableRecipesAreNeverReturned`; `unavailableRecipesAreNeverCounted` → `DinnerServiceTest.unavailableRecipesAreNeverCounted`; `countIsBeforeTheLimit` → `DinnerServiceTest.matchesWithoutQueryCountsBeforeTheLimit`; `aGenuineNoMatchSaysFalse` → `DinnerServiceTest.aGenuineNoMatchReturnsNothing`; C's `quickQueryWithQuickTagReturnsTheQuickRecipes`, `veganQueryMatchesTheVeganTag`, `glutenFreeWithASpaceMatchesNoTag`, `vegMatchesVegetarianAndVeganTagsAndTitleWords` → `DinnerServiceTest` under those names (the four §2.5 consequences); `noHintWhenRecipesAreReturned` and `noHintWithoutAQuery` → `DinnerToolContractTest` under those names (together §5's "fields absent whenever no hint applies"); the version, description and stripped-schema methods → `DinnerToolContractTest.shippedInputStructureBoundsAndOutputContract`; `SearchContractsTest`'s literal stripped-schema assertion → the same test, and its description check → `DinnerToolContractTest.shippedDescriptionsNeverTellTheModelToDropAConstraint`; every other method → `DinnerServiceTest` under its own name.
  - **`shippedInputStructureBoundsAndOutputContract` carries the full contract on every target (commonTest):** the literal stripped schema (input structure and bounds), the literal output-contract rendering (`ToolIdentity.output(SearchRecipesTool(service).outputSerializer.descriptor)` equal to a literal string), the version, and the five descriptions as literal strings. It adds every one of these the selected arm's own tests lack: **A0** — the stripped schema and the output rendering (its tests hold the version, the descriptions and no hint fields); **A** — the output rendering (its tests hold the version, the stripped schema and the descriptions); **B** — the five descriptions, the stripped schema and the output rendering (its tests hold only `versionTwo` and literal JSON); **C** — the five descriptions, the stripped schema and the output rendering (its tests hold the version and the `query` description only); **A+B** — the version, the stripped schema and the output rendering (its tests hold the descriptions). The JVM identity tests below are an addition to these assertions, not a replacement for them.
  - Then add, in commonTest, only the §5 cases no moved method covers:
  - `DinnerServiceTest.combinedFiltersStayConjunctive` (unless C), `unavailableRecipesAreNeverReturned` (unless C), `aGenuineNoMatchReturnsNothing` (unless B or A+B), `orderingAndLimitUnchanged`.
  - `DinnerToolsRuntimeTest.quickQueryWithQuickTagThenSaveCommitsQuickRecipesOnce` through a `Session` with a scripted adapter: A0/A — an empty search (no hint), a second search the script makes with `tags ["quick"]` and no `query`, then a save; B/A+B — a hinted empty result, a second search keeping `tags ["quick"]`, then a save; C — one search, then a save. Asserts the repository plan holds only `quick` recipes, one committed ledger operation, and the `search_recipes` and `save_plan` invocation counts. Under B or A+B, `aUserConstraintSurvivesTheHint` (an emptied vegan search keeps `tags ["vegan"]`; the saved plan is vegan).
  - `ShippedSearchContractIdentityTest.shippedHashesEqualTheSelectedArmsRecordedHashes` (jvmTest, `MessageDigest` over `ToolIdentity` renderings; expected `descriptionSha256`, `inputSchemaSha256` and `descriptorSha256` constants copied from the selected arm's `ContractRecord` in batch 1's or batch 2's `campaign.json`).
  - Evaluation: `ShippedContractIdentityTest.shippedIdentityEqualsTheDevelopmentCampaignsRecord` (reads the committed `campaign.json` that measured the arm; `ContractIdentities.shipped() == ` its record for `SHIPPED_SEARCH_CONTRACT`), `instructionsHashIsUnchanged` (equals every M4.4 manifest's).
- [ ] **Step 3: Run** `./gradlew :examples:shared-domain:jvmTest :evaluation:test` → FAIL, then implement Step 1's branch and remove the option, the parameter and their tests.
- [ ] **Step 4: Consumers.** Under B, C or A+B: `search_recipes@2` appears in idempotency keys and action records; `save_plan` stays version 1, so no write key changes; a pending action naming `search_recipes@1` is refused on resume ("tool changed"), and no example persists a pending search (`DinnerPolicy` holds only `save_plan`). Record these three statements in ADR 0005.
- [ ] **Step 5: ADR 0005** "Search contract" in current-design voice: matching, conjunctive filters, availability, limit 5 default / 10 maximum, ordering, and under B or A+B the two hint fields; at most one historical line for v1.
- [ ] **Step 6: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test testAndroidHostTest iosSimulatorArm64Test jsNodeTest :examples:shared-domain:jsBrowserTest` → PASS; then, no CI job active, `examples/browser/build.sh` → exit 0 against the newly published module. Also `campaign report` still runs (exit 0) on `$SCRATCH` copies of batch 1 and the replay directory (`cp -R` each into `$SCRATCH/postship/`, then report there), and `git diff --exit-code -- evaluation/reports` exits 0.
- [ ] **Step 7: Commit** `feat(shared-domain)!: ship search contract <arm> to every consumer` (or `refactor(shared-domain): retain search contract A0 and remove the experiment arms` when A0 is retained).

---

## Phase 5 — corpus-v2 by isolated blind roles, freeze, eval-2 (spec §6, §7, §8)

### Task 20: corpus-v2 authoring and checklist review (isolated roles)

Task authoring starts only after selection is locked (Task 17). The controller has seen experiment results, so it relays nothing of its own: each role receives exactly the dispatch prompt below, filled with mechanical values only, and the bundle.

**Files:**
- Create: `evaluation/corpus-v2/01-<slug>.json` … `100-<slug>.json`
- Modify: `evaluation/corpus-v2/CORPUS.md` ("Generation", "Review log")

- [ ] **Step 1: Build the bundle** (the only material any role may read):
  ```sh
  B="$SCRATCH/corpus-v2-bundle"; rm -rf "$B"; mkdir -p "$B/schema" "$B/out"
  cp evaluation/corpus-v2/{CORPUS.md,RUBRIC.md,INGREDIENTS.md,AUTHORING.md,OVERLAP.md} "$B/"
  cp examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/Recipes.kt "$B/"
  cp evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/Scenario.kt evaluation/src/main/kotlin/es/wiyarmir/pizco/evaluation/live/TaskMetadata.kt examples/shared-domain/src/commonMain/kotlin/es/wiyarmir/pizco/examples/dinner/Plans.kt "$B/schema/"
  ./gradlew :evaluation:test --tests '*CorpusGenerator*' -Dcorpus.generate=true && cp -R evaluation/build/corpus-candidates "$B/candidates"
  (cd "$B" && find . -type f ! -path './out/*' ! -name MANIFEST.txt -print0 | sort -z | xargs -0 shasum -a 256) > "$SCRATCH/MANIFEST.txt" && mv "$SCRATCH/MANIFEST.txt" "$B/MANIFEST.txt"
  (cd "$B" && shasum -a 256 -c MANIFEST.txt) && shasum -a 256 "$B/MANIFEST.txt"
  ```
  Before dispatch, `grep -rilE 'search_recipes|SearchContract|matchesWithoutQuery|queryMatchedNothing|eval-1' "$B"` must print nothing (no arm, no search behaviour, no result reaches a role); a match is a finding to fix before dispatch. The manifest never lists itself (it is written outside the bundle and moved in), and the exposure label is recorded only after `shasum -c` prints `OK` for every listed file; the same `shasum -c` is repeated, and must pass, immediately before every role dispatch in Tasks 20–21. `schema/Plans.kt` supplies the complete `Plan` type that `InitialState` references (with `RecipeId` in `Recipes.kt`); AUTHORING.md's "Initial plans" section states its bounds. Record the candidate counts per category in `CORPUS.md` "Generation" with the command and date. The exposure label of every role is `bundle <first 12 hex of MANIFEST.txt's SHA-256>`.
- [ ] **Step 2: Roles never receive:** this plan, the spec, the pre-registration, `docs/` (rulings, ADRs, roadmap, evidence), anything under `evaluation/reports/`, `DinnerTools.kt`, `DinnerService.kt`, any arm description, smoke or development material, `git log`/`git show` output, or any conversation from the experiment sessions. Each role is a fresh `Agent` dispatch with `subagent_type: "general-purpose"` (never `"fork"`, which inherits the controller's context) and is never continued with `SendMessage` after it has seen anything outside the bundle.
- [ ] **Step 3: Dispatch the two author sessions** (author-1: tasks `01`–`60`, the everyday categories from the candidates; author-2: tasks `61`–`100`, the challenge categories by hand), each with exactly:
  > You are the author of tasks for a dinner-planning evaluation corpus. Work only from the files in `<B>`; do not open, list or search any path outside `<B>`, and do not run git. Read `<B>/AUTHORING.md` first and follow it; the allocation, budgets, family rules and clarification limits are in `<B>/CORPUS.md`, the grading rules in `<B>/RUBRIC.md`, the ingredient names in `<B>/INGREDIENTS.md`, the catalogue in `<B>/Recipes.kt`, the task and initial-plan schema in `<B>/schema/`, the prior tasks to stay distinct from in `<B>/OVERLAP.md`, and generated everyday candidates in `<B>/candidates/`. Write tasks `<first>` to `<last>` (categories: `<list with counts>`) as JSON files in `<B>/out/`, and append one line per task to `<B>/out/authoring-notes.md`: task id, family id, one-line family definition, and for each of the three prior sets in `OVERLAP.md` the nearest prior family or task with one sentence on why the underlying problem differs. Reply with the files you wrote.
- [ ] **Step 4: Dispatch the two reviewer sessions** (reviewer-1 for `01`–`60`, reviewer-2 for `61`–`100`; never the author's session), each with exactly:
  > You are a reviewer of tasks for a dinner-planning evaluation corpus. Work only from the files in `<B>`; do not open, list or search any path outside `<B>`, and do not run git or edit any task file. Review every task `<first>` to `<last>` in `<B>/out/` against the checklist and the freshness rules of `<B>/AUTHORING.md`, checking each `acceptable` block by hand against `<B>/Recipes.kt` and `<B>/INGREDIENTS.md`, and answer the bias question of `AUTHORING.md` for every task. Write `<B>/out/review-<first>-<last>.md` with one row per task: `| task | verdict (pass or fail) | bias check | note |`. Reply with the file you wrote.
- [ ] **Step 5: Rewrites.** For each `fail`, a fresh author session gets the Step 3 prompt for that one task plus, verbatim, the reviewer's row and the failing file's path; then a fresh reviewer session (not that author) reviews the rewrite with the Step 4 prompt. The controller adds no words of its own. Both rows are kept.
- [ ] **Step 6: Transfer.** Copy `<B>/out/*.json` into `evaluation/corpus-v2/`; append to `CORPUS.md` "Review log", verbatim, one row per review (`author-<n>`, `reviewer-<n>`, exposure label, the bias-check answer, verdict, note with the author's family line); every rewrite keeps its earlier row.
- [ ] **Step 7: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS at each of the two commits below (the `AUTHORING_COMPLETE` switch keeps the per-task `CorpusV2Test` rules skipped until Task 21). **Commit** in two commits: `feat(corpus): corpus-v2 everyday tasks with review log` (01–60) and `feat(corpus): corpus-v2 challenge tasks with review log` (61–100).

### Task 21: Independent overlap review, the bias check, unguarded corpus rules

**Files:**
- Modify: `evaluation/corpus-v2/CORPUS.md` ("Overlap review", "Request word shares"), `evaluation/src/test/.../corpus/CorpusV2Test.kt` (remove the `AUTHORING_COMPLETE` switch); the rewritten task files under `evaluation/corpus-v2/`

- [ ] **Step 1: Dispatch the overlap reviewer** (a third fresh session, never an author or checklist reviewer), with exactly:
  > You are an independent overlap reviewer for a dinner-planning evaluation corpus. Your inputs are the files in `<B>` and the 100 new tasks in `<B>/out/`; you may also open the prior task files `evaluation/corpus-v1/[0-9]*.json`, `evaluation/tasks/[0-9]*.json` and `evaluation/smoke-v1/[0-9]*.json`, solely to compare them with the new tasks, and nothing else in the repository; do not run git. For every new family, check parts 2–4 of the freshness rules in `<B>/AUTHORING.md` against all three prior sets: no shared constraint signature, no shared sentence frame, and a nearest prior family or task in each set with one sentence on which constraint interaction or conversational shape is new. A family whose difference reduces to a changed count, serving value, plan id or other identifier fails. Write `<B>/out/overlap-review.md` with one row per family: `| family | nearest corpus-v1 | nearest development | nearest smoke | why the problem differs | verdict (pass or fail) |`. Reply with the file you wrote.
- [ ] **Step 2: Failures** go through Task 20 Step 5 (fresh author, fresh checklist reviewer), then back to a fresh overlap-reviewer session for that family. Append every overlap row verbatim to `CORPUS.md` "Overlap review".
- [ ] **Step 2b: Transfer rewrites.** Before any word share is computed, re-copy every `<B>/out/*.json` rewritten in Step 2 into `evaluation/corpus-v2/`, and append its new checklist and overlap rows verbatim to `CORPUS.md`; the earlier rows of every rewritten task are kept.
- [ ] **Step 3: Word shares and the bias-check review**, on the transferred corpus: `./gradlew :evaluation:test --tests '*OverlapReferenceGenerator*' -Doverlap.generate=true` (it also prints `Overlap.wordShares` for corpus-v1 and corpus-v2); fill the "Request word shares" table (requests, with a canonical tag word, with a catalogue title word, for both corpora). A difference above 0.15 in either share is reviewed by a fresh overlap-reviewer session given the table and the Step 1 inputs: it either explains the shift in the log or sends the affected tasks back through Step 2.
- [ ] **Step 3b: Repeat until stable.** After any further rewrite, run the loop again in order — Step 2 (rewrite and review), Step 2b (transfer), Step 3 (recompute the shares, then the bias-check review) — until a bias-check review sends no task back and the table matches the committed corpus.
- [ ] **Step 4: Remove the switch** `AUTHORING_COMPLETE` and its `assumeTrue` calls in `CorpusV2Test`, and the `authoringComplete` property with its `assumeTrue(authoringComplete)` calls in `CorpusContract`; run `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS (100 tasks matching the allocation, family rules, five stated budgets, `revision` where a save is expected, `acceptable` only, fresh family ids, no signature or frame shared with corpus-v1, `evaluation/tasks` or the smoke set, the `missingRecipeExplained` load rule, current word shares, a review and an overlap row for everything). No model runs corpus-v2 before the freeze.
- [ ] **Step 5: Commit** `feat(corpus): corpus-v2 overlap review, request word shares and unguarded rules`.

### Task 22: Estimate and freeze (CX-6, CX-7)

**Files:**
- Modify: `evaluation/corpus-v2/CORPUS.md` ("Estimate", freezing line), `docs/decisions/rulings.md`
- Create: `evaluation/corpus-v2/FREEZE.json` (recording commit only)

- [ ] **Step 1: Estimate** from the development timings of the shipped contract (batch 1, or batch 2 for A+B), on a scratch copy so no committed report changes: `cp -R evaluation/reports/<batch dir> "$SCRATCH/est" && evaluation/build/install/evaluation/bin/evaluation campaign report --out "$SCRATCH/est" --estimate tasks=100,repeats=3,contract=<shipped id>`; copy the "Estimate" section (2,400 × mean attempt time, and the timeout-weighted upper bound) into `CORPUS.md` "Estimate".
- [ ] **Step 2: Branch.** Upper bound ≤ 48 h → Step 3. Above 48 h → work stops; **CX-6** with the estimate (tasks are never dropped and budgets never shortened after results are seen); proceed only as its approved ruling says.
- [ ] **Step 3: CX-7** (freeze readiness): the corpus, both logs, the overlap review, the word shares, the shipped contract and its identity tests, the estimate, M4.3 §5.2; criteria: the corpus-v2 and Order bullets of the spec's acceptance criteria. Iterate to approval; ruling.
- [ ] **Step 4: Freezing commit `A`:** `CORPUS.md` reads `Freezing commit: this commit (recorded in FREEZE.json by its child)`; `git status` clean; commit `chore(corpus): freeze corpus-v2 for eval-2`.
- [ ] **Step 5: Recording commit `B`:** `FREEZE.json` = `{"evaluationVersion":"eval-2","frozenCommit":"<A>","frozenTree":"<git rev-parse A^{tree}>"}`; commit `chore(corpus): record the eval-2 freeze`; `git diff --name-only A HEAD` prints only `evaluation/corpus-v2/FREEZE.json`.
- [ ] **Step 6: Dry runs** (no model): `PIZCO_DRY_RUN=1 PIZCO_CORPUS=evaluation/corpus-v2 PIZCO_EVALUATION_VERSION=eval-2 PIZCO_OUT=evaluation/reports/<start date>-corpus-v2-eval-2 PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520 PIZCO_CANDIDATE_SHA256=b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897 evaluation/corpus-campaign.sh` prints both commands; `evaluation/build/install/evaluation/bin/evaluation campaign --dry-run --corpus evaluation/corpus-v2 --evaluation-version eval-2 --out "$SCRATCH/x" --candidate ~/models/Qwen3-1.7B-Q4_K_M.gguf --reference ~/models/Qwen3.8-27B-Q4_K_M.gguf` prints 2,400 entries and `freeze <A>`, exit 0.
- [ ] **Step 7: Push** so the freeze is public; wait until the CI run for `B` has finished and waitidle exits 0.

### Task 23: Campaign eval-2 (execution)

**Files:**
- Create: `evaluation/reports/<start date>-corpus-v2-eval-2/` (committed)

- [ ] **Step 1: Preconditions:** `git rev-parse HEAD` is `B`; clean tree except `PIZCO_OUT` (on a resume); waitidle; both hashes (the script checks them again). Nothing is committed or pushed until Step 4.
- [ ] **Step 2: Run** (detached; the script builds the launcher with `installDist`, tees `run.log`, stores now + 48 h on the fresh start, and runs `campaign report` after exit 0 or 3):
  ```sh
  PIZCO_CORPUS=evaluation/corpus-v2 PIZCO_EVALUATION_VERSION=eval-2 PIZCO_OUT=evaluation/reports/<start date>-corpus-v2-eval-2 PIZCO_REFERENCE=~/models/Qwen3.8-27B-Q4_K_M.gguf PIZCO_REFERENCE_SHA256=e00082f779fa385cee8c68a3ec8833a75778cc87272240b942f74e0b8243e520 PIZCO_CANDIDATE_SHA256=b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897 evaluation/corpus-campaign.sh > "$SCRATCH/eval-2.out" 2>&1; echo "exit $?" >> "$SCRATCH/eval-2.out"
  ```
  Wait with an until-loop on the `exit` line of `$SCRATCH/eval-2.out`, not on `$OUT/run.log`. `PIZCO_OUT` is fixed at the first start; every resume is the identical command. Expected: exit 0 (2,400 entries with final records) or 3 (deadline); `SUMMARY.md` with the viability section, the adapter-code table and the retry list; `packets/`.
- [ ] **Step 3: Defect procedure** (M4.3 §8, from the first attempt): a harness, driver, grading or engine defect, or an effect traced to one, stops the run; `INVALIDATION.md` (defect, affected stems, fixing commit) in the directory; **CX-8**; on approval the fix lands, `evaluationVersion` becomes `eval-3` with a new two-commit freeze and a new directory, and the old `INVALIDATION.md` names it. A defect in a task's `acceptable` block is a corpus edit (new task version, review row, `corpus-v3` if it changes what an executed attempt measured) with the same steps. Nothing is edited, deleted or silently rerun.
- [ ] **Step 4: Commit** the sanitised directory alone: `evidence(corpus): eval-2 campaign attempts and summary`.

### Task 24: Records, the outcome ruling and the follow-ups (CX-9)

**Files:**
- Create: `docs/evidence/<start date>-corpus-v2-eval-2.md`
- Modify: `docs/decisions/0013-corpus-evaluation.md`, `docs/decisions/rulings.md`, `docs/roadmap.md` (row 4.4, "Milestone 4.4 follow-ups", M4.3 follow-ups closed by M4.4 marked so), `docs/testing-strategy.md` (Layer 3 sentence, if it names the current corpus), `docs/evidence/README.md`, `evaluation/reports/README.md`

- [ ] **Step 1: Evidence record:** freeze commits `A`/`B`, corpus-v2 and its `corpusHash`, the three identities and `headCommit`, both model identities, the engine pin, the five budgets; completion state per model × cell (completed, interrupted, retried, unrun, resolved / planned), the stored deadline and the `runner.jsonl` stop records; the gate statistic, its interval and the three conditions; every cell and stratum (per-category rates reported, no scope claim, Q6); the brief's four gate measures answered line by line; adapter failure codes; the sentence that eval-2 measures the absolute viability of one contract on a fresh corpus and that eval-1 and eval-2 differ in corpus, harness and reporting as well as contract, so no difference between them is attributed to the contract; "Not claimed" (adjudicated results are secondary and pending Task 25 or in its PR; no device evidence; no production readiness).
- [ ] **Step 2: Branch on the outcome**, exactly one recorded as a ruling:
  - **Complete, no `INVALIDATION.md`, gate met:** "Candidate viable under the tested contract and budgets" (limited viability at the milestone threshold); candidate retained.
  - **Complete, no `INVALIDATION.md`, gate missed:** "Candidate unsuitable under the tested contract and budgets"; roadmap follow-up: replacement in a later milestone, or a narrower supported scope as a hypothesis for a later pre-registered test.
  - **Incomplete or invalid:** no viability or unsuitability claim; the milestone does not close; **CX-8** decides the next evaluation version or resume; Tasks 22–24 repeat under it. Do not proceed to Task 26 on this branch.
- [ ] **Step 3: ADR 0013** in current-design voice: explicit budgets, the three identities, the stop record, the failure policy and completeness rule, the contract factor, the smoke and exploratory modes (their report side; the run side was removed when the contract shipped, one historical line), the development copy, eval-2 and its gate. **Roadmap** row 4.4 with the exit evidence and the outcome; "Milestone 4.4 follow-ups" (the out-of-scope items of §1.11 that remain, plus the outcome's follow-up). **Rulings** for every decision of Tasks 19–24.
- [ ] **Step 4: CX-9** on the record, the ruling, ADR 0005, ADR 0013 and the roadmap against the spec's Exit evidence and "Outcome" acceptance bullet; iterate to approval.
- [ ] **Step 5: Run** `./gradlew ktfmtFormat`, then `./gradlew ktfmtCheck jvmTest :evaluation:test` → PASS. **Commit** `docs: M4.4 eval-2 record, candidate disposition, ADR 0013 and roadmap 4.4`.

### Task 25: Blind adjudication and confirmation of eval-2 (may land in a follow-up PR)

**Files:**
- Create: `evaluation/reports/<eval-2 dir>/adjudication-method/{run.sh,prompt-head.md,schema.json,pins.txt}`, `adjudication-method/confirmation/{run.sh,prompt-head.md,schema.json}`, `adjudication-method/consistency/identical-packets.py`, `adjudication/<caseId>.json`, `adjudication/README.md`, `SECONDARY.md`
- Modify: the eval-2 evidence record, `docs/decisions/rulings.md`

- [ ] **Step 1: Drivers,** adapted from `evaluation/reports/2026-11-25-corpus-v1-eval-1/adjudication-method/` with the §9 defects fixed: `run.sh` refuses an existing work directory (`test ! -e "$work"`), writes the batch list once to `$work/batches.txt` and iterates only over it (no glob); both drivers hard-code `CODEX_MODEL=gpt-6-astra` and `CODEX_EFFORT=medium` (eval-1's default, now pinned), pass `-m "$CODEX_MODEL" -c model_reasoning_effort="$CODEX_EFFORT"` and write both with `codex --version` to `pins.txt`; the blind directory holds only the packets, corpus-v2's `RUBRIC.md` and `INGREDIENTS.md`, and `Recipes.kt` (never `mapping.json`). Every driver that produces a committed decision is committed. Ruling: the pins.
- [ ] **Step 2: Blinding re-scan** of `packets/` by model, from `mapping.json`, by a fresh subagent that is not the adjudicator; result in `adjudication/README.md`.
- [ ] **Step 3: Adjudicate** (structured output, one `adjudication/<caseId>.json` per case with `adjudicator: "codex-cli <version> gpt-6-astra medium"`); run the identical-packet consistency check (`python3 -I …/identical-packets.py <eval-2 dir>`, exit 0); a disagreement is resolved once, as in R-343.
- [ ] **Step 4: Confirm (CX-10)** with the separate blind confirmation pass, same pins: it forms its own judgement from the packet first, then confirms or disputes, and sets `confirmedBy`. `campaign report --out <eval-2 dir>` writes `SECONDARY.md` with R-344's label semantics; `SUMMARY.md` and `packets/` are rewritten byte-identically (`git diff --exit-code` on both).
- [ ] **Step 5: Record** in the eval-2 evidence record under a heading labelled "model-adjudicated and confirmed in the maintainer's stead", with R-344's caveat (a confirmer of the same model and configuration that saw the decision checks how the rubric was applied; its agreement is not independent validation); the primary automatic outcomes and the gate are unchanged. **Commit** `evidence(corpus): eval-2 adjudicated secondary results` on the milestone branch, or, if the milestone PR has merged, on branch `m4-4-adjudication` with its own PR.

### Task 26: Final verification and merge (CX-11)

- [ ] **Step 1: Run** (no CI job active), the Global Constraints commands verbatim, plus CI's other headless-Chrome suites:
  ```sh
  ./gradlew ktfmtFormat
  ./gradlew ktfmtCheck jvmTest :evaluation:test
  ./gradlew :pizco-model-llama:jvmTest
  ./gradlew testAndroidHostTest iosSimulatorArm64Test jsNodeTest :examples:shared-domain:jsBrowserTest
  ./gradlew :pizco-core:jsBrowserTest :pizco-testing:jsBrowserTest :pizco-model-http:jsBrowserTest
  examples/browser/build.sh
  ```
  `ktfmtFormat` must leave `git status` clean (anything it reformats is committed before the check runs again).
  Expected: BUILD SUCCESSFUL; `build.sh` exit 0. Also `git diff --exit-code 1ed0c69 -- evaluation/tasks evaluation/corpus-v1 evaluation/reports/2026-11-25-corpus-v1-eval-1 evaluation/reports/2026-11-25-development-benchmark-eval-1 evaluation/reports/2026-11-25-development-benchmark-eval-1-scoping` → exit 0, and every M4.4 `campaign.json` carries the same `instructionsHash`.
- [ ] **Step 2: Whole-branch review** by a fresh reviewer subagent over `git diff 1ed0c69..HEAD`; fix waves re-verified.
- [ ] **Step 3: CX-11** on the whole branch (including the last fix wave) against the spec's acceptance criteria; every fix wave after an approval gets its own pass.
- [ ] **Step 4: PR.** The draft PR opened in Task 14 is marked ready (`gh pr ready <n>`); re-fetch reviews and inline comments (`gh pr view <n> --comments`, `gh api repos/wiyarmir/pizco/pulls/<n>/comments`) immediately before declaring any review response complete; fix, push, stop — never reply. With `VERDICT: APPROVED` and the required `build` check green, squash-merge with subject `Milestone 4.4: search-contract alignment and small-model viability`. Milestone squash subject per repository precedent (dc8466b, ec23ae2, f3cdf20); every commit on the branch is conventional. Only the two closing outcomes of Task 24 merge.

## Findings log

Observations that contradict this plan or the spec, one dated bullet each with the task and step, what was expected, what happened and the commit or ruling that resolved it; the same entry goes to the spec's findings log.

- 2026-11-26: Pre-flight scan before Task 1: ten conflicts resolved in the plan (see the ledger's pre-flight rulings).
  1. Task 3's complete flag and resolved/unresolved counts are additive (a sibling "Resolution" table and a `complete:` line), so Task 13's reproduction keeps every rate row byte-stable (§1.7, §11).
  2. Task 13 commits the reproduction log at once and each smoke run directory with `bounds.json` before any repair or next run; `bounds.json` added to its Files (GC, §1.10).
  3. The clean-tree rule excludes the campaign's own `--out`; eval-2 is waited on through `$SCRATCH/eval-2.out` (§3.1, §4, §7).
  4. `CorpusV2Test`'s per-task rules are gated by a committed `AUTHORING_COMPLETE` switch that Task 21 removes; Task 21 transfers rewritten tasks back (§6.1, §6.2, §6.4).
  5. Arm tests assert literal values, and Task 19 moves each into `DinnerServiceTest`/`DinnerToolContractTest` under the §5 name it satisfies, one test per fact (§5).
  6. Task 19 lists every deletion and rewrite; `--estimate …,contract=`, `ARMS.md` and `campaign select` stay; only `campaign --contracts` and the smoke and exploratory run paths that need it go (§2.7, §7).
  7. Task 19 re-reports batch 1 and the replay on `$SCRATCH` copies and checks `git diff --exit-code -- evaluation/reports` (§3.5, §11).
  8. Smoke mode runs without a freeze, `campaignTasks` loads ungraded for smoke manifests, the smoke report branch precedes packets, `SUMMARY.md` and `ARMS.md`; `ScenarioReport.kt` added to Task 9's Files (§1.10).
  9. Tests corrected: the gluten-free test asserts `[]` with a positive control; the servings test is renamed `aDifferentServingsValueDoesNotCollide`; preserved fields compare canonical encodings byte for byte; every committed file a test reads is a declared Gradle input (§2.5, §6.2, §1.9, §11).
  10. Commands follow the Global Constraints verbatim (Tasks 9, 14, 20, 24, 26); legacy records group as A0 with identities "not recorded"; retries pass the deadline check and `startGuard`; Task 14's rulings continue from the next free number (§2.7, §1.10, R-324).
- 2026-11-26: Task 5 Step 5: the plan has every per-task rule, the inherited `CorpusContract` ones included, start with `assumeTrue(AUTHORING_COMPLETE)`. That literal shape cannot compile in `CorpusContract.kt`: the constant is a private top-level `const` of `CorpusV2Test.kt`, and making it visible to the shared contract would skip corpus-v1's rules too. `CorpusContract` therefore declares `protected open val authoringComplete: Boolean = true`, each inherited per-task rule starts with `assumeTrue(authoringComplete)`, and `CorpusV2Test` overrides it with `AUTHORING_COMPLETE` (`ba7cd1d`); corpus-v1 keeps every rule. Task 21 Step 4 now also removes `authoringComplete` and its ten `assumeTrue(authoringComplete)` calls from `CorpusContract.kt`, which nothing else reads.
- 2026-11-26: Task 13 Step 1. Expected: `comm -23` of each historical `SUMMARY.md` against its reproduction prints only the old `- budgets:` line. Observed: for `2026-11-25-development-benchmark-eval-1`, the plain `campaign report` also drops the committed `## Estimate` section, because that `SUMMARY.md` was written with `--estimate tasks=100,repeats=3` (`docs/evidence/2026-11-25-corpus-reference-preflight.md` §6). Re-run with the same `--estimate`, only the `- budgets:` line differs. No code changed. Both runs are in `docs/evidence/2026-11-26-m4-4-development/historical-reproduction.log` (`e4e7a5a`). A re-report of a committed campaign repeats the flags that wrote its `SUMMARY.md` (R-361).
- 2026-11-26: Task 14 Step 2. Expected (spec §1.11): the M4.3 follow-up "eval-1 adjudication confirmed in the maintainer's stead" is closed in the branch's first commit beside the M4.4 rulings. Observed: `cd31ef1` added R-345 and roadmap row 4.4 but left that follow-up listed. The pre-registration commit removes it from `docs/roadmap.md`; its content stays recorded in R-344, R-340 and `docs/evidence/2026-11-25-corpus-v1-eval-1.md`. No code changed.
- 2026-11-26: Task 14 review (fix round 1). Expected: Task 15 Step 1's precondition (`HEAD` is `PREREG` or the diff touches only `docs/` and `evaluation/reports/`) keeps batch 1 the pre-registered experiment. Observed: it allows an edit of the pre-registration itself, and nothing compares the identity hashes a batch records with the pre-registered ones (only `instructionsHash` is pinned by a test). Task 15 Step 1 gains the drift guard of R-383: the pre-registration is unchanged since `PREREG`, and the batch `campaign.json` `contracts` and `instructionsHash` equal the smoke run-1 manifest's, the source of the pre-registration's identity table. The jq check can run only once `campaign.json` exists, which the fresh start writes immediately before its first attempt; a mismatch stops the batch before any of its records is used. Task 16 reuses Step 1. No code changed.
- 2026-11-27: Task 19 (A0 retained, R-386). Expected: `evaluation/build.gradle.kts` declares the replay's `campaign.json` as a test input, Step 6 re-reports a copy of the replay directory, and Step 3's `./gradlew :examples:shared-domain:jvmTest :evaluation:test` fails before the change. Observed: Task 18 was skipped, so no replay directory exists; both replay items are dropped, and Step 6 re-reports copies of batch 1, batch 2 and smoke run 1 (R-388). A0 changes no behaviour (spec §5), so the moved and added shared-domain tests pass before the change as after it; the failing run is the evaluation identity test against a stub `ContractIdentities.shipped()` (R-389). Removing the run paths also removed what only they used (R-387).
