package es.wiyarmir.pizco.evaluation.corpus

import kotlin.test.Test
import kotlin.test.assertEquals

/** [markdownTable] reads GFM tables: `\|` is a pipe inside a cell, not a cell boundary. */
class MarkdownTableTest {

  @Test
  fun anEscapedPipeStaysInsideItsCell() {
    val markdown =
      """
      | task | note |
      |---|---|
      | 01-plain | no pipes |
      | 02-escaped | line: 02-escaped \| fam-x \| `code \| span` |
      """
        .trimIndent()

    assertEquals(
      listOf(
        listOf("01-plain", "no pipes"),
        listOf("02-escaped", "line: 02-escaped | fam-x | `code | span`"),
      ),
      markdownTable(markdown, listOf("task", "note")),
    )
  }
}
