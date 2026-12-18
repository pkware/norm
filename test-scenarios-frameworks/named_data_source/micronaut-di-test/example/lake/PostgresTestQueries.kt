package example.lake

import io.micronaut.context.`annotation`.Requires
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.Any
import kotlin.Boolean
import kotlin.IllegalStateException
import kotlin.Long
import kotlin.Unit
import kotlin.jvm.Throws
import norm.NormDriver
import norm.RollbackException
import norm.TransactionScope
import norm.TransactionalConnectionProvider

@Singleton
@Requires(missingBeans = [TestQueries::class])
@Requires(beans = [DataSource::class])
public class PostgresTestQueries(
  @Named("lake")
  private val connectionProvider: TransactionalConnectionProvider,
) : TestQueries {
  private val driver: NormDriver = NormDriver(connectionProvider)

  @Throws(
    SQLException::class,
    IllegalStateException::class,
  )
  override fun transaction(readOnly: Boolean, body: TransactionScope.() -> Unit) {
    connectionProvider.transaction(readOnly, body)
  }

  @Throws(
    SQLException::class,
    IllegalStateException::class,
    RollbackException::class,
  )
  override fun <R> transactionWithResult(readOnly: Boolean, body: TransactionScope.() -> R): R = connectionProvider.transactionWithResult(readOnly, body)

  @Throws(SQLException::class)
  override fun <T : Any> countReadings(mapper: (count: Long) -> T): T {
    val sql = "SELECT count(*) FROM reading"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getLong(1),
      )
    }
    return driver.queryOne(sql, rowReader)
  }
}
