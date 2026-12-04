package norm.generator

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.Connection
import java.sql.DriverManager

/**
 * Reads every `pg_node_tree` in a live corpus with both [PgNodeTreeScanner] and [parsePgNodeValue] and compares them
 * node by node. The corpus holds every `ev_action` in `pg_catalog` and `information_schema`, every `prosqlbody`, and
 * probe views and `BEGIN ATOMIC` functions whose names contain delimiters, spaces and leading colons.
 *
 * The expected label sequence of each node comes from [depthOneItems], which does not call either reader.
 */
@Testcontainers
class PgNodeValueDifferentialSweepTest {

  private val result get() = sweepResult

  @Nested
  inner class Corpus {

    @Test
    fun `the corpus holds catalog trees and every probe tree`() {
      assertThat(result.treeCount).isGreaterThanOrEqualTo(100)
      assertThat(result.nodeCount).isGreaterThan(10_000)
      assertThat(result.labelCount).isGreaterThan(result.nodeCount)
      assertThat(result.missingProbeMarkers).isEmpty()
    }

    @Test
    fun `every tree parses as a PgNodeValue`() {
      assertThat(result.parseFailures).isEmpty()
    }
  }

  @Nested
  inner class Labels {

    @Test
    fun `no node repeats a label`() {
      assertThat(result.duplicateLabels).isEmpty()
    }

    @Test
    fun `each node's label sequence equals the keys of its PgNodeValue fields`() {
      assertThat(result.labelSequenceMismatches).isEmpty()
    }
  }

  @Nested
  inner class Fields {

    @Test
    fun `fieldAtDepthOne equals the PgNodeValue field for every node and label`() {
      assertThat(result.fieldMismatches).isEmpty()
    }

    @Test
    fun `each accessor the parsers read equals its typed PgNodeValue accessor`() {
      assertThat(result.accessorComparisons).isGreaterThan(0)
      assertThat(result.accessorMismatches).isEmpty()
    }
  }

  private class SweepResult {
    var treeCount = 0
    var nodeCount = 0
    var labelCount = 0
    var accessorComparisons = 0
    val comparisonsPerRead = linkedMapOf<Read, Int>()
    val missingProbeMarkers = mutableListOf<String>()
    val parseFailures = mutableListOf<String>()
    val duplicateLabels = mutableListOf<String>()
    val labelSequenceMismatches = mutableListOf<String>()
    val fieldMismatches = mutableListOf<String>()
    val accessorMismatches = mutableListOf<String>()
  }

  private enum class Kind { INT, BOOLEAN, STRING, BITMAPSET }

  /** A field the parsers read through a [PgNodeTreeScanner] `extract*` accessor, on nodes where [applies]. */
  private data class Read(
    val nodeType: String,
    val label: String,
    val kind: Kind,
    val applies: (PgNodeValue.Node) -> Boolean = { true },
  ) {
    override fun toString(): String = "$nodeType :$label"
  }

  private data class DepthOneItem(val text: String, val startIndex: Int, val isLabel: Boolean)

