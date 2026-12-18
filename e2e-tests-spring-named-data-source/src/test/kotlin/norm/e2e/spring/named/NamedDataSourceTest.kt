package norm.e2e.spring.named

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.springframework.context.annotation.AnnotationConfigApplicationContext
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import example.PostgresQueries as DefaultQueries
import example.lake.PostgresQueries as LakeQueries
import example.lake.PostgresTestQueries as LakeTestQueries

/** Runs the databases of [NamedDataSourceConfiguration] in one application context. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class NamedDataSourceTest {

  private lateinit var context: AnnotationConfigApplicationContext

  @BeforeAll
  fun startContext() {
    context = AnnotationConfigApplicationContext(NamedDataSourceConfiguration::class.java)
  }

  @AfterAll
  fun stopContext() {
    context.close()
  }

  @Test
  fun `queries of the unnamed database run against the primary data source`() {
    val queries = context.getBean(DefaultQueries::class.java)

    transactionTemplate("transactionManager").executeWithoutResult { status ->
      queries.addAuthor("Jane Austen", null)
      status.setRollbackOnly()
    }
  }

  @Test
  fun `queries of the named database run against the named data source`() {
    val queries = context.getBean(LakeQueries::class.java)

    var value: String? = null
    transactionTemplate("lakeTransactionManager").executeWithoutResult { status ->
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
    transactionTemplate("lakeTransactionManager").executeWithoutResult { status ->
      queries.addReading(1, "first")
      countInTransaction = testQueries.countReadings()
      status.setRollbackOnly()
    }

    assertThat(countInTransaction).isEqualTo(1L)
    assertThat(testQueries.countReadings()).isEqualTo(0L)
  }

  private fun transactionTemplate(transactionManagerName: String) =
    TransactionTemplate(context.getBean(transactionManagerName, PlatformTransactionManager::class.java))
}
