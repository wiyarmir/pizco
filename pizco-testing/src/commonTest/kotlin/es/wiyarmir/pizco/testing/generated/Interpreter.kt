package es.wiyarmir.pizco.testing.generated

import es.wiyarmir.pizco.testing.LedgerFault

private val OPS = listOf("A", "B", "C")

/** Weighted candidate order per kind. Order is stable; zero selects the first. */
private val KIND_ORDER =
  listOf(
    Kind.SEND,
    Kind.APPROVE,
    Kind.RECOVER,
    Kind.RECONCILE,
    Kind.REJECT,
    Kind.CANCEL_RUN,
    Kind.REOPEN,
  )
private val KIND_WEIGHT =
  mapOf(
    Kind.SEND to 6,
    Kind.APPROVE to 4,
    Kind.RECOVER to 4,
    Kind.RECONCILE to 2,
    Kind.REJECT to 2,
    Kind.CANCEL_RUN to 2,
    Kind.REOPEN to 2,
  )

/** Fraction of choice space (out of 256) reserved for an illegal variant of the chosen kind. */
private const val ILLEGAL_SHARE = 32

private class Choices(private val xs: List<Int>) {
  var i = 0
  val exhausted: Boolean
    get() = i >= xs.size

  fun next(): Int? = if (exhausted) null else xs[i++]

  fun <T> pick(candidates: List<T>, weight: (T) -> Int = { 1 }): T? {
    val x = next() ?: return null
    val total = candidates.sumOf(weight)
    var r = x % total
    for (c in candidates) {
      r -= weight(c)
      if (r < 0) return c
    }
    return candidates.last()
  }
}

fun interpret(choices: List<Int>): Sequence {
  val c = Choices(choices)
  val dedupe = (c.next() ?: return Sequence(false, emptyList())) % 2 == 1
  val model = ReferenceModel(dedupe)
  val ops = ArrayList<Operation>()
  fun apply(step: Int, op: Operation): Prediction {
    val p = model.predict(step, op)
    ops += op
    model.advance(step, op, p, Observations.of(p))
    if (p.captures && p.refusal == null) model.bind(step, es.wiyarmir.pizco.ActionKey("sym-$step"))
    return p
  }
  while (!c.exhausted) {
    val step = ops.size + 1
    // The illegal flag comes first; the illegal share sits at the top of the range, so zero
    // selects the legal variant (§4.5).
    val illegal = (c.next() ?: break) >= 256 - ILLEGAL_SHARE
    val kinds = if (illegal) illegalKinds(model) else meaningfulKinds(model)
    val kind = c.pick(kinds) { KIND_WEIGHT[it]!! } ?: break
    val op = build(c, model, step, kind, illegal) ?: break
    val p = apply(step, op)
    if (op is Operation.CancelRun && p.refusal == null) {
      // Reopen always follows a cancel, without consuming a choice: the §2.4 oracle judges the
      // cancelled run there. The interpreter settles it as idle with its in-flight attempts
      // unresolved, so later ops stay conservative.
      val reopenStep = ops.size + 1
      apply(reopenStep, Operation.Reopen)
      model.settleAfterCancel(
        model.attempts
          .filter { it.step == step && it.status == AttemptStatus.IN_FLIGHT }
          .map { it to AttemptStatus.UNRESOLVED },
        Phase.IDLE,
        reopenStep,
      )
    }
  }
  return Sequence(dedupe, ops)
}

