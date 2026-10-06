package es.wiyarmir.pizco.example.testing

import android.content.Context
import android.os.Bundle
import es.wiyarmir.pizco.example.config.AdapterHandle
import es.wiyarmir.pizco.example.session.SessionOwner
import java.io.File

/**
 * The debug-only test configuration of the example app (design §4.2).
 *
 * A launch intent carrying `pizco.script` puts the app under a script instead of a model, in a
 * storage namespace of the launcher's choosing, optionally suspended at one of the two death gates.
 * That is the whole surface the black-box process-death test (design §5) has: it runs in its own
 * process, kills this one, and can therefore configure the app only through `am start` and read it
 * only through the screen and the app's own files.
 *
 * Everything here is compiled into the debug build alone. The release build has no `pizco.script`,
 * no gate, no scripted adapter and no storage namespace: `src/debug` is simply not one of its
 * source sets, so this is a source-set split and not a `BuildConfig.DEBUG` branch.
 *
 * ## The namespace
 *
 * `storeDir` becomes `filesDir/ns/<storage>`, which holds this case's session store and shopping
 * list document. A launch **never** clears it: the death test relaunches the app over the same
 * namespace precisely to see what survived, and a launch that wiped its own evidence would prove
 * nothing. Whoever wants a fresh namespace clears it before the first launch of a case.
 */
object TestLaunch {

  const val EXTRA_SCRIPT: String = "pizco.script"
  const val EXTRA_CASE: String = "pizco.case"
  const val EXTRA_GATE: String = "pizco.gate"
  const val EXTRA_STORAGE: String = "pizco.storage"

  /** What the scripted model does. The test never picks these values; they are pinned here. */
  const val ITEM_NAME: String = "milk"

  /**
   * Above `ShoppingPolicy`'s confirmation threshold of 10, so the write goes through a real pending
   * confirmation — design §5 step 2 confirms it through the UI before the gate is reached.
   */
  const val QUANTITY: Int = 12

  /**
   * The one intended addition every script in a case names. `call-same-request-id` reuses it on
   * purpose: that is what makes step 6 a retry of the *same* operation rather than a second one.
   */
  const val REQUEST_ID: String = "death-request"

  /** The operation key `AddItemTool` mints for [REQUEST_ID] (R-128). */
  const val OPERATION_KEY: String = "add_item:$REQUEST_ID"

  enum class Script(val value: String) {
    /** One `add_item` call for [REQUEST_ID], then a final answer. */
    CallThenRespond("call-then-respond"),
    /** Text only: the relaunch script, which must not touch the list. */
    RespondOnly("respond-only"),
    /** The retry: the same `add_item` call with the same [REQUEST_ID], then a final answer. */
    CallSameRequestId("call-same-request-id"),
  }

  /** Where the tool suspends for ever, so the process can be killed at a known point. */
  enum class Gate {
    /** Before the domain effect, after core has persisted the unresolved WRITE record. */
    A,
    /** After the item and its ledger entry are committed, before the tool returns success. */
    B,
  }

  data class Configuration(
    val script: Script,
    val case: String,
    val gate: Gate?,
    val storage: String,
  )

  /**
   * The configuration a launch intent's extras name, or null when the intent carries no
   * `pizco.script` and the app must run exactly as it ships.
   *
   * Every other malformed input raises: a debug build that silently ignored an unknown script or a
   * missing namespace would run against the app's *real* files directory and quietly answer a
   * different question from the one the test asked.
   */
  fun parse(extras: Bundle?): Configuration? = parse { key -> extras?.getString(key) }

  /**
   * The same rules over a bare lookup, so they are ordinary logic with a JVM unit test rather than
   * something only an instrumented run can exercise.
   */
  fun parse(extra: (String) -> String?): Configuration? {
    val script = extra(EXTRA_SCRIPT)?.takeIf { it.isNotBlank() } ?: return null
    val parsed =
      Script.entries.firstOrNull { it.value == script }
        ?: throw IllegalArgumentException(
          "$EXTRA_SCRIPT=$script is not one of ${Script.entries.joinToString { it.value }}"
        )
    val case =
      extra(EXTRA_CASE)?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("$EXTRA_SCRIPT needs $EXTRA_CASE")
    val storage =
      extra(EXTRA_STORAGE)?.takeIf { it.isNotBlank() }
        ?: throw IllegalArgumentException("$EXTRA_SCRIPT needs $EXTRA_STORAGE")
    if (storage.any { !it.isLetterOrDigit() && it != '-' && it != '_' }) {
      throw IllegalArgumentException(
        "$EXTRA_STORAGE=$storage must be one path segment of letters, digits, '-' and '_'"
      )
    }
    val gate =
      extra(EXTRA_GATE)
        ?.takeIf { it.isNotBlank() }
        ?.let { name ->
          Gate.entries.firstOrNull { it.name == name }
            ?: throw IllegalArgumentException(
              "$EXTRA_GATE=$name is not one of ${Gate.entries.joinToString { it.name }}"
            )
        }
    return Configuration(parsed, case, gate, storage)
  }

  /** The scripted turns [script] plays, in order. */
  fun steps(script: Script): List<ScriptedStep> {
    val call =
      ScriptedModelAdapter.respond(
        text = "",
        calls = listOf(ScriptedModelAdapter.addItem(ITEM_NAME, QUANTITY, REQUEST_ID)),
      )
    return when (script) {
      Script.CallThenRespond -> listOf(call, ScriptedModelAdapter.respond("added $ITEM_NAME"))
      Script.RespondOnly -> listOf(ScriptedModelAdapter.respond("nothing to do"))
      Script.CallSameRequestId ->
        listOf(call, ScriptedModelAdapter.respond("added $ITEM_NAME again"))
    }
  }

  /** The storage namespace [configuration] runs in. Created on demand; never cleared here. */
  fun storeDir(context: Context, configuration: Configuration): File =
    File(context.filesDir, "ns/${configuration.storage}").apply { mkdirs() }

  /**
   * The dependencies the app runs with under [configuration]: the scripted adapter in place of a
   * model, the namespace in place of `filesDir`, and the gate's hooks in place of
   * [es.wiyarmir.pizco.example.domain.ToolHooks.NONE]. Everything else — the repository, the store,
   * the registry, the policy, the session — is the app's own.
   */
  fun deps(context: Context, configuration: Configuration): SessionOwner.Deps {
    DeathGates.reset(configuration)
    val adapter =
      ScriptedModelAdapter(steps(configuration.script), onRequest = { DeathGates.recordRequest() })
    return SessionOwner.Deps(
      storeDir = storeDir(context, configuration),
      adapterFactory = { AdapterHandle(adapter) {} },
      toolHooks = DeathGates.hooks(configuration),
    )
  }
}
