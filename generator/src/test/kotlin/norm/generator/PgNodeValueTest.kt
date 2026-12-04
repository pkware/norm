package norm.generator

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class PgNodeValueTest {

  @Test
  fun `walkTopDown yields each value before its children, in field and list order`() {
    val tree = parsePgNodeValue("{A :x {B :y 1} :z ({C :w 2} 3)}")

    val visited = tree.walkTopDown().map {
      when (it) {
        is PgNodeValue.Node -> it.name
        is PgNodeValue.Atom -> it.text
        is PgNodeValue.Sequence -> "list"
      }
    }

    assertThat(visited.toList()).containsExactly("A", "B", "1", "list", "C", "2", "3")
  }

  @Test
  fun `nodesTopDown yields only the nodes`() {
    val tree = parsePgNodeValue("{A :x ({B :y 1} {C :y 2})}")

    assertThat(tree.nodesTopDown().map { it.name }.toList()).containsExactly("A", "B", "C")
  }

  @Test
  fun `a null A_CONST reads as a node with isnull set`() {
    val tree = parsePgNodeValue("{FUNCCALL :args ({A_CONST NULL :location 16} {A_CONST :val 1 :location 20})}")

    val constants = tree.nodesTopDown().filter { it.name == "A_CONST" }.toList()

    assertThat(constants.map { it.boolean("isnull") }).containsExactly(true, null)
    assertThat(constants.map { it.int("location") }).containsExactly(16, 20)
  }

  @Nested
  inner class Escapes {

    @Test
    fun `an escaped closing brace belongs to the atom`() {
      val node = parseNode("{TARGETENTRY :resname k\\}x :resno 1}")

      assertThat(node.atom("resname")).isEqualTo("k}x")
      assertThat(node.int("resno")).isEqualTo(1)
    }

    @Test
    fun `an escaped opening brace belongs to the atom`() {
      val node = parseNode("{TARGETENTRY :resname k\\{x :resno 1}")

      assertThat(node.atom("resname")).isEqualTo("k{x")
      assertThat(node.int("resno")).isEqualTo(1)
    }

    @Test
    fun `escaped parentheses belong to the atom`() {
      val node = parseNode("{QUERY :ctename k\\(x\\) :args (a b)}")

      assertThat(node.atom("ctename")).isEqualTo("k(x)")
      assertThat(node.fields.getValue("args")).containsExactly(
        PgNodeValue.Sequence(listOf(PgNodeValue.Atom("a"), PgNodeValue.Atom("b"))),
      )
    }

    @Test
    fun `an escaped space does not end the atom`() {
      val node = parseNode("{TARGETENTRY :resname a\\ b :resno 1}")

      assertThat(node.atom("resname")).isEqualTo("a b")
    }

    @Test
    fun `an escaped backslash reads as one backslash`() {
      val node = parseNode("{TARGETENTRY :resname a\\\\b :resno 1}")

      assertThat(node.atom("resname")).isEqualTo("a\\b")
    }

    @Test
    fun `an escaped newline belongs to the atom`() {
      val node = parseNode("{TARGETENTRY :resname a\\\nb :resno 1}")

      assertThat(node.atom("resname")).isEqualTo("a\nb")
    }

    @Test
    fun `an escaped colon-label stays inside the atom that precedes the real label`() {
      val node = parseNode("{TARGETENTRY :resname my\\ :resorigtbl :resorigtbl 5}")

      assertThat(node.atom("resname")).isEqualTo("my :resorigtbl")
      assertThat(node.int("resorigtbl")).isEqualTo(5)
      assertThat(node.fields.keys.toList()).containsExactly("resname", "resorigtbl")
    }
  }

  @Nested
  inner class Shapes {

    @Test
    fun `a field written as angle brackets has one atom value`() {
      val node = parseNode("{QUERY :args <> :location -1}")

      assertThat(node.atom("args")).isEqualTo("<>")
      assertThat(node.int("location")).isEqualTo(-1)
    }

    @Test
    fun `lists nest`() {
      val node = parseNode("{ROWS :values_lists ((1 2) ({A :x 3} <>))}")

      assertThat(node.nodeLists("values_lists").map { row -> row.map { it?.name } })
        .containsExactly(listOf(null, null), listOf("A", null))
    }

    @Test
    fun `a bitmapset is a list that starts with the atom b`() {
      val node = parseNode("{VAR :varnullingrels (b 1 3) :varlevelsup 0}")

      assertThat(node.fields.getValue("varnullingrels")).containsExactly(
        PgNodeValue.Sequence(listOf("b", "1", "3").map(PgNodeValue::Atom)),
      )
      assertThat(node.int("varlevelsup")).isEqualTo(0)
    }

    @Test
    fun `an empty bitmapset is a list holding only the atom b`() {
      val node = parseNode("{VAR :varnullingrels (b) :varlevelsup 0}")

      assertThat(node.fields.getValue("varnullingrels")).containsExactly(
        PgNodeValue.Sequence(listOf(PgNodeValue.Atom("b"))),
      )
    }

    @Test
    fun `quoted tokens keep colons and escaped braces`() {
      val node = parseNode("{ALIAS :aliasname x :colnames (\"a:b\" \"c\\{d\" \"e\\}f\")}")

      assertThat(node.strings("colnames")).containsExactly("a:b", "c{d", "e}f")
    }
  }

  @Nested
  inner class EscapedDelimitersInAPrecedingValue {

    @Test
    fun `an escaped opening brace in a preceding value does not perturb a block`() {
      val node = parseNode("{QUERY :resname k\\{x :expr {VAR :varno 1}}")

      assertThat(node.atom("resname")).isEqualTo("k{x")
      assertThat(node.node("expr")).isEqualTo(parsePgNodeValue("{VAR :varno 1}"))
    }

    @Test
    fun `an escaped opening parenthesis in a preceding value does not perturb a list`() {
      val node = parseNode("{QUERY :ctename k\\(x :args (a b)}")

      assertThat(node.atom("ctename")).isEqualTo("k(x")
      assertThat(node.fields.getValue("args")).containsExactly(
        PgNodeValue.Sequence(listOf(PgNodeValue.Atom("a"), PgNodeValue.Atom("b"))),
      )
    }

    @Test
    fun `an escaped space in a preceding value does not split off an embedded label`() {
      val node = parseNode("{TARGETENTRY :resname my\\ :resorigtbl :resorigtbl 5}")

      assertThat(node.int("resorigtbl")).isEqualTo(5)
    }
  }

  @Nested
  inner class LabelClassification {

    @Test
    fun `a value equal to a label does not shadow the real label that follows it`() {
      val node = parseNode("{COMMONTABLEEXPR :ctename :cterecursive :aliascolnames <> :cterecursive true}")

      assertThat(node.atom("ctename")).isEqualTo(":cterecursive")
      assertThat(node.boolean("cterecursive")).isEqualTo(true)
    }

    @Test
    fun `a value ending in a label does not shadow the real label that follows it`() {
      val node = parseNode("{TARGETENTRY :resname x:resorigtbl :resorigtbl 5}")

      assertThat(node.atom("resname")).isEqualTo("x:resorigtbl")
      assertThat(node.int("resorigtbl")).isEqualTo(5)
    }

    @Test
    fun `a label is found after a block value`() {
      val node = parseNode("{QUERY :expr {VAR :varno 1} :location -1}")

      assertThat(node.int("location")).isEqualTo(-1)
    }

    @Test
    fun `a label is found after a list value`() {
      val node = parseNode("{QUERY :args (a b) :location -1}")

      assertThat(node.int("location")).isEqualTo(-1)
    }

    @Test
    fun `a label is found after a datum of an even number of tokens`() {
      val node = parseNode("{CONST :constvalue 4 [ 1 0 0 0 ] :location -1}")

      assertThat(node.int("location")).isEqualTo(-1)
      assertThat(node.int("constvalue")).isNull()
    }

    @Test
    fun `a label is found after a datum of an odd number of tokens`() {
      val node = parseNode("{CONST :constvalue 3 [ 1 0 0 ] :location -1}")

      assertThat(node.int("location")).isEqualTo(-1)
    }

    @Test
    fun `a label-shaped token inside a list is a list item`() {
      val node = parseNode("{QUERY :args (:location 1) :other 2}")

      assertThat(node.fields.keys.toList()).containsExactly("args", "other")
      assertThat(node.fields.getValue("args")).containsExactly(
        PgNodeValue.Sequence(listOf(PgNodeValue.Atom(":location"), PgNodeValue.Atom("1"))),
      )
    }
  }

  private fun parseNode(text: String): PgNodeValue.Node = parsePgNodeValue(text) as PgNodeValue.Node
}
