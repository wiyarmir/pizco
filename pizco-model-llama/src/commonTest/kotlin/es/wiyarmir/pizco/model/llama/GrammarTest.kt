package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class GrammarTest {

  private fun tool(name: String, schema: Schema.Obj = Schema.Obj(emptyMap())) =
    ToolSpec(name = name, version = 1, description = "the $name tool", inputSchema = schema)

  private fun rules(text: String): Map<String, String> =
    text
      .lines()
      .filter { it.contains("::=") }
      .associate { line ->
        val (head, body) = line.split("::=", limit = 2)
        head.trim() to body.trim()
      }

  @Test
  fun rootAlternatesTheThreeEnvelopesWhenToolsExist() {
    val rules = rules(GrammarBuilder.build(listOf(tool("add_item"))).text)
    assertEquals("respond | call | ask-user", rules.getValue("root"))
    assertTrue(rules.containsKey("call"))
    assertTrue(rules.containsKey("respond"))
    assertTrue(rules.containsKey("ask-user"))
  }

  @Test
  fun eachToolGetsItsOwnCallBranchCouplingNameToArguments() {
    val grammar = GrammarBuilder.build(listOf(tool("add_item"), tool("remove_item")))
    val rules = rules(grammar.text)

    assertEquals("call-0 | call-1", rules.getValue("call"))
    assertTrue(rules.getValue("call-0").contains("\\\"add_item\\\""), rules.getValue("call-0"))
    assertTrue(rules.getValue("call-0").contains("args-0"), rules.getValue("call-0"))
    assertTrue(rules.getValue("call-1").contains("\\\"remove_item\\\""), rules.getValue("call-1"))
    assertTrue(rules.getValue("call-1").contains("args-1"), rules.getValue("call-1"))
    assertTrue(rules.containsKey("args-0"))
    assertTrue(rules.containsKey("args-1"))
  }

  @Test
  fun anEmptyToolSetHasNoCallBranch() {
    val grammar = GrammarBuilder.build(emptyList())
    val rules = rules(grammar.text)

    assertEquals("respond | ask-user", rules.getValue("root"))
    assertFalse(rules.keys.any { it == "call" || it.startsWith("call-") }, rules.keys.toString())
    assertFalse(grammar.text.contains("\\\"call\\\""), grammar.text)
  }

  @Test
  fun propertiesKeepDeclarationOrderAndOptionalOnesNest() {
    val grammar =
      GrammarBuilder.build(
        listOf(
          tool(
            "add_item",
            Schema.Obj(
              properties =
                mapOf(
                  "name" to Schema.Str(),
                  "quantity" to Schema.Int(),
                  "note" to Schema.Str(),
                ),
              required = setOf("name", "quantity"),
            ),
          )
        )
      )
    val args = rules(grammar.text).getValue("args-0")

    assertTrue(args.indexOf("name") < args.indexOf("quantity"), args)
    assertTrue(args.indexOf("quantity") < args.indexOf("note"), args)
    assertTrue(args.contains(")?"), "the optional member is an optional sequence: $args")
    // Only the optional member is skippable.
    assertEquals(1, args.windowed(2).count { it == ")?" }, args)
  }

  @Test
  fun enumsBecomeLiteralAlternationsAndNullableAddsNull() {
    val grammar =
      GrammarBuilder.build(
        listOf(
          tool(
            "add_item",
            Schema.Obj(
              properties =
                mapOf(
                  "unit" to Schema.Str(enum = listOf("kg", "l")),
                  "note" to Schema.Nullable(Schema.Str()),
                ),
              required = setOf("unit", "note"),
            ),
          )
        )
      )
    val text = grammar.text

    assertTrue(text.contains("""("\"kg\"" | "\"l\"")"""), text)
    assertTrue(text.contains("""(string | "null")"""), text)
  }

  @Test
  fun unenforcedListsEverySkippedConstraintWithItsPath() {
    val grammar =
      GrammarBuilder.build(
        listOf(
          tool(
            "add_item",
            Schema.Obj(
              properties =
                mapOf(
                  "name" to Schema.Str(minLength = 1, maxLength = 40),
                  "quantity" to Schema.Int(minimum = 1, maximum = 99),
                  "tags" to
                    Schema.Arr(items = Schema.Str(minLength = 2), minItems = 1, maxItems = 3),
                  "price" to Schema.Nullable(Schema.Num(minimum = 0.0, maximum = 1.0)),
                ),
              required = setOf("name"),
            ),
          )
        )
      )

    assertEquals(
      listOf(
        Unenforced("add_item.name", UnenforcedConstraint.MIN_LENGTH),
        Unenforced("add_item.name", UnenforcedConstraint.MAX_LENGTH),
        Unenforced("add_item.quantity", UnenforcedConstraint.MINIMUM),
        Unenforced("add_item.quantity", UnenforcedConstraint.MAXIMUM),
        Unenforced("add_item.tags", UnenforcedConstraint.MIN_ITEMS),
        Unenforced("add_item.tags", UnenforcedConstraint.MAX_ITEMS),
        Unenforced("add_item.tags[]", UnenforcedConstraint.MIN_LENGTH),
        Unenforced("add_item.price", UnenforcedConstraint.MINIMUM),
        Unenforced("add_item.price", UnenforcedConstraint.MAXIMUM),
      ),
      grammar.unenforced,
    )
    assertEquals(
      UnenforcedConstraint.entries.toSet(),
      grammar.unenforced.map { it.constraint }.toSet(),
      "the fixture schema exercises all six unenforced constraints",
    )
  }

  /**
   * Bounded like llama.cpp's own JSON grammars: an unbounded `ws` lets a constrained sampler emit
   * whitespace until `maxOutputTokens`, which decodes as [DecodeResult.Truncated] and burns a
   * repair turn.
   */
  @Test
  fun whitespaceIsBounded() {
    listOf(GrammarBuilder.build(emptyList()), GrammarBuilder.build(listOf(tool("add_item"))))
      .forEach { grammar -> assertEquals("[ \\t\\n]{0,20}", rules(grammar.text).getValue("ws")) }
  }

  @Test
  fun sharedTerminalRulesArePresentExactlyOnce() {
    val text = GrammarBuilder.build(listOf(tool("add_item"))).text
    listOf("ws", "string", "char", "hex", "integer", "number").forEach { rule ->
      assertEquals(1, rules(text).keys.count { it == rule }, "rule $rule")
    }
  }
}
