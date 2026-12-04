package norm.e2e

import assertk.assertThat
import assertk.assertions.isEqualTo
import example.nulltestparameters.PostgresQueries
import example.nulltestparameters.Queries
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/**
 * E2E tests for the null_test_parameters scenario.
 *
 * `pageToken` occurs as an `INSERT` value into a `NOT NULL` column and as the operand of `IS NOT NULL`. The
 * generated parameter is nullable, and a `null` binds at both positions.
 */
class NullTestParameterE2ETest : PostgresTestBase() {

  private lateinit var queries: Queries

  @BeforeEach
  fun setupQueries() {
    queries = PostgresQueries(connectionProvider)
  }

  override fun schemaFile(): File = projectRoot.resolve("test-scenarios/null_test_parameters/schema.sql")

  @Test
  fun `a null page token inserts the backlog row and no partial listing row`() {
    val updated = queries.enqueueFrontierEntry("scan", 1L, "/a", null, 10L, 100L)

    assertThat(updated).isEqualTo(0)
    assertThat(count("backlog")).isEqualTo(1)
    assertThat(count("partial_listing")).isEqualTo(0)
  }

  @Test
  fun `a page token inserts the backlog row and the partial listing row`() {
    val updated = queries.enqueueFrontierEntry("scan", 1L, "/a", "token-1", 10L, 100L)

    assertThat(updated).isEqualTo(1)
    assertThat(count("backlog")).isEqualTo(1)
    assertThat(count("partial_listing")).isEqualTo(1)
  }

  private fun count(table: String): Int = createRealDataSource().connection.use { connection ->
    connection.createStatement().use { statement ->
      statement.executeQuery("SELECT count(*) FROM $table").use { resultSet ->
        resultSet.next()
        resultSet.getInt(1)
      }
    }
  }
}
