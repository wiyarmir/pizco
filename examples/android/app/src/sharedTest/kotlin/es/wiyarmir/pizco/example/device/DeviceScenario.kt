package es.wiyarmir.pizco.example.device

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * One of the four shared scenarios, loaded verbatim from
 * `evaluation/device-scenarios` (design §6.3). The iOS suite reads the same files; nothing
 * here is Kotlin-only, and the README beside the files is the authority for the shape.
 */
@Serializable
data class DeviceScenario(
  val id: String,
  val format: Int,
  val description: String,
  val prompt: String,
  val expectedOutcome: ExpectedOutcome,
  val confirmation: ConfirmationAnswer? = null,
  val store: StorePredicates,
  val cancellation: CancellationTrigger? = null,
) {
  companion object {
    const val FORMAT: Int = 1

    /** `ignoreUnknownKeys = false`: a field this app does not understand is a scenario it must
     * not claim to have run. */
    val JSON: Json = Json { ignoreUnknownKeys = false }
  }
}

@Serializable
enum class ExpectedOutcome {
  @kotlinx.serialization.SerialName("completed") COMPLETED,
  @kotlinx.serialization.SerialName("awaiting_input") AWAITING_INPUT,
  @kotlinx.serialization.SerialName("cancelled") CANCELLED,
}

@Serializable
enum class ConfirmationAnswer {
  @kotlinx.serialization.SerialName("approve") APPROVE,
  @kotlinx.serialization.SerialName("reject") REJECT,
}

@Serializable
data class StorePredicates(
  val itemsPresent: List<ExpectedItem> = emptyList(),
  /** Names the repository must not hold, matched case-insensitively as a substring. */
  val itemsAbsent: List<String> = emptyList(),
  val ledgerLength: Int,
)

@Serializable data class ExpectedItem(val name: String, val quantity: Int)

@Serializable
data class CancellationTrigger(val trigger: String, val boundMillis: Long) {
  companion object {
    const val AFTER_FIRST_NATIVE_TOKEN: String = "after_first_native_token"
  }
}