/** Kinds that make sense in the model's phase, in [KIND_ORDER]; selected when the flag is clear. */
private fun meaningfulKinds(model: ReferenceModel): List<Kind> {
  if (model.legalKinds() == setOf(Kind.REOPEN)) return listOf(Kind.REOPEN)
  val kinds =
    when (model.phase) {
      Phase.IDLE ->
        listOf(Kind.SEND, Kind.CANCEL_RUN, Kind.REOPEN) +
          if (model.unresolvedSteps().isNotEmpty()) listOf(Kind.RECONCILE) else emptyList()
      Phase.AWAITING_CONFIRMATION -> listOf(Kind.APPROVE, Kind.REJECT, Kind.REOPEN)
      Phase.RECOVERY_REQUIRED ->
        listOf(Kind.RECOVER, Kind.REOPEN) +
          if (model.unresolvedSteps().any { it != model.pausedAtStep }) listOf(Kind.RECONCILE)
          else emptyList()
      Phase.HELD -> listOf(Kind.REOPEN)
    }
  return kinds.sortedBy { KIND_ORDER.indexOf(it) }
}

/** Every kind when the illegal flag is set, unless the model only admits a reopen. */
private fun illegalKinds(model: ReferenceModel): List<Kind> = KIND_ORDER.filter {
  it in model.legalKinds()
}

private fun build(
  c: Choices,
  model: ReferenceModel,
  step: Int,
  kind: Kind,
  illegal: Boolean,
): Operation? =
  when (kind) {
    Kind.SEND -> {
      val script = script(c, model, forCancel = false) ?: return null
      if (illegal && model.phase == Phase.IDLE) Operation.Approve(Binding.Unknown)
      else Operation.Send(script)
    }
    Kind.APPROVE,
    Kind.REJECT -> {
      val binding = decisionBinding(c, model, illegal) ?: return null
      if (kind == Kind.APPROVE) Operation.Approve(binding) else Operation.Reject(binding)
    }
    Kind.RECOVER -> {
      val binding = recoveryBinding(c, model, illegal) ?: return null
      // Truthful to the ledger for the pending recovery (spec: no false resolutions); for an
      // illegal binding the resolution is irrelevant, the call is refused before it is read.
      val candidates =
        if (binding is Binding.FromStep && binding.step == model.pausedAtStep)
          model.truthfulResolutions(binding.step)
        else Resolution.entries
      val resolution = c.pick(candidates) ?: return null
      Operation.Recover(binding, resolution)
    }
    Kind.RECONCILE -> {
      val binding = reconcileBinding(c, model, illegal) ?: return null
      val truthful =
        if (binding is Binding.FromStep)
          model.truthfulResolutions(binding.step).filter { it != Resolution.ABORT }
        else emptyList()
      val candidates = truthful.ifEmpty { listOf(Resolution.SUCCEEDED, Resolution.DID_NOT_HAPPEN) }
      val resolution = c.pick(candidates) ?: return null
      Operation.Reconcile(binding, resolution)
    }
    Kind.CANCEL_RUN -> {
      if (model.phase != Phase.IDLE) return build(c, model, step, Kind.SEND, illegal)
      val script = script(c, model, forCancel = true) ?: return null
      val reachable = reachable(model, script)
      val barrier = c.pick(reachable) ?: return null
      val overlap = if (illegal) overlap(c) else null
      Operation.CancelRun(script, barrier, overlap)
    }
    Kind.REOPEN -> Operation.Reopen
  }

/**
 * A `CancelRun` script ([forCancel]) never carries a `Confirm` write nor a `StoreRefusal` slot
 * (spec §3.3): either would stop the run before the selected barrier could be held. Nor does a
 * write whose `op` has a cancel-settled unresolved attempt in [model]: the interpreter settles a
 * cancelled run's attempts conservatively (unresolved, no binding) while the harness may find them
 * never executed, so the write can really run, fire the refusal, and require a `Reopen` the
 * interpreter does not know to emit (spec §1.4).
 */
