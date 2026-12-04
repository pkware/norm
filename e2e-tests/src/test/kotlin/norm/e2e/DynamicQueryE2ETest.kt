package norm.e2e

import assertk.assertThat
import assertk.assertions.containsExactly
import example.crud.PostgresQueries
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/** Runs a `*Dynamically` query, which `canBeDynamic` generates for a parameterless `:many` query. */
class DynamicQueryE2ETest : PostgresTestBase() {

  private lateinit var queries: PostgresQueries

  override fun schemaFile(): File = projectRoot.resolve("test-scenarios/crud_generation/schema.sql")

  @BeforeEach
  fun setupQueries() {
    queries = PostgresQueries(connectionProvider)
    executeRawSql("INSERT INTO audit_log (message) VALUES ('created'), ('updated'), ('deleted')")
  }

  @Test
  fun `an appended WHERE clause filters on a bound argument`() {
    val messages = queries.findAllAuditLogDynamically { message, _ -> message }
      .append(" WHERE message = ?")
      .bind("updated")
      .list()

    assertThat(messages).containsExactly("updated")
  }
}
