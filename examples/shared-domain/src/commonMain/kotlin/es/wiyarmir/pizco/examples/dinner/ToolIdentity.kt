package es.wiyarmir.pizco.examples.dinner

import es.wiyarmir.pizco.PizcoJson
import es.wiyarmir.pizco.schema.Schema
import es.wiyarmir.pizco.tool.ToolSpec
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.SerialKind
import kotlinx.serialization.descriptors.StructureKind

/**
 * Canonical renderings behind the advertised-interface and output-contract identities (spec §1.3).
 */
public object ToolIdentity {
  /** The rendered input schema, property descriptions included. */
  public fun inputSchema(spec: ToolSpec): String =
    PizcoJson.encodeToString(Schema.Obj.serializer(), spec.inputSchema)

  /**
   * The output shape: `{name(o|r,n|nn):KIND,…}` in declaration order, where `o`/`r` is optional or
   * required and `n`/`nn` nullable or not; `[element]` for lists, `{key=value}` for maps, an inline
   * value class as its element and `enum(a,b)` for enums. No serial name is rendered, so two
   * classes of the same shape render alike.
   */
  public fun output(descriptor: SerialDescriptor): String =
    when {
      descriptor.isInline -> output(descriptor.getElementDescriptor(0))
      else ->
        when (val kind = descriptor.kind) {
          StructureKind.CLASS,
          StructureKind.OBJECT ->
            (0 until descriptor.elementsCount).joinToString(",", "{", "}") { i ->
              val optional = if (descriptor.isElementOptional(i)) "o" else "r"
              val element = descriptor.getElementDescriptor(i)
              val nullable = if (element.isNullable) "n" else "nn"
              "${descriptor.getElementName(i)}($optional,$nullable):${output(element)}"
            }
          StructureKind.LIST -> "[${output(descriptor.getElementDescriptor(0))}]"
          StructureKind.MAP ->
            "{${output(descriptor.getElementDescriptor(0))}=" +
              "${output(descriptor.getElementDescriptor(1))}}"
          SerialKind.ENUM ->
            (0 until descriptor.elementsCount).joinToString(",", "enum(", ")") {
              descriptor.getElementName(it)
            }
          PrimitiveKind.BOOLEAN -> "BOOLEAN"
          PrimitiveKind.BYTE -> "BYTE"
          PrimitiveKind.CHAR -> "CHAR"
          PrimitiveKind.SHORT -> "SHORT"
          PrimitiveKind.INT -> "INT"
          PrimitiveKind.LONG -> "LONG"
          PrimitiveKind.FLOAT -> "FLOAT"
          PrimitiveKind.DOUBLE -> "DOUBLE"
          PrimitiveKind.STRING -> "STRING"
          else -> throw IllegalArgumentException("no output rendering for kind $kind")
        }
    }
}
