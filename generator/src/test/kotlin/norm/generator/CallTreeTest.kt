package norm.generator

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.messageContains
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.system.measureTimeMillis

class CallTreeTest {

  private fun callTreeText(literal: String): String =
    "{QUERY :utilityStmt {CALLSTMT :funccall {FUNCCALL :funcname (\"p\") " +
      ":args ({A_CONST :val \"$literal\" :location 5})} " +
      ":funcexpr {FUNCEXPR :funcid 4294967295 :args ({PARAM :paramkind 0 :paramid 1 :paramtype 23} " +
      "{CONST :consttype 25 :constvalue 5 [ 20 0 0 0 120 ]}) :location 5} " +
      ":outargs ({PARAM :paramkind 0 :paramid 2 :paramtype 23})}}"

  /** Wraps [dump] the way `format_node_dump` in PostgreSQL's `print.c` does. */
  private fun wrap(dump: String): String {
    val lineLength = 78
    val result = StringBuilder()
    val line = CharArray(lineLength)
    var next = 0
    var length = 0
    while (true) {
      length = 0
      while (length < lineLength && next < dump.length) line[length++] = dump[next++]
      if (next >= dump.length) break
      if (dump[next] == ' ') {
        next++
      } else {
        var space = length - 1
        while (space > 0 && line[space] != ' ') space--
        if (space > 0) {
          next -= length - space - 1
          length = space
        }
      }
      result.append(line, 0, length).append('\n')
    }
    if (length > 0) result.append(line, 0, length).append('\n')
    return result.toString()
  }

  @Nested
  inner class ReadCallTree {

    @Test
    fun `reads the function and both argument lists`() {
      val tree = readCallTree(callTreeText("x"))

      assertThat(tree.functionOid).isEqualTo(4_294_967_295L)
      assertThat(tree.inputArguments.map { it.name }).containsExactly("PARAM", "CONST")
      assertThat(tree.outputArguments.map { it.name }).containsExactly("PARAM")
    }

    @Test
    fun `reads a call whose raw argument is a null constant`() {
      val text = "{QUERY :utilityStmt {CALLSTMT :funccall {FUNCCALL :args ({A_CONST NULL :location 16})} " +
        ":funcexpr {FUNCEXPR :funcid 7 :args <>} :outargs <>}}"

      assertThat(readCallTree(text).functionOid).isEqualTo(7L)
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(ints = [70, 76, 77, 78, 79, 80, 100, 156, 157, 200])
    fun `reads a wrapped tree whose literal is a long run without a space`(length: Int) {
      for (unit in listOf("a", "\\{\\(", "\\\\\\}", "\\ ")) {
        val literal = unit.repeat(length)

        val tree = readCallTree(wrap(callTreeText(literal)))

        assertThat(tree.functionOid).isEqualTo(4_294_967_295L)
        assertThat(tree.inputArguments.map { it.name }).containsExactly("PARAM", "CONST")
      }
    }

    @Test
    fun `fails when the tree holds no CALLSTMT`() {
      assertFailure { readCallTree("{QUERY :utilityStmt {EXPLAINSTMT :query <>}}") }
        .isInstanceOf(IllegalArgumentException::class)
        .messageContains("CALLSTMT")
    }

    @Test
    fun `fails when the CALLSTMT has no resolved function`() {
      assertFailure { readCallTree("{QUERY :utilityStmt {CALLSTMT :funccall <> :outargs <>}}") }
        .isInstanceOf(IllegalArgumentException::class)
        .messageContains("funcid")
    }

    @Test
    fun `uses the one reading that counts when another join leaves no funcid`() {
      val dump = listOf(
        "{QUERY :utilityStmt {CALLSTMT :funcexpr {FUNCEXPR :args <> :funcid",
        "0".repeat(77) + "5",
        "7 :location 5} :outargs <>}}",
      ).joinToString("\n")

      assertThat(readCallTree(dump).functionOid).isEqualTo(57L)
    }

    @Test
    fun `fails when the readings that count disagree`() {
      val dump = listOf(
        "{QUERY :utilityStmt {CALLSTMT :funcexpr {FUNCEXPR :funcid 5 :args ({PARAM :paramkind 0 :paramid",
        "0".repeat(77) + "1",
        "2}) :location 5} :outargs <>}}",
      ).joinToString("\n")

      assertFailure { readCallTree(dump) }
        .isInstanceOf(IllegalArgumentException::class)
        .messageContains("disagree")
    }

    @Test
    fun `reads a literal that PostgreSQL wrapped at a dropped space after a full line`() {
      val tree = readCallTree(wrap(callTreeText("a".repeat(76) + "\\ \\}")))

      assertThat(tree.functionOid).isEqualTo(4_294_967_295L)
    }

    @Test
    fun `counts the width of a line in bytes`() {
      val tree = readCallTree(wrap(callTreeText("é".repeat(38) + "\\}")))

      assertThat(tree.functionOid).isEqualTo(4_294_967_295L)
    }

    private fun dumpWithAmbiguousBreaks(count: Int): String {
      val chunks = List(count) { index -> (if (index == 0) "\"" else "").padEnd(78, 'a') }
      return (
        listOf("{QUERY :utilityStmt {CALLSTMT :funccall {FUNCCALL :args ({A_CONST :val") + chunks +
          listOf("a\"})} :funcexpr {FUNCEXPR :funcid 5 :args ({PARAM :paramkind 0 :paramid 1})} :outargs <>}}")
        ).joinToString("\n")
    }

    @Test
    fun `reads a tree with the most ambiguous breaks it accepts`() {
      val dump = dumpWithAmbiguousBreaks(MAX_AMBIGUOUS_BREAKS)

      val elapsed = measureTimeMillis { assertThat(readCallTree(dump).functionOid).isEqualTo(5L) }

      println(
        "Reading $MAX_AMBIGUOUS_BREAKS ambiguous breaks (${1 shl MAX_AMBIGUOUS_BREAKS} readings) took $elapsed ms",
      )
    }

    @Test
    fun `fails when the tree has more ambiguous breaks than the limit`() {
      assertFailure { readCallTree(dumpWithAmbiguousBreaks(MAX_AMBIGUOUS_BREAKS + 1)) }
        .isInstanceOf(IllegalArgumentException::class)
        .messageContains("ambiguous")
    }

    @Test
    fun `fails when the text is not a node tree`() {
      assertFailure { readCallTree("parse tree unavailable") }.isInstanceOf(IllegalArgumentException::class)
    }
  }

  @Nested
  inner class PlaceholderNumbers {

    @Test
    fun `collects the external parameters inside an expression`() {
      val tree = parsePgNodeValue(
        "{OPEXPR :args ({PARAM :paramkind 0 :paramid 3} {FUNCEXPR :args ({PARAM :paramkind 0 :paramid 2})} " +
          "{PARAM :paramkind 2 :paramid 9})}",
      ) as PgNodeValue.Node

      assertThat(tree.placeholderNumbers().toList()).containsExactly(2, 3)
    }
  }
}
