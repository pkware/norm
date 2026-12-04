package norm.generator

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isGreaterThanOrEqualTo
import assertk.assertions.isTrue
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * This test class reads real `pg_node_tree` text from a live PostgreSQL and checks that the label sequence of each
 * node equals the keys of its [PgNodeValue.Node.fields].
 *
 * [depthOneItems] recomputes each node's depth-one items independently of [parsePgNodeValue], so the
 * comparison is not circular.
 */
@Testcontainers
class PgNodeValueLiveSweepTest {

  private val parser = PgNodeTreeParser()

  /**
   * Every `pg_catalog`/`information_schema` view's `_RETURN` rule is real, PostgreSQL-authored
   * `pg_node_tree` text with no user-supplied identifiers — nothing in this corpus is quoted the
   * way a user's `":cterecursive"` CTE name or `":resorigtbl"` column alias would be. The parser
   * tests below cover those shapes. This sweep compares the label walk with [PgNodeValue] on real, large, deeply
   * nested trees.
   */
  @Test
  fun `every node's labels in the pg_catalog and information_schema corpus equal its PgNodeValue field names`() {
    val trees = fetchCorpusTrees()
    assertThat(trees.size).isGreaterThanOrEqualTo(50)

    var nodeCount = 0
    var labelCount = 0
    val parseFailures = mutableListOf<String>()
    val mismatches = mutableListOf<String>()

    fun visit(nodeText: String) {
      val node = runCatching { parsePgNodeValue(nodeText) as PgNodeValue.Node }.getOrElse {
        parseFailures += "${it.message}: ${nodeText.take(120)}"
        return
      }
      nodeCount++
      val items = depthOneItems(nodeText)
      val labels = items.filter { it.isLabel }.map { it.text.removePrefix(":") }
      labelCount += labels.size
      if (labels != node.fields.keys.toList()) {
        mismatches +=
          "labels $labels but PgNodeValue fields ${node.fields.keys} in node starting: ${nodeText.take(120)}"
      }
      items.filter { it.text.startsWith("{") || it.text.startsWith("(") }
        .forEach { blocksIn(it.text).forEach(::visit) }
    }

    trees.forEach { tree -> blocksIn(tree).forEach(::visit) }

    assertThat(parseFailures).isEmpty()
    assertThat(mismatches).isEmpty()
    assertThat(nodeCount).isGreaterThan(0)
    assertThat(labelCount).isGreaterThan(0)
  }

  @Test
  fun `parseCteList reads a recursive CTE literally named colon-cterecursive as recursive`() {
    val viewSql = """
      WITH RECURSIVE ":cterecursive" AS (
        SELECT 1 AS n
        UNION ALL
        SELECT n + 1 FROM ":cterecursive" WHERE n < 3
      )
      SELECT n FROM ":cterecursive"
    """.trimIndent()
    val recursive = withProbeView(ddl = null, viewSql = viewSql) { nodeTree, _ ->
      parser.parseCteList(requireNotNull(parser.parseQuery(nodeTree))).single().recursive
    }
    assertThat(recursive).isTrue()
  }

  @Test
  fun `parseTargetList reads a target entry's own resorigtbl even though its resname is quoted colon-resorigtbl`() {
    val (originalTableOid, tableOid) = withProbeView(
      ddl = "CREATE TABLE t (id int NOT NULL)",
      viewSql = """SELECT id AS ":resorigtbl" FROM t""",
    ) { nodeTree, connection ->
      val entry = parser.parseTargetList(requireNotNull(parser.parseQuery(nodeTree))).single()
      val oid = connection.createStatement().use { statement ->
        statement.executeQuery("SELECT 't'::regclass::oid::text").use { resultSet ->
          resultSet.next()
          resultSet.getString(1)
        }
      }
      entry.originalTableOid to oid.toInt()
    }
    assertThat(originalTableOid).isEqualTo(tableOid)
  }

