package es.wiyarmir.pizco.evaluation.campaign

import es.wiyarmir.pizco.examples.dinner.DinnerInstructions
import java.nio.file.Path
import java.nio.file.Paths
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The shipped contract's identities against the committed M4.4 manifests (spec §5): the batch that
 * measured A0, the arm retained (R-386), records exactly what this build advertises and returns,
 * and no M4.4 campaign ran another system prompt. Every manifest read here is a declared test
 * input.
 */
class ShippedContractIdentityTest {
  private val reports: Path = Paths.get(System.getProperty("reports.dir") ?: "reports")

  private fun manifest(relative: String): CampaignManifest =
    CampaignStore(reports.resolve(relative)).manifest()

  /** Every M4.4 `campaign.json`: each smoke run's, both development batches' and eval-2's. */
  private val m44 =
    listOf(
      "2026-11-26-smoke-v1/run-1",
      "2026-11-26-development-v2-batch-1",
      "2026-11-26-development-v2-batch-2",
      "2026-11-27-corpus-v2-eval-2",
    )

  @Test
  fun shippedIdentityEqualsTheDevelopmentCampaignsRecord() {
    val measured =
      manifest("2026-11-26-development-v2-batch-1").contracts.orEmpty().single {
        it.id == SHIPPED_SEARCH_CONTRACT
      }

    assertEquals("A0", SHIPPED_SEARCH_CONTRACT)
    assertEquals(measured, ContractIdentities.shipped())
  }

  @Test
  fun eval2RanTheShippedContractAlone() {
    assertEquals(
      ContractIdentities.shipped(),
      manifest("2026-11-27-corpus-v2-eval-2").contracts.orEmpty().single(),
    )
  }

  @Test
  fun instructionsHashIsUnchanged() {
    val sha256 =
      MessageDigest.getInstance("SHA-256")
        .digest(DinnerInstructions.SYSTEM.encodeToByteArray())
        .joinToString("") { "%02x".format(it) }
    // The value the 2026-09-18 desktop-llama run sets recorded; never adjusted to the code.
    assertEquals("52405be294332fe2dba89824870fd48a42b573299d3119b6344c3457b6864df4", sha256)
    assertEquals(sha256, ContractIdentities.instructionsHash())
    for (relative in m44) {
      assertEquals(sha256, manifest(relative).instructionsHash, relative)
    }
  }
}
