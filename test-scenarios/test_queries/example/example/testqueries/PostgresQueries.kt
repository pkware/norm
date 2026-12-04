package example.testqueries

import java.sql.ResultSet
import java.sql.SQLException
import kotlin.Any
import kotlin.Boolean
import kotlin.IllegalStateException
import kotlin.Int
import kotlin.String
import kotlin.Unit
import kotlin.jvm.Throws
import norm.Many
import norm.NormDriver
import norm.Query
import norm.RollbackException
import norm.TransactionScope
import norm.TransactionalConnectionProvider

public class PostgresQueries(
  private val connectionProvider: TransactionalConnectionProvider,
) : Queries {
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

  private fun <T : Any> listAuthors(resultSet: ResultSet, mapper: (id: Int, name: String) -> T): T = resultSet.run {
    mapper(
      getInt(1),
      getString(2),
    )
  }

  override fun <T : Any> listAuthors(mapper: (id: Int, name: String) -> T): Many<T> {
    val sql = "SELECT * FROM author ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      listAuthors(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> listAuthorsDynamically(mapper: (id: Int, name: String) -> T): Query<T> {
    val sql = "SELECT * FROM author ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      listAuthors(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }
}
