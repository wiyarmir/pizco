package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SearchContract
import es.wiyarmir.pizco.examples.dinner.ToolDecorator
import es.wiyarmir.pizco.examples.dinner.ToolIdentity
import es.wiyarmir.pizco.tool.Tool
import java.security.MessageDigest
import kotlinx.serialization.Serializable

/**
 * The `search_recipes` contract a campaign runs, and records, without `--contracts` (spec §2.7):
 * the one the shared domain ships.
 */
const val SHIPPED_SEARCH_CONTRACT: String = "A0"

/**
 * The contract a record without a contract field ran: the one its frozen commit shipped (spec
 * §2.7). Fixed, whatever ships later.
 */
const val LEGACY_SEARCH_CONTRACT: String = "A0"

/** What the model is shown of one tool (spec §1.3). */
@Serializable
data class ToolSpecIdentity(
  val name: String,
  val version: Int,
  val descriptionSha256: String,
  val inputSchemaSha256: String,
)

/** The output shape and serialization the model receives from one tool (spec §1.3). */
@Serializable data class OutputContractIdentity(val name: String, val descriptorSha256: String)

/** One contract of a campaign with its advertised-interface and output-contract identities. */
@Serializable
data class ContractRecord(
  val id: String,
  val toolSpecs: List<ToolSpecIdentity>,
  val outputContract: List<OutputContractIdentity>,
)

/**
 * The recorded identities of spec §1.3. Behaviour (matching and the hint computation) is not
 * hashed: the manifest's `headCommit` and the contract tests that pin it identify it.
 */
object ContractIdentities {
  /**
   * The identities of the registry an attempt under [contract] builds, tool by tool in registration
   * order: the advertised interface from each tool's spec, and the output contract from each tool's
   * output serializer, captured as the registry is built. The tools are built over a throwaway
   * service; neither identity depends on its state.
   */
  fun of(contract: SearchContract): ContractRecord {
    val outputs = mutableListOf<OutputContractIdentity>()
    val capture =
      object : ToolDecorator {
        override fun <I, O> decorate(tool: Tool<I, O>): Tool<I, O> {
          outputs +=
            OutputContractIdentity(
              tool.name,
              sha256(ToolIdentity.output(tool.outputSerializer.descriptor)),
            )
          return tool
        }
      }
    val registry =
      DinnerTools.registry(
        DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository()),
        EpochClock { 0L },
        capture,
        contract,
      )
    val specs =
      registry.specs(registry.names).map { spec ->
        ToolSpecIdentity(
          name = spec.name,
          version = spec.version,
          descriptionSha256 = sha256(spec.description),
          inputSchemaSha256 = sha256(ToolIdentity.inputSchema(spec)),
        )
      }
    return ContractRecord(contract.id, specs, outputs.toList())
  }

  /** The SHA-256 of `DinnerInstructions.SYSTEM`, the system prompt every contract shares. */
  fun instructionsHash(): String = sha256(DinnerInstructions.SYSTEM)

  private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") {
      "%02x".format(it)
    }
}
