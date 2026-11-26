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
   * The output shape. Every rendered type is prefixed `n:` (nullable) or `nn:` (not nullable): the
   * root, each list element, each map key and value. A class renders as `{name(o|r,n|nn):TYPE,…}`
   * in declaration order, where `o`/`r` is optional or required and the field's own `n`/`nn`
   * replaces the prefix; `[n|nn:element]` for lists, `{n|nn:key=n|nn:value}` for maps, an inline
   * value class as its element and `enum(a,b)` for enums. No serial name is rendered, so two
   * classes of the same shape render alike. Polymorphic and contextual kinds are refused rather
   * than rendered incompletely.
   */
  public fun output(descriptor: SerialDescriptor): String = marked(descriptor)

  private fun marked(descriptor: SerialDescriptor): String =
    "${nullability(descriptor)}:${shape(descriptor)}"

  private fun nullability(descriptor: SerialDescriptor): String =
    if (descriptor.isNullable) "n" else "nn"

  private fun shape(descriptor: SerialDescriptor): String =
    when {
      descriptor.isInline -> shape(descriptor.getElementDescriptor(0))
      else ->
        when (val kind = descriptor.kind) {
          StructureKind.CLASS,
          StructureKind.OBJECT ->
            (0 until descriptor.elementsCount).joinToString(",", "{", "}") { i ->
              val optional = if (descriptor.isElementOptional(i)) "o" else "r"
              val element = descriptor.getElementDescriptor(i)
              "${descriptor.getElementName(i)}($optional,${nullability(element)}):${shape(element)}"
            }
          StructureKind.LIST -> "[${marked(descriptor.getElementDescriptor(0))}]"
          StructureKind.MAP ->
            "{${marked(descriptor.getElementDescriptor(0))}=" +
              "${marked(descriptor.getElementDescriptor(1))}}"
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
