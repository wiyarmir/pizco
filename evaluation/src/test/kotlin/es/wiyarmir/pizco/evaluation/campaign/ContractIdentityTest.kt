package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.budget.EpochClock
import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import es.wiyarmir.pizco.examples.dinner.DinnerService
import es.wiyarmir.pizco.examples.dinner.DinnerToolNames
import es.wiyarmir.pizco.examples.dinner.DinnerTools
import es.wiyarmir.pizco.examples.dinner.InMemoryPlanRepository
import es.wiyarmir.pizco.examples.dinner.RecipeCatalogues
import es.wiyarmir.pizco.examples.dinner.SearchContract
import es.wiyarmir.pizco.examples.dinner.SearchContracts
import es.wiyarmir.pizco.examples.dinner.SearchRecipesTool
import es.wiyarmir.pizco.examples.dinner.ToolIdentity
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/**
 * The advertised-interface and output-contract identities of each arm against A0's (spec §1.3, §2):
 * each arm changes exactly what it claims to. JVM-only, since common code has no SHA-256.
 */
class ContractIdentityTest {
  private val a0 = ContractIdentities.of(SearchContracts.A0)
  private val others = DinnerToolNames.ALL - DinnerToolNames.SEARCH

  private fun ContractRecord.spec(name: String) = toolSpecs.single { it.name == name }

  private fun ContractRecord.output(name: String) = outputContract.single { it.name == name }

  private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") {
      "%02x".format(it)
    }

  /** The SHA-256 of `search_recipes`'s rendered input schema with every description removed. */
  private fun inputSchemaWithoutDescriptions(contract: SearchContract): String {
    val spec =
      DinnerTools.registry(
          DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository()),
          EpochClock { 0L },
          contract = contract,
        )
        .specs(setOf(DinnerToolNames.SEARCH))
        .single()
    val schema = PizcoJson.parseToJsonElement(ToolIdentity.inputSchema(spec))
    return sha256(PizcoJson.encodeToString(JsonElement.serializer(), stripDescriptions(schema)))
  }

  private fun stripDescriptions(element: JsonElement): JsonElement =
    when (element) {
      is JsonObject ->
        JsonObject(
          element.filterKeys { it != "description" }.mapValues { stripDescriptions(it.value) }
        )
      is JsonArray -> JsonArray(element.map { stripDescriptions(it) })
      else -> element
    }

  private fun assertOtherToolsEqualA0s(record: ContractRecord) {
    for (name in others) {
      assertEquals(a0.spec(name), record.spec(name), "${record.id} $name tool spec")
      assertEquals(a0.output(name), record.output(name), "${record.id} $name output")
    }
  }

  @Test
  fun everyContractRecordsTheFourToolsInRegistrationOrder() {
    for (contract in SearchContracts.ALL) {
      val record = ContractIdentities.of(contract)
      assertEquals(contract.id, record.id)
      val order =
        listOf(
          DinnerToolNames.SEARCH,
          DinnerToolNames.GET_RECIPE,
          DinnerToolNames.SAVE_PLAN,
          DinnerToolNames.GET_PLAN,
        )
      assertEquals(order, record.toolSpecs.map { it.name })
      assertEquals(order, record.outputContract.map { it.name })
      for (hash in
        record.toolSpecs.flatMap { listOf(it.descriptionSha256, it.inputSchemaSha256) } +
          record.outputContract.map { it.descriptorSha256 }) {
        assertEquals(64, hash.length, hash)
      }
    }
  }

  @Test
  fun theOutputIdentityIsTheSha256OfTheCanonicalRendering() {
    val tool =
      SearchRecipesTool(
        DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository()),
        SearchContracts.B,
      )
    assertEquals(
      sha256(ToolIdentity.output(tool.outputSerializer.descriptor)),
      ContractIdentities.of(SearchContracts.B).output(DinnerToolNames.SEARCH).descriptorSha256,
    )
    assertEquals(
      sha256(SearchContracts.B.descriptions.tool),
      ContractIdentities.of(SearchContracts.B).spec(DinnerToolNames.SEARCH).descriptionSha256,
    )
  }

  @Test
  fun armAChangesOnlyTheAdvertisedInterface() {
    val a = ContractIdentities.of(SearchContracts.A)
    val search = a.spec(DinnerToolNames.SEARCH)
    val control = a0.spec(DinnerToolNames.SEARCH)
    assertEquals(1, search.version)
    assertNotEquals(control.descriptionSha256, search.descriptionSha256)
    assertNotEquals(control.inputSchemaSha256, search.inputSchemaSha256)
    assertEquals(
      inputSchemaWithoutDescriptions(SearchContracts.A0),
      inputSchemaWithoutDescriptions(SearchContracts.A),
      "the input schema differs only through its descriptions",
    )
    assertEquals(a0.outputContract, a.outputContract, "every output hash equals A0's")
    assertOtherToolsEqualA0s(a)
  }

  @Test
  fun armBChangesTheOutputContractAndVersion() {
    val b = ContractIdentities.of(SearchContracts.B)
    assertEquals(2, b.spec(DinnerToolNames.SEARCH).version)
    assertEquals(1, a0.spec(DinnerToolNames.SEARCH).version)
    assertNotEquals(
      a0.output(DinnerToolNames.SEARCH).descriptorSha256,
      b.output(DinnerToolNames.SEARCH).descriptorSha256,
    )
    assertOtherToolsEqualA0s(b)
  }

  @Test
  fun armCChangesVersionAndQueryDescriptionNotOutput() {
    val c = ContractIdentities.of(SearchContracts.C)
    val search = c.spec(DinnerToolNames.SEARCH)
    val control = a0.spec(DinnerToolNames.SEARCH)
    assertEquals(2, search.version)
    assertEquals(control.descriptionSha256, search.descriptionSha256, "tool description kept")
    assertNotEquals(control.inputSchemaSha256, search.inputSchemaSha256, "query description")
    assertEquals(
      inputSchemaWithoutDescriptions(SearchContracts.A0),
      inputSchemaWithoutDescriptions(SearchContracts.C),
    )
    assertEquals(a0.outputContract, c.outputContract)
    assertOtherToolsEqualA0s(c)
  }

  @Test
  fun instructionsHashIsTheSha256OfTheSystemPrompt() {
    assertEquals(sha256(DinnerInstructions.SYSTEM), ContractIdentities.instructionsHash())
    // The value the 2026-09-18 desktop-llama run sets recorded; never adjusted to the code.
    assertEquals(
      "52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4",
      ContractIdentities.instructionsHash(),
    )
  }
}
