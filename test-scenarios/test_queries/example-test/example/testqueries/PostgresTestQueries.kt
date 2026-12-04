package example.testqueries

import java.sql.ResultSet
import java.sql.SQLException
import java.sql.Types
import kotlin.Any
import kotlin.Boolean
import kotlin.IllegalStateException
import kotlin.Int
import kotlin.Long
import kotlin.String
import kotlin.Unit
import kotlin.jvm.Throws
import norm.ColumnAdapter
import norm.Many
import norm.NormDriver
import norm.Query
import norm.RollbackException
import norm.TransactionScope
import norm.TransactionalConnectionProvider

public class PostgresTestQueries(
  private val connectionProvider: TransactionalConnectionProvider,
  private val auditActionAdapter: ColumnAdapter<AuditAction, String> = AuditActionAdapter(),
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

  private fun <T : Any> listAuthorsForAssertions(resultSet: ResultSet, mapper: (id: Int, name: String) -> T): T = resultSet.run {
    mapper(
      getInt(1),
      getString(2),
    )
  }

  override fun <T : Any> listAuthorsForAssertions(mapper: (id: Int, name: String) -> T): Many<T> {
    val sql = "SELECT * FROM author ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      listAuthorsForAssertions(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> listAuthorsForAssertionsDynamically(mapper: (id: Int, name: String) -> T): Query<T> {
    val sql = "SELECT * FROM author ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      listAuthorsForAssertions(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  private fun <T : Any> listAuditLog(resultSet: ResultSet, mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): T = resultSet.run {
    mapper(
      getInt(1),
      getInt(2),
      auditActionAdapter.decode(getString(3)),
    )
  }

  override fun <T : Any> listAuditLog(mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM audit_log ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      listAuditLog(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> listAuditLogDynamically(mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): Query<T> {
    val sql = "SELECT * FROM audit_log ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      listAuditLog(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }

  override fun <T : Any> listAuditLogByAction(action: AuditAction, mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): Many<T> {
    val sql = "SELECT * FROM audit_log WHERE action = ? ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        getInt(2),
        auditActionAdapter.decode(getString(3)),
      )
    }
    return driver.queryMany(sql, rowReader) {
      setObject(1, auditActionAdapter.encode(action), Types.OTHER)
    }
  }

  private fun <T : Any> countAuditLogByAuthor(resultSet: ResultSet, mapper: (author_id: Int, entries: Long) -> T): T = resultSet.run {
    mapper(
      getInt(1),
      getLong(2),
    )
  }

  override fun <T : Any> countAuditLogByAuthor(mapper: (author_id: Int, entries: Long) -> T): Many<T> {
    val sql = "SELECT author_id, count(*) AS entries FROM audit_log GROUP BY author_id ORDER BY author_id"
    val rowReader: ResultSet.() -> T = {
      countAuditLogByAuthor(this, mapper)
    }
    return driver.queryMany(sql, rowReader)
  }

  override fun <T : Any> countAuditLogByAuthorDynamically(mapper: (author_id: Int, entries: Long) -> T): Query<T> {
    val sql = "SELECT author_id, count(*) AS entries FROM audit_log GROUP BY author_id ORDER BY author_id"
    val rowReader: ResultSet.() -> T = {
      countAuditLogByAuthor(this, mapper)
    }
    return driver.dynamic(sql, rowReader)
  }
}