  companion object {
    @JvmField
    @Container
    val container: PostgreSQLContainer<*> = testPostgresContainer("norm_node_value_live_sweep")

    private lateinit var connection: Connection
    private val schemaCounter = AtomicInteger()

    @JvmStatic
    @BeforeAll
    fun setup() {
      connection = DriverManager.getConnection(container.jdbcUrl, container.username, container.password)
    }

    @JvmStatic
    @AfterAll
    fun teardown() {
      if (::connection.isInitialized) connection.close()
    }

    /**
     * Fetches every `_RETURN` rule's `ev_action` text (`rw.ev_type = '1'`) for a view or
     * materialized view in `pg_catalog` or `information_schema` — a fixed, PostgreSQL-authored
     * corpus with no schema managed by this test's own connection, so it is stable across the
     * whole suite regardless of which schemas [withProbeView] creates and drops.
     */
    private fun fetchCorpusTrees(): List<String> = connection.createStatement().use { statement ->
      statement.executeQuery(
        """
          SELECT rw.ev_action::text AS node_tree
          FROM pg_catalog.pg_rewrite rw
          JOIN pg_catalog.pg_class c ON c.oid = rw.ev_class
          JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
          WHERE n.nspname IN ('pg_catalog', 'information_schema') AND rw.ev_type = '1'
        """.trimIndent(),
      ).use { resultSet ->
        buildList { while (resultSet.next()) add(resultSet.getString("node_tree")) }
      }
    }

    /**
     * Creates a fresh, isolated schema, runs [ddl] (if any) and `CREATE VIEW probe_view AS
     * [viewSql]`, fetches `probe_view`'s own `ev_action` text, and hands both it and the live
     * [Connection] (still scoped to the probe schema) to [block] before dropping the schema.
     */
    private fun <T> withProbeView(
      ddl: String?,
      viewSql: String,
      block: (nodeTree: String, connection: Connection) -> T,
    ): T {
      val schemaName = "test_${schemaCounter.incrementAndGet()}"
      val probeConnection = DriverManager.getConnection(container.jdbcUrl, container.username, container.password)
      return probeConnection.use { probe ->
        probe.createStatement().use { statement ->
          statement.execute("CREATE SCHEMA $schemaName")
          statement.execute("SET search_path TO $schemaName")
          if (ddl != null) statement.execute(ddl)
          statement.execute("CREATE VIEW probe_view AS $viewSql")
        }
        try {
          val nodeTree = probe.createStatement().use { statement ->
            statement.executeQuery("SELECT ev_action::text FROM pg_rewrite WHERE ev_class = 'probe_view'::regclass")
              .use { resultSet ->
                resultSet.next()
                resultSet.getString(1)
              }
          }
          block(nodeTree, probe)
        } finally {
          probe.createStatement().use { it.execute("DROP SCHEMA $schemaName CASCADE") }
        }
      }
    }

    /** One depth-one item, as read by [depthOneItems]. */
    private data class DepthOneItem(val text: String, val isLabel: Boolean)

    /** Returns the `{...}` blocks in [text] that are not nested in another block, at any list depth. */
    private fun blocksIn(text: String): List<String> {
      val blocks = mutableListOf<String>()
      var index = 0
      while (index < text.length) {
        when (text[index]) {
          '\\' -> index += 2
          '{' -> {
            val block = requireNotNull(balancedSpan(text, index, '{', '}')) {
              "unbalanced { at $index: ${text.take(200)}"
            }
            blocks += block
            index += block.length
          }
          else -> index++
        }
      }
      return blocks
    }

    /**
     * Splits [nodeText], a full `{...}` block, into its own items: a token, a whole `{...}` block or a whole
     * `(...)` list. A token is a label when it starts with `:` and the item before it is not a label.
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
        if (nodeText[index] == '{' || nodeText[index] == '(') {
          val closing = if (nodeText[index] == '{') '}' else ')'
          val span = requireNotNull(balancedSpan(nodeText, index, nodeText[index], closing)) {
            "unbalanced ${nodeText[index]} at $index: ${nodeText.take(200)}"
          }
          items += DepthOneItem(span, isLabel = false)
          index += span.length
          previousIsLabel = false
        } else {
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
          items += DepthOneItem(token, isLabel)
          previousIsLabel = isLabel
        }
      }
      return items
    }

    /** Escape-aware balanced-delimiter span (delimiters included), starting at [startIndex]. */
    private fun balancedSpan(text: String, startIndex: Int, open: Char, close: Char): String? {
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