  companion object {
    @JvmField
    @Container
    val container: PostgreSQLContainer<*> = testPostgresContainer("norm_node_value_differential_sweep")

    private const val PROBE_SCHEMA = "sweep_probe"
    private val scanner = PgNodeTreeScanner()
    private lateinit var connection: Connection
    private val sweepResult: SweepResult by lazy { sweep(fetchCorpus()) }

    private val reads = listOf(
      Read("VAR", "varno", Kind.INT),
      Read("VAR", "varattno", Kind.INT),
      Read("VAR", "varnullingrels", Kind.BITMAPSET),
      Read("VAR", "varlevelsup", Kind.INT),
      Read("VAR", "varreturningtype", Kind.INT),
      Read("CONST", "constisnull", Kind.BOOLEAN),
      Read("FUNCEXPR", "funcid", Kind.INT),
      Read("FUNCEXPR", "funcvariadic", Kind.BOOLEAN),
      Read("OPEXPR", "opfuncid", Kind.INT),
      Read("SCALARARRAYOPEXPR", "opfuncid", Kind.INT),
      Read("SCALARARRAYOPEXPR", "useOr", Kind.BOOLEAN),
      Read("AGGREF", "aggfnoid", Kind.INT),
      Read("WINDOWFUNC", "winfnoid", Kind.INT),
      Read("SUBLINK", "subLinkType", Kind.INT),
      Read("BOOLEXPR", "boolop", Kind.STRING),
      Read("SQLVALUEFUNCTION", "op", Kind.INT),
      Read("NEXTVALEXPR", "seqid", Kind.INT),
      Read("JSONCONSTRUCTOREXPR", "type", Kind.INT),
      Read("JSONEXPR", "op", Kind.INT),
      Read("JSONBEHAVIOR", "btype", Kind.INT),
      Read("XMLEXPR", "op", Kind.INT),
      Read("SORTGROUPCLAUSE", "tleSortGroupRef", Kind.INT),
      Read("COMMONTABLEEXPR", "ctename", Kind.STRING),
      Read("RANGETBLENTRY", "rtekind", Kind.INT),
      Read("RANGETBLENTRY", "relid", Kind.INT) { it.int("rtekind") == 0 },
      Read("RANGETBLENTRY", "ctelevelsup", Kind.INT) { it.int("rtekind") == 6 },
      Read("RANGETBLENTRY", "self_reference", Kind.BOOLEAN) { it.int("rtekind") == 6 },
      Read("QUERY", "resultRelation", Kind.INT),
      Read("QUERY", "commandType", Kind.INT),
      Read("MERGEACTION", "commandType", Kind.INT),
      Read("TARGETENTRY", "resno", Kind.INT),
      Read("TARGETENTRY", "resname", Kind.STRING),
      Read("TARGETENTRY", "ressortgroupref", Kind.INT),
      Read("TARGETENTRY", "resorigtbl", Kind.INT),
      Read("TARGETENTRY", "resorigcol", Kind.INT),
    )

    private val probeMarkers = listOf(
      ":resname k\\}x",
      ":resname k\\{x",
      ":resname a\\ b",
      ":resname :resorigtbl",
      ":ctename :cterecursive",
      ":aliasname :ctename",
    )

    private val probeTables = """
      CREATE TABLE t (id int NOT NULL, a int, b int, name text, tags int[]);
      CREATE TABLE u (id int NOT NULL, val text);
      CREATE TYPE inner_pair AS (x int, y int);
      CREATE TYPE outer_pair AS (first int, second inner_pair);
      CREATE TABLE composites (o outer_pair);
      CREATE SEQUENCE s
    """.trimIndent()

    @JvmStatic
    @BeforeAll
    fun setup() {
      connection = DriverManager.getConnection(container.jdbcUrl, container.username, container.password)
      connection.createStatement().use { statement ->
        statement.execute("CREATE SCHEMA $PROBE_SCHEMA")
        statement.execute("SET search_path TO $PROBE_SCHEMA")
        statement.execute(probeTables)
        probeStatements().forEach(statement::execute)
      }
    }

    @JvmStatic
    @AfterAll
    fun teardown() {
      if (::connection.isInitialized) connection.close()
    }

    private fun probeStatements(): List<String> {
      val newest = pgVersion.toInt()
      return buildList {
        add(
          """CREATE VIEW v_aliases AS SELECT id AS "k}x", id AS "k{x", id AS "a b", id AS ":resorigtbl", id AS "k(x", id AS "k\y" FROM t""",
        )
        add(
          """
            CREATE VIEW v_recursive_cte AS
            WITH RECURSIVE ":cterecursive" AS (
              SELECT 1 AS n UNION ALL SELECT n + 1 FROM ":cterecursive" WHERE n < 3
            )
            SELECT n FROM ":cterecursive"
          """.trimIndent(),
        )
        add("""CREATE VIEW v_cte_alias AS WITH c AS (SELECT a FROM t) SELECT a FROM c AS ":ctename"""")
        add("CREATE VIEW v_nested_null_test AS SELECT a FROM t WHERE (a + (b IS NOT NULL)::int) IS NULL")
        add("CREATE VIEW v_nested_field_select AS SELECT ((o).second).x AS x FROM composites")
        add(
          """
            CREATE VIEW v_expressions AS
            SELECT t.id,
              count(*) OVER (PARTITION BY t.a) AS w,
              coalesce(t.a, 0) AS c,
              CASE WHEN t.a > 1 THEN 'x' ELSE 'y' END AS cs,
              CASE t.a WHEN 1 THEN 'x' END AS cs2,
              t.tags[1] AS e1,
              ARRAY[t.a, t.b] AS arr,
              ROW(t.a, t.b)::inner_pair AS r,
              t.a = ANY (ARRAY[1, 2]) AS sa,
              EXISTS (SELECT 1 FROM u WHERE u.id = t.id) AS ex,
              t.a IN (SELECT id FROM u) AS anysub,
              greatest(t.a, t.b) AS gr,
              nullif(t.a, 1) AS ni,
              current_date AS cd,
              nextval('s') AS nv,
              t.name COLLATE "C" AS coll,
              NOT (t.a IS DISTINCT FROM t.b) AS d,
              t.a::text::int AS io,
              (t.a > 1) IS TRUE AS bt,
              xmlelement(name e, t.name) AS x,
              concat_ws(',', VARIADIC ARRAY['a', 'b']) AS va
            FROM t LEFT JOIN u ON u.id = t.id
            WHERE t.id > 0 AND (t.a IS NOT NULL OR t.b IS NULL)
            ORDER BY t.id
          """.trimIndent(),
        )
        add(
          "CREATE VIEW v_grouping AS SELECT a, sum(b) AS sb, grouping(a) AS g FROM t GROUP BY GROUPING SETS ((a), ())",
        )
        add("CREATE VIEW v_rollup AS SELECT a, b, count(*) AS n FROM t GROUP BY ROLLUP (a, b) HAVING count(*) > 0")
        add("CREATE VIEW v_set_operation AS SELECT a FROM t UNION ALL SELECT id FROM u")
        add("CREATE VIEW v_derived AS SELECT s.a, v.n FROM (SELECT a FROM t) s, (VALUES (1, 'a'), (2, 'b')) AS v(n, m)")
        add("CREATE VIEW v_lateral AS SELECT t.id, l.val FROM t, LATERAL (SELECT val FROM u WHERE u.id = t.id) l")
        add("CREATE VIEW v_using_join AS SELECT id, t.a, u.val FROM t JOIN u USING (id)")
        if (newest >= 17) {
          add(
            """
              CREATE VIEW v_json AS
              SELECT JSON_VALUE('{"a":1}'::jsonb, '$.a' RETURNING int DEFAULT 0 ON EMPTY DEFAULT 1 ON ERROR) AS jv,
                JSON_OBJECT('a': t.a) AS jo,
                t.name IS JSON AS ij,
                JSON(t.name) AS j
              FROM t
            """.trimIndent(),
          )
        }
        val record = "RETURNS SETOF record LANGUAGE sql"
        add(
          """CREATE FUNCTION f_aliases() $record BEGIN ATOMIC SELECT id AS "k}x", id AS "k{x", id AS "a b", id AS ":resorigtbl" FROM t; END""",
        )
        add(
          """CREATE FUNCTION f_nested() $record BEGIN ATOMIC SELECT a FROM t WHERE (a + (b IS NOT NULL)::int) IS NULL; END""",
        )
        add("""CREATE FUNCTION f_field_select() $record BEGIN ATOMIC SELECT ((o).second).x AS x FROM composites; END""")
        add(
          """CREATE FUNCTION f_cte_alias() $record BEGIN ATOMIC WITH c AS (SELECT a FROM t) SELECT a FROM c AS ":ctename"; END""",
        )
        add(
          """
            CREATE FUNCTION f_recursive_cte() $record BEGIN ATOMIC
              WITH RECURSIVE ":cterecursive" AS (SELECT 1 AS n UNION ALL SELECT n + 1 FROM ":cterecursive" WHERE n < 3)
              SELECT n FROM ":cterecursive";
            END
          """.trimIndent(),
        )
        add("CREATE FUNCTION f_return(x int) RETURNS int LANGUAGE sql RETURN x + 1")
        add(
          """
            CREATE FUNCTION f_dml(x int) RETURNS void LANGUAGE sql BEGIN ATOMIC
              INSERT INTO u (id, val) VALUES (x, 'a');
              UPDATE t SET a = x WHERE id = x;
              DELETE FROM u WHERE id = x;
            END
          """.trimIndent(),
        )
        add(
          """
            CREATE FUNCTION f_returning(x int) $record BEGIN ATOMIC
              INSERT INTO u (id, val) VALUES (x, 'a') RETURNING id AS "k}x", val AS ":resorigtbl";
            END
          """.trimIndent(),
        )
        if (newest >= 17) {
          add(
            """
              CREATE FUNCTION f_merge() RETURNS void LANGUAGE sql BEGIN ATOMIC
                MERGE INTO t USING u ON t.id = u.id
                  WHEN MATCHED THEN UPDATE SET a = 1
                  WHEN NOT MATCHED THEN INSERT (id) VALUES (u.id);
              END
            """.trimIndent(),
          )
        }
      }
    }

    private fun fetchCorpus(): List<String> = connection.createStatement().use { statement ->
      statement.executeQuery(
        """
          SELECT rw.ev_action::text
          FROM pg_catalog.pg_rewrite rw
          JOIN pg_catalog.pg_class c ON c.oid = rw.ev_class
          JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
          WHERE n.nspname IN ('pg_catalog', 'information_schema', '$PROBE_SCHEMA')
          UNION ALL
          SELECT prosqlbody::text FROM pg_catalog.pg_proc WHERE prosqlbody IS NOT NULL
        """.trimIndent(),
      ).use { resultSet ->
        buildList { while (resultSet.next()) add(resultSet.getString(1)) }
      }
    }

    private fun sweep(trees: List<String>): SweepResult {
      val result = SweepResult()
      result.treeCount = trees.size
      for (tree in trees) {
        runCatching { parsePgNodeValue(tree) }.onFailure { result.parseFailures += "${it.message}: ${tree.take(200)}" }
        blocksIn(tree).forEach { visit(it, result) }
      }
      for (marker in probeMarkers) {
        if (trees.none { marker in it }) result.missingProbeMarkers += marker
      }
      println(
        "PgNodeValue differential sweep: trees=${result.treeCount} nodes=${result.nodeCount} " +
          "labels=${result.labelCount} accessorComparisons=${result.accessorComparisons}",
      )
      println("Comparisons per accessor read: ${result.comparisonsPerRead}")
      return result
    }

    private fun visit(nodeText: String, result: SweepResult) {
      val node = runCatching { parsePgNodeValue(nodeText) as PgNodeValue.Node }.getOrElse {
        result.parseFailures += "${it.message}: ${nodeText.take(200)}"
        return
      }
      result.nodeCount++
      val items = depthOneItems(nodeText)
      val labels = items.filter { it.isLabel }.map { it.text.removePrefix(":") }
      val description = "${node.name} node starting: ${nodeText.take(120)}"
      if (labels.size != labels.toSet().size) result.duplicateLabels += "$labels in $description"
      if (labels != node.fields.keys.toList()) {
        result.labelSequenceMismatches += "scanner labels $labels, PgNodeValue keys ${node.fields.keys} in $description"
      }
      for (label in labels) {
        result.labelCount++
        val mismatch = fieldMismatch(scanner.fieldAtDepthOne(nodeText, ":$label"), node.fields[label])
        if (mismatch != null) result.fieldMismatches += "$mismatch for :$label in $description"
      }
      compareAccessors(node, nodeText, result)
      for (item in items) {
        if (item.text.startsWith("{") || item.text.startsWith("(")) blocksIn(item.text).forEach { visit(it, result) }
      }
    }

    /** Returns why [scanned] differs from the first of [values], or `null` when they agree. */
    private fun fieldMismatch(scanned: FieldValue, values: List<PgNodeValue>?): String? {
      val first = values?.firstOrNull() ?: return "PgNodeValue has no value, scanner read $scanned"
      val agrees = when (scanned) {
        is FieldValue.Block -> first is PgNodeValue.Node && first == parsePgNodeValue(scanned.content)
        is FieldValue.ListContent ->
          first is PgNodeValue.Sequence && first == parsePgNodeValue("(${scanned.content})")
        is FieldValue.Token -> first is PgNodeValue.Atom && first.text == unescape(scanned.text)
        FieldValue.Absent -> first == PgNodeValue.Atom("<>")
      }
      return if (agrees) null else "scanner read $scanned, PgNodeValue read $first"
    }

    private fun compareAccessors(node: PgNodeValue.Node, nodeText: String, result: SweepResult) {
      val scope = accessorScope(node, nodeText)
      for (read in reads) {
        if (read.nodeType != node.name || !read.applies(node)) continue
        result.accessorComparisons++
        result.comparisonsPerRead.merge(read, 1, Int::plus)
        val marker = ":${read.label}"
        val (old, typed) = when (read.kind) {
          Kind.INT -> scanner.extractIntField(scope, marker) to node.int(read.label)
          Kind.BOOLEAN -> scanner.extractBoolField(scope, marker) to node.boolean(read.label)
          Kind.STRING -> scanner.extractStringField(scope, marker) to node.atom(read.label)
          Kind.BITMAPSET -> scanner.extractBitmapset(scope, marker) to bitmapset(node, read.label)
        }
        if (old != typed) {
          result.accessorMismatches += "$read: scanner accessor read $old, PgNodeValue read $typed in " +
            "${node.name} node starting: ${nodeText.take(120)}"
        }
      }
    }

    /**
     * The text [PgNodeTreeParser] hands to the accessors: a `TARGETENTRY`'s text after its `:expr` block, since the
     * expression can hold nested target entries.
     */
    private fun accessorScope(node: PgNodeValue.Node, nodeText: String): String {
      if (node.name != "TARGETENTRY") return nodeText
      val marker = ":expr {"
      val braceIndex = nodeText.indexOf(marker) + marker.length - 1
      val expression = balancedSpan(nodeText, braceIndex) ?: return nodeText
      return nodeText.substring(braceIndex + expression.length)
    }

    private fun bitmapset(node: PgNodeValue.Node, label: String): Set<Int> =
      (node.fields[label]?.singleOrNull() as? PgNodeValue.Sequence)?.items.orEmpty()
        .mapNotNull { (it as? PgNodeValue.Atom)?.text?.toIntOrNull() }.toSet()

    private fun unescape(token: String): String {
      val result = StringBuilder()
      var index = 0
      while (index < token.length) {
        if (token[index] == '\\' && index + 1 < token.length) index++
        result.append(token[index++])
      }
      return result.toString()
    }

    /** Returns the `{...}` blocks in [text] that are not nested in another block, at any list depth. */
    private fun blocksIn(text: String): List<String> {
      val blocks = mutableListOf<String>()
      var index = 0
      while (index < text.length) {
        when (text[index]) {
          '\\' -> index += 2
          '{' -> {
            val block = requireNotNull(balancedSpan(text, index)) { "unbalanced { at $index: ${text.take(200)}" }
            blocks += block
            index += block.length
          }
          else -> index++
        }
      }
      return blocks
    }

    /**
     * Splits [nodeText], a full `{...}` block, into its own items: a token, a whole `{...}` block or a whole `(...)`
     * list. A token is a label when it starts with `:` and the item before it is not a label.
     */
    private fun depthOneItems(nodeText: String): List<DepthOneItem> {
      val items = mutableListOf<DepthOneItem>()
      var index = 1
      val endIndex = nodeText.length - 1
      var previousIsLabel = false
      while (index < endIndex) {
        while (index < endIndex && nodeText[index].isWhitespace()) index++
        if (index >= endIndex) break
        val start = index
        when (nodeText[index]) {
          '{', '(' -> {
            val closing = if (nodeText[index] == '{') '}' else ')'
            val span = requireNotNull(balancedSpan(nodeText, index, nodeText[index], closing)) {
              "unbalanced ${nodeText[index]} at $index: ${nodeText.take(200)}"
            }
            items += DepthOneItem(span, start, isLabel = false)
            index += span.length
            previousIsLabel = false
          }

          else -> {
            while (index < endIndex) {
              val character = nodeText[index]
              if (character == '\\' && index + 1 < endIndex) {
                index += 2
                continue
              }
              if (character.isWhitespace() || character in "{}()") break
              index++
            }
            val token = nodeText.substring(start, index)
            val isLabel = token.startsWith(':') && !previousIsLabel
            items += DepthOneItem(token, start, isLabel)
            previousIsLabel = isLabel
          }
        }
      }
      return items
    }

    private fun balancedSpan(text: String, startIndex: Int, open: Char = '{', close: Char = '}'): String? {
      var depth = 0
      var index = startIndex
      while (index < text.length) {
        val character = text[index]
        if (character == '\\' && index + 1 < text.length) {
          index += 2
          continue
        }
        when (character) {
          open -> depth++
          close -> {
            depth--
            if (depth == 0) return text.substring(startIndex, index + 1)
          }
        }
        index++
      }
      return null
    }
  }
}
