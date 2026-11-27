package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.tool.ToolSpec
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The shipped `search_recipes` against the identities development batch 1 recorded for A0, the arm
 * retained (spec §5, R-386): `evaluation/reports/2026-11-26-development-v2-batch-1/campaign.json`.
 * JVM-only, since common code has no SHA-256.
 */
class ShippedSearchContractIdentityTest {
  private fun sha256(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") {
      "%02x".format(it)
    }

  @Test
  fun shippedHashesEqualTheSelectedArmsRecordedHashes() {
    val tool = SearchRecipesTool(DinnerService(RecipeCatalogues.V1, InMemoryPlanRepository()))
    val spec = ToolSpec(tool.name, tool.version, tool.description, tool.inputSchema)

    assertEquals(1, spec.version)
    assertEquals(
      "edfb85021900ef8f80713302d4ada738fa9e61907c7bc8bca8b515548a96fba6",
      sha256(spec.description),
      "descriptionSha256",
    )
    assertEquals(
      "48f5b431483bbea6a2d248b3c363c260f3ffce4974162162b68d6bdf9c62ec6f",
      sha256(ToolIdentity.inputSchema(spec)),
      "inputSchemaSha256",
    )
    assertEquals(
      "d30338f7b0e4382bda1fc7cfd6849e4d6515bd88157c64ea3a118040e65147f4",
      sha256(ToolIdentity.output(tool.outputSerializer.descriptor)),
      "descriptorSha256",
    )
  }
}
