package es.wiyarmir.pizco.tools.headercheck

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HeaderCheckTest {

  private fun fixture(name: String): String =
    checkNotNull(javaClass.classLoader.getResourceAsStream(name)) { "missing fixture $name" }
      .bufferedReader()
      .readText()

  private val allowList = HeaderCheck.parseAllowList(fixture("allow-list.txt"))

  @Test
  fun `comment and blank lines are not symbols`() {
    assertTrue("PizcoBase" in allowList && "PizcoPizco" in allowList, "got $allowList")
    assertTrue(allowList.none { it.startsWith("#") }, "comments leaked into $allowList")
  }

  @Test
  fun `a header confined to the allow-list has no violations`() {
    assertEquals(emptyList(), HeaderCheck.run(fixture("clean.h"), allowList))
  }

  @Test
  fun `a leaked serialization type is a forbidden substring`() {
    val violations = HeaderCheck.run(fixture("leaked-kotlinx.h"), allowList)
    assertTrue(
      violations.any { it.kind == ViolationKind.FORBIDDEN_SUBSTRING && it.detail == "Kotlinx_" },
      "expected a Kotlinx_ violation, got $violations",
    )
    assertTrue(
      violations.any {
        it.kind == ViolationKind.UNLISTED_IDENTIFIER &&
          it.detail == "PizcoKotlinx_serialization_jsonJsonElement"
      },
      "expected the leaked identifier to be unlisted, got $violations",
    )
  }

  @Test
  fun `an interface outside the allow-list is an unlisted type`() {
    val violations = HeaderCheck.run(fixture("unlisted-interface.h"), allowList)
    assertEquals(1, violations.size, "got $violations")
    assertEquals(ViolationKind.UNLISTED_TYPE, violations.single().kind)
    assertEquals("PizcoStray", violations.single().detail)
  }

  @Test
  fun `a parameterised dictionary is a generic leak`() {
    val violations = HeaderCheck.run(fixture("generic-leak.h"), allowList)
    assertTrue(
      violations.any {
        it.kind == ViolationKind.GENERIC_LEAK && it.detail == "NSDictionary<NSString *, PizcoFoo *>"
      },
      "expected a generic leak, got $violations",
    )
  }
}
