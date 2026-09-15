package es.wiyarmir.pizco.model.llama

import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlinx.serialization.Serializable

/**
 * A schema constraint the grammar cannot express. Core's `SchemaValidator` remains the authority
 * for every one of them: the grammar narrows steering, never safety.
 */
@Serializable
public enum class UnenforcedConstraint {
  MIN_LENGTH,
  MAX_LENGTH,
  MINIMUM,
  MAXIMUM,
  MIN_ITEMS,
  MAX_ITEMS,
}

/** [constraint] at [path], e.g. `add_item.tags[]` for the items of an array property. */
@Serializable public data class Unenforced(val path: String, val constraint: UnenforcedConstraint)

public data class Grammar(val text: String, val unenforced: List<Unenforced>)

/** Builds the GBNF for the action envelope over a request's tool list. */
public object GrammarBuilder {

  public fun build(tools: List<ToolSpec>): Grammar {
    val rules = mutableListOf<String>()
    val branches = mutableListOf("respond")
    if (tools.isNotEmpty()) branches.add("call")
    branches.add("ask-user")

    rules.add("root ::= ${branches.joinToString(" | ")}")
    rules.add(
      "respond ::= \"{\" ws ${key(Envelope.ACTION)} ws \":\" ws ${lit(quoted(Envelope.RESPOND))} " +
        "ws \",\" ws ${key(Envelope.TEXT)} ws \":\" ws string ws \"}\""
    )
    if (tools.isNotEmpty()) {
      rules.add("call ::= ${tools.indices.joinToString(" | ") { "call-$it" }}")
    }
    rules.add(
      "ask-user ::= \"{\" ws ${key(Envelope.ACTION)} ws \":\" ws ${lit(quoted(Envelope.ASK_USER))} " +
        "ws \",\" ws ${key(Envelope.QUESTION)} ws \":\" ws string ws \"}\""
    )

    val unenforced = mutableListOf<Unenforced>()
    tools.forEachIndexed { index, tool ->
      rules.add(
        "call-$index ::= \"{\" ws ${key(Envelope.ACTION)} ws \":\" ws ${lit(quoted(Envelope.CALL))} " +
          "ws \",\" ws ${key(Envelope.TOOL)} ws \":\" ws ${lit(quoted(tool.name))} " +
          "ws \",\" ws ${key(Envelope.ARGUMENTS)} ws \":\" ws args-$index ws \"}\""
      )
      rules.add("args-$index ::= ${rule(tool.inputSchema, tool.name, unenforced)}")
    }

    rules.addAll(TERMINALS)
    return Grammar(rules.joinToString("\n") + "\n", unenforced)
  }

  private val TERMINALS =
    listOf(
      // Bounded like llama.cpp's own JSON grammars: an unbounded ws lets a constrained sampler
      // emit whitespace until maxOutputTokens, which surfaces as Truncated and burns a repair turn.
      "ws ::= [ \\t\\n]{0,20}",
      "string ::= \"\\\"\" char* \"\\\"\"",
      "char ::= [^\"\\\\] | \"\\\\\" (\"\\\"\" | \"\\\\\" | \"/\" | \"b\" | \"f\" | \"n\" | \"r\" | " +
        "\"t\" | \"u\" hex hex hex hex)",
      "hex ::= [0-9a-fA-F]",
      "integer ::= \"-\"? (\"0\" | [1-9] [0-9]*)",
      "number ::= integer (\".\" [0-9]+)? ([eE] [-+]? [0-9]+)?",
      "boolean ::= \"true\" | \"false\"",
    )

  private fun rule(schema: Schema, path: String, unenforced: MutableList<Unenforced>): String =
    when (schema) {
      is Schema.Str -> {
        schema.minLength?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MIN_LENGTH)) }
        schema.maxLength?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MAX_LENGTH)) }
        schema.enum?.let { values -> "(" + values.joinToString(" | ") { lit(quoted(it)) } + ")" }
          ?: "string"
      }
      is Schema.Bool -> "boolean"
      is Schema.Num -> {
        schema.minimum?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MINIMUM)) }
        schema.maximum?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MAXIMUM)) }
        "number"
      }
      is Schema.Int -> {
        schema.minimum?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MINIMUM)) }
        schema.maximum?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MAXIMUM)) }
        "integer"
      }
      is Schema.Arr -> {
        schema.minItems?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MIN_ITEMS)) }
        schema.maxItems?.let { unenforced.add(Unenforced(path, UnenforcedConstraint.MAX_ITEMS)) }
        val item = rule(schema.items, "$path[]", unenforced)
        "\"[\" ws ($item (ws \",\" ws $item)*)? ws \"]\""
      }
      is Schema.Obj -> {
        val members =
          schema.properties.entries.map { (name, property) ->
            Member(
              text = "${key(name)} ws \":\" ws ${rule(property, "$path.$name", unenforced)}",
              required = name in schema.required,
            )
          }
        val body = head(members, 0)
        if (body.isEmpty()) "\"{\" ws \"}\"" else "\"{\" ws $body ws \"}\""
      }
      is Schema.Nullable -> "(${rule(schema.inner, path, unenforced)} | \"null\")"
    }

  private class Member(val text: String, val required: Boolean)

  /** The members from [index] on, where the first one emitted carries no leading comma. */
  private fun head(members: List<Member>, index: Int): String {
    if (index >= members.size) return ""
    val member = members[index]
    if (member.required) return (member.text + " " + tail(members, index + 1)).trim()
    val rest = head(members, index + 1)
    val taken = (member.text + " " + tail(members, index + 1)).trim()
    val skippable = members.drop(index).none { it.required }
    return when {
      rest.isEmpty() -> "($taken)?"
      skippable -> "($taken | $rest)?"
      else -> "($taken | $rest)"
    }
  }

  /** The members from [index] on, each carrying its own leading comma. */
  private fun tail(members: List<Member>, index: Int): String {
    if (index >= members.size) return ""
    val member = members[index]
    val rest = tail(members, index + 1)
    val here = "ws \",\" ws ${member.text}"
    val self = if (member.required) here else "($here)?"
    return (self + " " + rest).trim()
  }

  private fun quoted(text: String) = "\"$text\""

  private fun key(name: String) = lit(quoted(name))

  /** A GBNF string literal holding [text] verbatim. */
  private fun lit(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