private fun script(c: Choices, model: ReferenceModel, forCancel: Boolean): Script? {
  val length = (c.pick(listOf(0, 1, 2)) ?: return null)
  val turns = ArrayList<Turn>()
  repeat(length) {
    val kind = c.pick(listOf("write", "read")) { if (it == "write") 3 else 1 } ?: return null
    if (kind == "read") turns += Turn.Read
    else {
      val op = c.pick(OPS) ?: return null
      val policies = buildList {
        add(Policy.ALLOW)
        if (!forCancel) add(Policy.CONFIRM)
        add(Policy.DENY)
      }
      val policy = c.pick(policies) { if (it == Policy.ALLOW) 3 else 1 } ?: return null
      val faults = buildList {
        add(Fault.NoFault)
        add(Fault.Ledger(LedgerFault.THROW_AFTER_COMMIT))
        add(Fault.Ledger(LedgerFault.THROW_BEFORE_COMMIT))
        add(Fault.Ledger(LedgerFault.FAILURE_BEFORE_COMMIT))
        if (!forCancel && !cancelSettledUnresolved(model, op)) add(Fault.StoreRefusal)
      }
      val fault = c.pick(faults) { if (it == Fault.NoFault) 4 else 1 } ?: return null
      turns += Turn.Write(op, policy, fault)
    }
  }
  val terminal =
    c.pick(listOf(Turn.Text, Turn.Ask, Turn.ModelError)) { if (it == Turn.Text) 3 else 1 }
      ?: return null
  turns += terminal
  return Script(turns)
}

private fun cancelSettledUnresolved(model: ReferenceModel, op: String): Boolean =
  model.attempts.any { it.op == op && it.status == AttemptStatus.UNRESOLVED && it.keyStep == null }

private fun decisionBinding(c: Choices, model: ReferenceModel, illegal: Boolean): Binding? {
  val current = model.pausedAtStep
  if (!illegal && current != null && model.phase == Phase.AWAITING_CONFIRMATION)
    return Binding.FromStep(current)
  val stale = model.stepsWithBindings().filter { it != current }
  return c.pick(listOf(Binding.Unknown) + stale.map { Binding.FromStep(it) })
}

private fun recoveryBinding(c: Choices, model: ReferenceModel, illegal: Boolean): Binding? {
  val current = model.pausedAtStep
  if (!illegal && current != null && model.phase == Phase.RECOVERY_REQUIRED)
    return Binding.FromStep(current)
  val stale = model.stepsWithBindings().filter { it != current }
  return c.pick(listOf(Binding.Unknown) + stale.map { Binding.FromStep(it) })
}

private fun reconcileBinding(c: Choices, model: ReferenceModel, illegal: Boolean): Binding? {
  val unresolved =
    model.unresolvedSteps().filter { model.phase == Phase.IDLE || it != model.pausedAtStep }
  if (!illegal && unresolved.isNotEmpty()) return c.pick(unresolved.map { Binding.FromStep(it) })
  val others = model.stepsWithBindings().filter { it !in unresolved }
  return c.pick(listOf(Binding.Unknown) + others.map { Binding.FromStep(it) })
}

private fun overlap(c: Choices): Operation? =
  c.pick(
    listOf(
      Operation.Send(Script(listOf(Turn.Text))),
      Operation.Approve(Binding.Unknown),
      Operation.Recover(Binding.Unknown, Resolution.ABORT),
      Operation.Reconcile(Binding.Unknown, Resolution.DID_NOT_HAPPEN),
    )
  )

/** Spec §3.3: reachable barrier targets for this script against the model state. */
fun reachable(model: ReferenceModel, script: Script): List<BarrierPoint> {
  val p = model.predict(Int.MAX_VALUE, Operation.Send(script))
  val first = p.entries.firstOrNull()
  val points = ArrayList<BarrierPoint>()
  if (first != null) {
    points += BarrierPoint.WRITE_STARTS
    if (first.commits) points += BarrierPoint.DOMAIN_COMMITS
    if (first.fault == Fault.NoFault) points += BarrierPoint.TOOL_RETURNS
  }
  points += BarrierPoint.PERSIST_BEGINS
  points += BarrierPoint.PERSIST_COMMITS
  points += BarrierPoint.RESULT_DELIVERED
  return points
}
