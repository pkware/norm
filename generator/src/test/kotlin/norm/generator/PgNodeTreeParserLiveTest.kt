package norm.generator

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicInteger

/**
 * Each test reads the `pg_node_tree` text of a probe view and checks that a parser takes a field from the node that
 * owns it.
 */
@Testcontainers
class PgNodeTreeParserLiveTest {

  private val parser = PgNodeTreeParser()

  @Nested
  inner class FieldsOfTheOwningNode {

    @Test
    fun `an IS NULL test keeps its own type when its argument contains an IS NOT NULL test`() {
      val expression = withProbeView(
        ddl = "CREATE TABLE t (a int, b int)",
        viewSql = "SELECT a FROM t WHERE (a + (b IS NOT NULL)::int) IS NULL",
      ) { nodeTree -> parser.parseWhereQuals(requireNotNull(parser.parseQuery(nodeTree))) }

      assertThat((expression as? PgNodeExpression.NullTest)?.nullTestType)
        .isEqualTo(PgNodeExpression.NULL_TEST_IS_NULL)
    }

    @Test
    fun `a field selection keeps its own field number when its argument is a field selection`() {
      val expression = withProbeView(
        ddl = """
          CREATE TYPE inner_pair AS (x int, y int);
          CREATE TYPE outer_pair AS (first int, second inner_pair);
          CREATE TABLE t (o outer_pair)
        """.trimIndent(),
        viewSql = "SELECT ((o).second).x AS x FROM t",
      ) { nodeTree -> parser.parseTargetList(requireNotNull(parser.parseQuery(nodeTree))).single().expression }

      val outer = expression as? PgNodeExpression.FieldSelect
      assertThat(outer?.fieldNumber).isEqualTo(1)
      assertThat((outer?.argument as? PgNodeExpression.FieldSelect)?.fieldNumber).isEqualTo(2)
    }

    @Test
    fun `a CTE reference keeps the CTE name when the reference is aliased colon-ctename`() {
      val entries = withProbeView(
        ddl = "CREATE TABLE t (a int)",
        viewSql = """WITH c AS (SELECT a FROM t) SELECT a FROM c AS ":ctename"""",
      ) { nodeTree -> parser.parseRangeTableEntries(requireNotNull(parser.parseQuery(nodeTree))) }

      assertThat(entries.values.single())
        .isEqualTo(RangeTableEntry.Cte(NodeTreeCteReference(name = "c", ctelevelsup = 0)))
    }
  }

  companion object {
    @JvmField
    @Container
    val container: PostgreSQLContainer<*> = testPostgresContainer("norm_node_tree_parser_live")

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
     * Passes [block] the `ev_action` text of `probe_view`, a view over [viewSql] created with [ddl] in a schema that
     * is dropped afterwards.
     */
    private fun <T> withProbeView(ddl: String, viewSql: String, block: (nodeTree: String) -> T): T {
      val schemaName = "test_${schemaCounter.incrementAndGet()}"
      return DriverManager.getConnection(container.jdbcUrl, container.username, container.password).use { probe ->
        probe.createStatement().use { statement ->
          statement.execute("CREATE SCHEMA $schemaName")
          statement.execute("SET search_path TO $schemaName")
          statement.execute(ddl)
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
          block(nodeTree)
        } finally {
          probe.createStatement().use { it.execute("DROP SCHEMA $schemaName CASCADE") }
        }
      }
    }
  }
}
