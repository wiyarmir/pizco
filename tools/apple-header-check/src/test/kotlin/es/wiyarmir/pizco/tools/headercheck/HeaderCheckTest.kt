package es.wiyarmir.pizco.tools.headercheck

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class HeaderCheckTest {

  private fun fixture(name: String): String =
    checkNotNull(javaClass.classLoader.getResourceAsStream(name)) { "missing fixture $name" }
      .bufferedReader()
      .readText()

  /**
   * The module's own allow-list, read through the `exportedSymbols.file` system property the Gradle
   * test task sets, plus the names only the fixtures declare. Copying it into a resource would let
   * the two drift, and `clean.h` is the header the module actually ships.
   */
  private val allowList =
    HeaderCheck.parseAllowList(
      File(checkNotNull(System.getProperty("exportedSymbols.file")) { "run this through Gradle" })
        .readText()
    ) + "PizcoShapes"

  @Test
  fun `the module allow-list parses without comments or blanks`() {
    assertTrue("PizcoBase" in allowList && "PizcoPizco" in allowList, "got $allowList")
    assertTrue(allowList.none { it.isEmpty() || it.startsWith("#") }, "got $allowList")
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
  fun `every forbidden substring is detected`() {
    val violations = HeaderCheck.run(fixture("forbidden-substrings.h"), allowList)
    assertEquals(
      listOf("Arrow_", "KotlinUnit", "KotlinThrowable", "KotlinBase"),
      violations.filter { it.kind == ViolationKind.FORBIDDEN_SUBSTRING }.map { it.detail },
      "got $violations",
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
  fun `a parameterised dictionary or set is a generic leak`() {
    val violations = HeaderCheck.run(fixture("generic-leak.h"), allowList)
    // The third is a Kotlin array off an enum `values` accessor's line shape: permitted only there.
    assertEquals(
      listOf(
        "NSDictionary<NSString *, PizcoFoo *>",
        "NSSet<PizcoPizco *>",
        "PizcoKotlinArray<PizcoRunOutcome *>",
      ),
      violations.filter { it.kind == ViolationKind.GENERIC_LEAK }.map { it.detail },
      "got $violations",
    )
  }

  @Test
  fun `a nested generic is a leak even when the inner form is permitted`() {
    val violations = HeaderCheck.run(fixture("nested-generic.h"), allowList)
    assertEquals(
      listOf(
        "NSArray<NSArray<PizcoPizco *> *>",
        "NSDictionary<NSString *, NSArray<PizcoFoo *> *>",
      ),
      violations.filter { it.kind == ViolationKind.GENERIC_LEAK }.map { it.detail },
      "got $violations",
    )
  }

  @Test
  fun `a forward-declaration list skips the generic rule but not the identifier rule`() {
    val violations = HeaderCheck.run(fixture("forward-declaration-leak.h"), allowList)
    // `@class A, B<T>;` carries the runtime's own generic parameters, not signatures.
    assertEquals(
      listOf(
        Violation(
          ViolationKind.UNLISTED_IDENTIFIER,
          3,
          "PizcoStray",
          "@class PizcoKotlinArray<T>, PizcoKotlinEnum<E>, PizcoStray;",
        )
      ),
      violations,
      "got $violations",
    )
  }

  @Test
  fun `a leaked type in a conformance list is caught by the identifier and substring rules`() {
    val violations = HeaderCheck.run(fixture("conformance-leak.h"), allowList)
    // The declaration-line skip means no GENERIC_LEAK here; the other two rules must still fire.
    assertEquals(
      listOf(ViolationKind.FORBIDDEN_SUBSTRING, ViolationKind.UNLISTED_IDENTIFIER),
      violations.map { it.kind },
      "got $violations",
    )
    assertEquals(
      "PizcoKotlinx_serialization_jsonJsonElement",
      violations.last().detail,
      "got $violations",
    )
  }

  @Test
  fun `the runtime exception exemption does not reach a facade class`() {
    val violations = HeaderCheck.run(fixture("throwable-leak.h"), allowList)
    // The very shapes that are exempt inside PizcoKotlinThrowable are leaks inside a facade class:
    // the exemption is scoped by the enclosing @interface, not by the line alone.
    assertEquals(
      List(3) { ViolationKind.FORBIDDEN_SUBSTRING },
      violations.map { it.kind },
      "got $violations",
    )
    // The two exempt member shapes and a plain method returning a Throwable, all three rejected.
    assertEquals(listOf(7, 8, 9), violations.map { it.line }, "got $violations")
  }

  @Test
  fun `a facade class may not inherit from a runtime exception`() {
    val violations = HeaderCheck.run(fixture("runtime-superclass.h"), allowList)
    assertEquals(
      listOf(
        Violation(
          ViolationKind.RUNTIME_SUPERCLASS,
          6,
          "PizcoKotlinException",
          "@interface PizcoShapes : PizcoKotlinException",
        )
      ),
      violations,
      "got $violations",
    )
  }
}
