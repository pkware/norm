package norm.e2e.micronaut.named

import assertk.assertThat
import assertk.assertions.isEqualTo
import io.micronaut.context.ApplicationContext
import io.micronaut.inject.qualifiers.Qualifiers
import io.micronaut.transaction.TransactionOperations
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.sql.Connection
import example.PostgresQueries as DefaultQueries
import example.lake.PostgresQueries as LakeQueries
import example.lake.PostgresTestQueries as LakeTestQueries

/**
 * Runs an application with a Norm database on the default data source and another on `datasources.lake`.
 *
 * Each data source points at its own Postgres container holding only its database's schema, so a query
 * fails when it reaches the other data source.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NamedDataSourceTest {

  private lateinit var context: ApplicationContext

  @BeforeAll
  fun startContext() {
    context = ApplicationContext.run(
      dataSourceProperties("default", "defaultdb", "comprehensive") +
        dataSourceProperties("lake", "lakedb", "named_data_source"),
    )
  }

  @AfterAll
  fun stopContext() {
    context.close()
  }

  @Test
  fun `queries of the unnamed database run against the default data source`() {
    val queries = context.getBean(DefaultQueries::class.java)

    transactionOperations("default").executeWrite { status ->
      queries.addAuthor("Jane Austen", null)
      status.setRollbackOnly()
    }
  }

  @Test
  fun `queries of the named database run against the named data source`() {
    val queries = context.getBean(LakeQueries::class.java)

    var value: String? = null
    transactionOperations("lake").executeWrite { status ->
      queries.addReading(1, "first")
      value = queries.getReading(1).value
      status.setRollbackOnly()
    }

    assertThat(value).isEqualTo("first")
  }

  @Test
  fun `test queries of the named database join its transactions`() {
    val queries = context.getBean(LakeQueries::class.java)
    val testQueries = context.getBean(LakeTestQueries::class.java)

    var countInTransaction: Long? = null
    transactionOperations("lake").executeWrite { status ->
      queries.addReading(1, "first")
      countInTransaction = testQueries.countReadings()
      status.setRollbackOnly()
    }

    assertThat(countInTransaction).isEqualTo(1L)
    assertThat(testQueries.countReadings()).isEqualTo(0L)
  }

  @Suppress("UNCHECKED_CAST")
  private fun transactionOperations(dataSourceName: String): TransactionOperations<Connection> =
    context.getBean(TransactionOperations::class.java, Qualifiers.byName(dataSourceName))
      as TransactionOperations<Connection>

  private fun dataSourceProperties(name: String, database: String, scenario: String): Map<String, Any> = mapOf(
    "datasources.$name.url" to
      "jdbc:tc:postgresql:18-alpine:///$database?TC_INITSCRIPT=file:../test-scenarios-frameworks/$scenario/schema.sql",
    "datasources.$name.driver-class-name" to "org.testcontainers.jdbc.ContainerDatabaseDriver",
    "datasources.$name.username" to "test",
    "datasources.$name.password" to "test",
  )
}
