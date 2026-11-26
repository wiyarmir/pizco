package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.evaluation.ReportJson
import es.wiyarmir.pizco.evaluation.live.BudgetRecord
import es.wiyarmir.pizco.evaluation.live.Disposition
import es.wiyarmir.pizco.evaluation.live.ModelRecord
import es.wiyarmir.pizco.evaluation.live.testAttempt
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class CampaignStoreTest {
  @TempDir lateinit var root: Path

  private fun manifest(
    seedBase: Int = 1,
    deadline: Long? = null,
    contracts: List<ContractRecord>? = null,
    plan: List<PlanEntry> =
      CampaignPlan.build(
        listOf("a", "b"),
        1,
        seedBase,
        contracts = contracts?.map { it.id } ?: listOf(null),
      ),
    instructionsHash: String? = null,
  ) =
    CampaignManifest(
      evaluationVersion = "1",
      corpusVersion = "corpus-v1",
      corpusHash = "hash",
      frozenCommit = null,
      headCommit = "head",
      createdAt = 1_000,
      deadlineEpochMillis = deadline,
      repeats = 1,
      seedBase = seedBase,
      cells = ALL_CELLS.map { "${it.tools.name}/${it.grammar.label}" },
      candidate = ModelRecord("c", digest = "dc"),
      reference = ModelRecord("r", digest = "dr"),
      engineBuild = "engine",
      budgets = BudgetRecord(8, 12, 60_000),
      plan = plan,
      instructionsHash = instructionsHash,
      contracts = contracts,
    )

  private fun store(m: CampaignManifest = manifest()) = CampaignStore(root).also { it.create(m) }

  private val entry
    get() = manifest().plan.first()

  private fun names(e: PlanEntry) = e.dir(root).listDirectoryEntries().map { it.name }.toSet()

  @Test
  fun createThenManifestRoundTrips() {
    val m = manifest()
    assertEquals(m, store(m).manifest())
  }

  @Test
  fun createIntoAnOccupiedRootIsRefused() {
    store()
    assertFailsWith<IllegalStateException> { CampaignStore(root).create(manifest()) }
  }

  @Test
  fun aNeverStartedEntryHasNoFiles() {
    val s = store()
    assertEquals(EntryState.NeverStarted, s.stateOf(entry))
    assertFalse(entry.dir(root).exists())
  }

  @Test
  fun beginWritesStartedAndEventsBeforeAnyRecord() {
    val s = store()
    s.begin(entry, 7).event("""{"k":1}""")
    val stem = entry.fileStem()
    assertEquals(setOf("$stem.started.json", "$stem.events.jsonl"), names(entry))
    assertEquals(
      """{"k":1}""",
      entry.dir(root).resolve("$stem.events.jsonl").toFile().readText().trim(),
    )
    assertEquals(7, assertIs<EntryState.Interrupted>(s.stateOf(entry)).started.executionOrdinal)
  }

  @Test
  fun completeWritesTheFinalRecordAtomicallyAndKeepsCompanions() {
    val s = store()
    val record = testAttempt(taskId = entry.taskId)
    s.begin(entry, 0).complete(record, emptyList())
    val stem = entry.fileStem()
    assertEquals(setOf("$stem.json", "$stem.started.json", "$stem.events.jsonl"), names(entry))
    assertEquals(record, assertIs<EntryState.Completed>(s.stateOf(entry)).attempt.record)
    assertEquals(1, s.attempts().size)
  }

  @Test
  fun anInterruptedEntryIsDetectedAndQuarantinedWithIndexOne() {
    val s = store()
    s.begin(entry, 0)
    assertEquals(1, assertIs<EntryState.Interrupted>(s.stateOf(entry)).n)
    val stem = entry.fileStem()
    assertEquals("$stem.interrupted-1", s.quarantineInterrupted(entry))
    assertEquals(
      setOf("$stem.interrupted-1.started.json", "$stem.interrupted-1.events.jsonl"),
      names(entry),
    )
    assertEquals(EntryState.NeverStarted, s.stateOf(entry))
  }

  @Test
  fun beginRefusesACompletedEntryAndLeavesItsFilesUntouched() {
    val s = store()
    s.begin(entry, 0).complete(testAttempt(taskId = entry.taskId), emptyList())
    val final = entry.dir(root).resolve("${entry.fileStem()}.json")
    val before = names(entry)
    val bytes = Files.readAllBytes(final)
    assertFailsWith<IllegalStateException> { s.begin(entry, 1) }
    assertEquals(before, names(entry))
    assertTrue(bytes.contentEquals(Files.readAllBytes(final)))
  }

  @Test
  fun quarantineRefusesACompletedEntry() {
    val s = store()
    s.begin(entry, 0).complete(testAttempt(taskId = entry.taskId), emptyList())
    val before = names(entry)
    assertFailsWith<IllegalStateException> { s.quarantineInterrupted(entry) }
    assertEquals(before, names(entry))
  }

  @Test
  fun quarantineRefusesANeverStartedEntry() {
    val s = store()
    assertFailsWith<IllegalStateException> { s.quarantineInterrupted(entry) }
    assertFalse(entry.dir(root).exists())
  }

  @Test
  fun aSecondInterruptionGetsIndexTwo() {
    val s = store()
    s.begin(entry, 0)
    s.quarantineInterrupted(entry)
    s.begin(entry, 1)
    assertEquals(2, assertIs<EntryState.Interrupted>(s.stateOf(entry)).n)
    assertEquals("${entry.fileStem()}.interrupted-2", s.quarantineInterrupted(entry))
  }

  @Test
  fun aRestartAfterQuarantineStillListsEveryPriorInterruption() {
    val s = store()
    repeat(2) {
      s.begin(entry, it)
      s.quarantineInterrupted(entry)
    }
    val fresh = CampaignStore(root)
    val stem = entry.fileStem()
    assertEquals(EntryState.NeverStarted, fresh.stateOf(entry))
    assertEquals(
      listOf("$stem.interrupted-1", "$stem.interrupted-2"),
      fresh.priorInterruptions(entry),
    )
  }

  @Test
  fun aReplacementRecordsWhatItReplaces() {
    val s = store()
    s.begin(entry, 0)
    val gone = s.quarantineInterrupted(entry)
    s.begin(entry, 1).complete(testAttempt(taskId = entry.taskId), listOf(gone))
    assertEquals(listOf(gone), s.attempts().single().replaces)
    assertTrue(entry.dir(root).resolve("$gone.started.json").exists())
  }

  @Test
  fun anUndecodableFinalRecordThrowsHarnessDefect() {
    val s = store()
    Files.createDirectories(entry.dir(root))
    entry.dir(root).resolve("${entry.fileStem()}.json").writeText("{not json")
    val e = assertFailsWith<IllegalStateException> { s.stateOf(entry) }
    assertContains(e.message!!, "harness defect")
  }

  @Test
  fun progressCountsCompletedInterruptedAndUnrunPerModelAndCell() {
    val s = store()
    val plan = s.manifest().plan
    s.begin(plan[0], 0).complete(testAttempt(taskId = plan[0].taskId), emptyList())
    s.begin(plan[1], 1)
    val p = s.progress()
    assertEquals(1, p.completed.getValue(plan[0].progressKeyForTest()))
    assertEquals(1, p.interrupted.getValue(plan[1].progressKeyForTest()))
    assertEquals(16 - 2, p.unrun.values.sum())
    assertEquals(1, p.completed.values.sum())
    assertEquals(null, p.finishedAt)
    assertContains(p.completed.keys, "candidate/all/constrained")
    s.writeProgress()
    assertTrue(root.resolve("progress.json").exists())
  }

  @Test
  fun verifySameAcceptsTheSameManifest() {
    store().verifySame(manifest())
  }

  @Test
  fun resumeWithDifferentSeedBaseIsRefused() {
    val s = store()
    assertFailsWith<IllegalArgumentException> { s.verifySame(manifest().copy(seedBase = 2)) }
      .also { assertContains(it.message!!, "seedBase") }
  }

  @Test
  fun resumeWithADifferentMaxRepairsIsRefused() {
    val s = store(manifest().copy(budgets = BudgetRecord(8, 12, 60_000, maxRepairs = 1)))
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(manifest().copy(budgets = BudgetRecord(8, 12, 60_000, maxRepairs = 2)))
      }
      .also { assertContains(it.message!!, "budgets") }
  }

  @Test
  fun resumeWithADifferentDeadlineIsRefused() {
    val s = store()
    assertFailsWith<IllegalArgumentException> { s.verifySame(manifest(deadline = 5)) }
      .also { assertContains(it.message!!, "deadlineEpochMillis") }
  }

  @Test
  fun resumeWithADifferentEvaluationVersionIsRefused() {
    val s = store()
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(manifest().copy(evaluationVersion = "2"))
      }
      .also { assertContains(it.message!!, "evaluationVersion") }
  }

  @Test
  fun resumeWithADifferentFrozenCommitIsRefused() {
    val s = store()
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(manifest().copy(frozenCommit = "abc123"))
      }
      .also { assertContains(it.message!!, "frozenCommit") }
  }

  @Test
  fun resumeWithADifferentModeOrLabelIsRefused() {
    val s = store()
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(manifest().copy(mode = CampaignMode.exploratory))
      }
      .also { assertContains(it.message!!, "mode") }
    assertFailsWith<IllegalArgumentException> { s.verifySame(manifest().copy(label = "other")) }
      .also { assertContains(it.message!!, "label") }
  }

  @Test
  fun resumeWithADifferentEngineBuildIsRefused() {
    val s = store()
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(manifest().copy(engineBuild = "other"))
      }
      .also { assertContains(it.message!!, "engineBuild") }
  }

  @Test
  fun resumeWithADifferentServingConfigIsRefused() {
    val s = store()
    val m = manifest()
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(m.copy(candidate = m.candidate.copy(servingConfig = """{"ctx":8192}""")))
      }
      .also { assertContains(it.message!!, "candidate.servingConfig") }
    assertFailsWith<IllegalArgumentException> {
        s.verifySame(m.copy(reference = m.reference.copy(servingConfig = """{"ctx":8192}""")))
      }
      .also { assertContains(it.message!!, "reference.servingConfig") }
  }

  private val a0 = ContractIdentities.of(SearchContracts.A0)
  private val a = ContractIdentities.of(SearchContracts.A)
  private val b = ContractIdentities.of(SearchContracts.B)

  private fun refusal(stored: CampaignManifest, resumed: CampaignManifest): String {
    val s = store(stored)
    return assertFailsWith<IllegalArgumentException> { s.verifySame(resumed) }.message!!
  }

  @Test
  fun verifySameAcceptsTheSameContractsAndInstructions() {
    val m = manifest(contracts = listOf(a0, b), instructionsHash = "i")
    store(m).verifySame(manifest(contracts = listOf(a0, b), instructionsHash = "i"))
  }

  @Test
  fun resumeWithADifferentContractListIsRefused() {
    val message = refusal(manifest(contracts = listOf(a0, b)), manifest(contracts = listOf(a0, a)))
    assertContains(message, "contracts differs")
  }

  @Test
  fun resumeWithReorderedContractsIsRefused() {
    // `--contracts A,A0` for `A0,A` would silently re-pair attempts (Review Focus 1).
    val message = refusal(manifest(contracts = listOf(a0, a)), manifest(contracts = listOf(a, a0)))
    assertContains(message, "contracts differs")
  }

  @Test
  fun resumeWithADifferentInstructionsHashIsRefused() {
    val message =
      refusal(
        manifest(contracts = listOf(a0), instructionsHash = "one"),
        manifest(contracts = listOf(a0), instructionsHash = "two"),
      )
    assertContains(message, "instructionsHash differs")
  }

  @Test
  fun resumeWithADifferentToolSpecIdentityIsRefused() {
    val changed =
      a0.copy(
        toolSpecs =
          a0.toolSpecs.mapIndexed { i, spec ->
            if (i == 0) spec.copy(inputSchemaSha256 = "0".repeat(64)) else spec
          }
      )
    assertEquals(a0.id, changed.id)
    val message = refusal(manifest(contracts = listOf(a0)), manifest(contracts = listOf(changed)))
    assertContains(message, "contracts differs")
  }

  @Test
  fun resumeWithADifferentOutputContractIdentityIsRefused() {
    // The stored and new manifests differ only in one output-contract hash: the input `toolSpecs`
    // and the plan are identical, so only the separate output identity can refuse the resume.
    val changed =
      a0.copy(
        outputContract =
          a0.outputContract.mapIndexed { i, output ->
            if (i == 0) output.copy(descriptorSha256 = "0".repeat(64)) else output
          }
      )
    val stored = manifest(contracts = listOf(a0), instructionsHash = "i")
    val resumed = manifest(contracts = listOf(changed), instructionsHash = "i")
    assertEquals(stored.plan, resumed.plan)
    assertEquals(stored.contracts!!.single().toolSpecs, resumed.contracts!!.single().toolSpecs)
    assertEquals(stored.copy(contracts = resumed.contracts), resumed, "nothing else differs")
    assertContains(refusal(stored, resumed), "contracts differs")
  }

  @Test
  fun contractEntriesKeepTheirOwnProgressKeysAndStems() {
    val m = manifest(contracts = listOf(a0, b))
    val s = store(m)
    val plan = m.plan
    val first = plan.first { it.contract == "B" }
    s.begin(first, 0).complete(testAttempt(taskId = first.taskId))
    val p = s.progress()
    assertEquals(
      setOf("A0", "B")
        .flatMap { c ->
          ModelRole.entries.flatMap { model ->
            ALL_CELLS.map { "$c/${model.name}/${it.tools.name}/${it.grammar.label}" }
          }
        }
        .toSet(),
      p.completed.keys,
    )
    assertEquals(1, p.completed.getValue("B/${first.progressKeyForTest()}"))
    assertTrue(first.dir(root).resolve("B-${first.copy(contract = null).fileStem()}.json").exists())
    assertEquals(EntryState.NeverStarted, s.stateOf(first.copy(contract = "A0")))
  }

  @Test
  fun startedAndManifestAreWrittenAtomically() {
    // What an interrupted publication leaves behind: a truncated temporary file, never a truncated
    // final one. A stale manifest temp is another invocation's and is left alone; the started
    // record's fixed-name temp is replaced. Only decodable final files are published.
    Files.createDirectories(root)
    val stale = root.resolve("campaign-stale.json.tmp")
    stale.writeText("{\"evaluationVers")
    val s = store()
    val stem = entry.fileStem()
    Files.createDirectories(entry.dir(root))
    entry.dir(root).resolve("$stem.started.json.tmp").writeText("{\"entry\":{\"ta")
    assertEquals(EntryState.NeverStarted, s.stateOf(entry), "a temporary file is not a start")

    s.begin(entry, 3).close()

    val leftovers =
      Files.walk(root).use { paths -> paths.filter { it.name.endsWith(".tmp") }.toList() }
    assertEquals(listOf(stale), leftovers, "no temp file of this invocation remains")
    assertEquals(manifest(), CampaignStore(root).manifest())
    assertEquals(setOf("$stem.started.json", "$stem.events.jsonl"), names(entry))
    val started = assertIs<EntryState.Interrupted>(CampaignStore(root).stateOf(entry)).started
    assertEquals(StartedRecord(entry, started.startedAt, 3), started)
  }

  @Test
  fun competingCreatorsPublishExactlyOneManifest() {
    repeat(200) { round ->
      val dir = root.resolve("round-$round")
      val manifests = listOf(manifest(seedBase = 1), manifest(seedBase = 2))
      val barrier = CyclicBarrier(2)
      val outcomes =
        manifests
          .map { m ->
            val result = AtomicReference<Result<Unit>>()
            val thread = Thread {
              barrier.await()
              result.set(runCatching { CampaignStore(dir).create(m) })
            }
            thread.start()
            thread to result
          }
          .map { (thread, result) ->
            thread.join()
            result.get()
          }

      val winners = manifests.filterIndexed { i, _ -> outcomes[i].isSuccess }
      assertEquals(1, winners.size, "round $round: $outcomes")
      assertEquals(winners.single(), CampaignStore(dir).manifest(), "round $round")
      assertEquals(listOf("campaign.json"), dir.listDirectoryEntries().map { it.name })
    }
  }

  @Test
  fun aStopBetweenTheTwoQuarantineMovesIsCompletedUnderTheSameIndex() {
    val s = store()
    s.begin(entry, 0).use { it.event("""{"k":1}""") }
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    // The first of the two moves happened; the stop came before the second.
    Files.move(dir.resolve("$stem.events.jsonl"), dir.resolve("$stem.interrupted-1.events.jsonl"))
    assertEquals(1, assertIs<EntryState.Interrupted>(s.stateOf(entry)).n)

    assertEquals("$stem.interrupted-1", s.quarantineInterrupted(entry))

    assertEquals(
      setOf("$stem.interrupted-1.started.json", "$stem.interrupted-1.events.jsonl"),
      names(entry),
    )
    assertEquals(listOf("$stem.interrupted-1"), s.priorInterruptions(entry))
    assertEquals(1, s.priorInterruptions(entry).size)
    assertEquals(EntryState.NeverStarted, s.stateOf(entry))
    assertEquals(
      """{"k":1}""",
      dir.resolve("$stem.interrupted-1.events.jsonl").toFile().readText().trim(),
    )
  }

  @Test
  fun aQuarantinedStartWithoutEventsIsNotReopenedByTheNextInterruption() {
    val s = store()
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    s.begin(entry, 0).close()
    // A stop between publishing the started record and opening the events log.
    Files.delete(dir.resolve("$stem.events.jsonl"))
    assertEquals("$stem.interrupted-1", s.quarantineInterrupted(entry))
    s.begin(entry, 1).close()

    assertEquals("$stem.interrupted-2", s.quarantineInterrupted(entry))

    assertEquals(
      setOf(
        "$stem.interrupted-1.started.json",
        "$stem.interrupted-2.started.json",
        "$stem.interrupted-2.events.jsonl",
      ),
      names(entry),
    )
  }

  @Test
  fun anInfrastructureFinalRecordCountsAsCompletedButNotResolved() {
    val s = store()
    s.begin(entry, 0).complete(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
    val key = entry.progressKeyForTest()

    val p = s.progress()

    assertEquals(1, p.completed.getValue(key))
    assertEquals(0, assertNotNull(p.resolved).getValue(key))
    assertEquals(
      1,
      assertNotNull(p.unresolved).getValue(key).getValue(Unresolved.infrastructure_failure),
    )
    assertEquals(false, p.complete)
    assertEquals(null, p.finishedAt)
  }

  @Test
  fun progressCountsEveryUnresolvedCausePerModelAndCell() {
    // One task: every model × cell key holds exactly one entry.
    val m = manifest(plan = CampaignPlan.build(listOf("a"), 1, 1))
    val plan = m.plan
    val s = store(m)
    val causes =
      listOf(
        Disposition.MODEL_OUTCOME,
        Disposition.INFRASTRUCTURE_FAILURE,
        Disposition.HARNESS_DEFECT,
        Disposition.UNSUPPORTED_CAPABILITY,
      )
    causes.forEachIndexed { i, d ->
      s.begin(plan[i], i).complete(recordFor(plan[i], disposition = d))
    }
    s.begin(plan[4], 4)
    // Quarantined, its replacement not yet begun: still an interrupted entry, not an unrun one.
    s.begin(plan[5], 5)
    s.quarantineInterrupted(plan[5])
    s.writeProgress()

    val p = s.progress()

    val expected =
      listOf(
        null,
        Unresolved.infrastructure_failure,
        Unresolved.harness_defect,
        Unresolved.unsupported_capability,
        Unresolved.interrupted,
        Unresolved.interrupted,
      )
    expected.forEachIndexed { i, cause ->
      val key = plan[i].progressKeyForTest()
      val counts = assertNotNull(p.unresolved).getValue(key)
      assertEquals(Unresolved.entries.toSet(), counts.keys, key)
      assertEquals(if (cause == null) 1 else 0, assertNotNull(p.resolved).getValue(key), key)
      for (u in Unresolved.entries) {
        assertEquals(if (u == cause) 1 else 0, counts.getValue(u), "$key $u")
      }
    }
    assertEquals(8 - 6, assertNotNull(p.unresolved).values.sumOf { it.getValue(Unresolved.unrun) })
    assertEquals(1, assertNotNull(p.resolved).values.sum())
    assertEquals(false, p.complete)
    assertEquals(1, p.unrun.getValue(plan[5].progressKeyForTest()), "unrun keeps its meaning")
    assertEquals(
      p,
      ReportJson.decodeFromString(Progress.serializer(), root.resolve("progress.json").readText()),
    )
  }

  private fun completeInfrastructure(s: CampaignStore, ordinal: Int) =
    s.begin(entry, ordinal).use {
      it.event("""{"execution":$ordinal}""")
      it.complete(recordFor(entry, disposition = Disposition.INFRASTRUCTURE_FAILURE))
    }

  @Test
  fun anInfrastructureRecordIsRetiredUnderNumberedRetryStems() {
    val s = store()
    val stem = entry.fileStem()
    completeInfrastructure(s, 0)

    assertEquals("$stem.retry-1", s.retireForRetry(entry))

    assertEquals(
      setOf("$stem.retry-1.json", "$stem.retry-1.started.json", "$stem.retry-1.events.jsonl"),
      names(entry),
    )
    assertEquals(EntryState.NeverStarted, s.stateOf(entry), "the entry can begin again")
    completeInfrastructure(s, 1)
    assertEquals("$stem.retry-2", s.retireForRetry(entry))
    assertEquals(listOf("$stem.retry-1", "$stem.retry-2"), CampaignStore(root).priorRetries(entry))
    assertEquals(
      """{"execution":0}""",
      entry.dir(root).resolve("$stem.retry-1.events.jsonl").toFile().readText().trim(),
      "the retired execution's events are retained",
    )
  }

  @Test
  fun retirementRefusesEverythingButAnInfrastructureFinalRecord() {
    val s = store()
    assertFailsWith<IllegalStateException> { s.retireForRetry(entry) }
    s.begin(entry, 0)
    assertFailsWith<IllegalStateException> { s.retireForRetry(entry) }
    s.quarantineInterrupted(entry)
    s.begin(entry, 1).complete(recordFor(entry, disposition = Disposition.HARNESS_DEFECT))
    val before = names(entry)
    assertFailsWith<IllegalStateException> { s.retireForRetry(entry) }
    assertEquals(before, names(entry), "a harness defect is never retired")
    assertEquals(emptyList(), s.priorRetries(entry))
  }

  @Test
  fun aStopBetweenTheRetirementMovesIsCompletedUnderTheSameIndex() {
    val s = store()
    val dir = entry.dir(root)
    val stem = entry.fileStem()
    completeInfrastructure(s, 0)
    // The events log and the started record moved; the stop came before the final record moved.
    for (suffix in listOf("events.jsonl", "started.json")) {
      Files.move(dir.resolve("$stem.$suffix"), dir.resolve("$stem.retry-1.$suffix"))
    }
    assertIs<EntryState.Completed>(s.stateOf(entry))

    assertEquals("$stem.retry-1", s.retireForRetry(entry))

    assertEquals(
      setOf("$stem.retry-1.json", "$stem.retry-1.started.json", "$stem.retry-1.events.jsonl"),
      names(entry),
    )
    assertEquals(listOf("$stem.retry-1"), s.priorRetries(entry))
    assertEquals(EntryState.NeverStarted, s.stateOf(entry))
  }

  private fun PlanEntry.progressKeyForTest() =
    "${model.name}/${cell.tools.name}/${cell.grammar.label}"
}
