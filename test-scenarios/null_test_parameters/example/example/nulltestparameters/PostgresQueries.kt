package example.nulltestparameters

import java.sql.SQLException
import kotlin.Any
import kotlin.Boolean
import kotlin.IllegalStateException
import kotlin.Int
import kotlin.IntArray
import kotlin.Long
import kotlin.String
import kotlin.Unit
import kotlin.collections.Iterable
import kotlin.jvm.Throws
import norm.NormDriver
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

  @Throws(SQLException::class)
  override fun enqueueFrontierEntry(
    kind: String,
    datastoreId: Long,
    path: String,
    pageToken: String?,
    accumulatedItemCount: Long,
    accumulatedTotalBytes: Long,
  ): Int {
    val sql = """
        |WITH inserted AS (
        |  INSERT INTO backlog (kind, datastore_id, path)
        |  VALUES (?, ?, ?)
        |  ON CONFLICT (kind, datastore_id, path) WHERE NOT claimed AND completed_at IS NULL DO NOTHING
        |  RETURNING id
        |)
        |INSERT INTO partial_listing (backlog_id, page_token, accumulated_item_count, accumulated_total_bytes)
        |SELECT id, ?, ?, ?
        |FROM inserted
        |WHERE CAST(? AS text) IS NOT NULL
        """.trimMargin()
    return driver.executeRows(sql) {
      setString(1, kind)
      setLong(2, datastoreId)
      setString(3, path)
      setString(4, pageToken)
      setLong(5, accumulatedItemCount)
      setLong(6, accumulatedTotalBytes)
      setString(7, pageToken)
    }
  }

  @Throws(SQLException::class)
  override fun <Input : Any> enqueueFrontierEntry(
    stream: Iterable<Input>,
    kind: (Input) -> String,
    datastoreId: (Input) -> Long,
    path: (Input) -> String,
    pageToken: (Input) -> String?,
    accumulatedItemCount: (Input) -> Long,
    accumulatedTotalBytes: (Input) -> Long,
    batchSize: Int,
  ): IntArray {
    val sql = """
        |WITH inserted AS (
        |  INSERT INTO backlog (kind, datastore_id, path)
        |  VALUES (?, ?, ?)
        |  ON CONFLICT (kind, datastore_id, path) WHERE NOT claimed AND completed_at IS NULL DO NOTHING
        |  RETURNING id
        |)
        |INSERT INTO partial_listing (backlog_id, page_token, accumulated_item_count, accumulated_total_bytes)
        |SELECT id, ?, ?, ?
        |FROM inserted
        |WHERE CAST(? AS text) IS NOT NULL
        """.trimMargin()
    return driver.executeBatch(sql, stream, batchSize) { entry ->
      setString(1, kind(entry))
      setLong(2, datastoreId(entry))
      setString(3, path(entry))
      setString(4, pageToken(entry))
      setLong(5, accumulatedItemCount(entry))
      setLong(6, accumulatedTotalBytes(entry))
      setString(7, pageToken(entry))
    }
  }
}
