package example.testqueries

import java.sql.PreparedStatement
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
import norm.ManyProcessor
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

  private fun <T : Any, Return> listAuthorsForAssertions(mapper: (id: Int, name: String) -> T, processor: ManyProcessor<T, Return>): Return {
    val sql = "SELECT * FROM author ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        getString(2),
      )
    }
    return processor.invoke(sql, rowReader, null)
  }

  override fun <T : Any> listAuthorsForAssertions(mapper: (id: Int, name: String) -> T): Many<T> = listAuthorsForAssertions(mapper, driver::queryMany)

  override fun <T : Any> listAuthorsForAssertionsDynamically(mapper: (id: Int, name: String) -> T): Query<T> = listAuthorsForAssertions(mapper) { sql, rowReader, _ -> driver.dynamic(sql, rowReader) }

  private fun <T : Any, Return> listAuditLog(mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T, processor: ManyProcessor<T, Return>): Return {
    val sql = "SELECT * FROM audit_log ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        getInt(2),
        auditActionAdapter.decode(getString(3)),
      )
    }
    return processor.invoke(sql, rowReader, null)
  }

  override fun <T : Any> listAuditLog(mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): Many<T> = listAuditLog(mapper, driver::queryMany)

  override fun <T : Any> listAuditLogDynamically(mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): Query<T> = listAuditLog(mapper) { sql, rowReader, _ -> driver.dynamic(sql, rowReader) }

  private fun <T : Any, Return> listAuditLogByAction(
    action: AuditAction,
    mapper: (
      id: Int,
      author_id: Int,
      action: AuditAction,
    ) -> T,
    processor: ManyProcessor<T, Return>,
  ): Return {
    val sql = "SELECT * FROM audit_log WHERE action = ? ORDER BY id"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        getInt(2),
        auditActionAdapter.decode(getString(3)),
      )
    }
    val queryBinder: (PreparedStatement.() -> Unit)? = {
      setObject(1, auditActionAdapter.encode(action), Types.OTHER)
    }
    return processor.invoke(sql, rowReader, queryBinder)
  }

  override fun <T : Any> listAuditLogByAction(action: AuditAction, mapper: (
    id: Int,
    author_id: Int,
    action: AuditAction,
  ) -> T): Many<T> = listAuditLogByAction(action, mapper, driver::queryMany)

  private fun <T : Any, Return> countAuditLogByAuthor(mapper: (author_id: Int, entries: Long) -> T, processor: ManyProcessor<T, Return>): Return {
    val sql = "SELECT author_id, count(*) AS entries FROM audit_log GROUP BY author_id ORDER BY author_id"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        getLong(2),
      )
    }
    return processor.invoke(sql, rowReader, null)
  }

  override fun <T : Any> countAuditLogByAuthor(mapper: (author_id: Int, entries: Long) -> T): Many<T> = countAuditLogByAuthor(mapper, driver::queryMany)

  override fun <T : Any> countAuditLogByAuthorDynamically(mapper: (author_id: Int, entries: Long) -> T): Query<T> = countAuditLogByAuthor(mapper) { sql, rowReader, _ -> driver.dynamic(sql, rowReader) }
}
