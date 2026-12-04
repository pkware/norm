package example.nulltestparameters

import java.sql.SQLException
import java.sql.Statement.EXECUTE_FAILED
import java.sql.Statement.SUCCESS_NO_INFO
import kotlin.Any
import kotlin.Int
import kotlin.IntArray
import kotlin.Long
import kotlin.String
import kotlin.collections.Iterable
import kotlin.jvm.Throws
import norm.Transactable

public interface Queries : Transactable {
  /**
   * ```sql
   * WITH inserted AS (
   *   INSERT INTO backlog (kind, datastore_id, path)
   *   VALUES (?, ?, ?)
   *   ON CONFLICT (kind, datastore_id, path) WHERE NOT claimed AND completed_at IS NULL DO NOTHING
   *   RETURNING id
   * )
   * INSERT INTO partial_listing (backlog_id, page_token, accumulated_item_count, accumulated_total_bytes)
   * SELECT id, ?, ?, ?
   * FROM inserted
   * WHERE CAST(? AS text) IS NOT NULL
   * ```
   *
   * @return An array containing the result of each batch. The array has the same number as elements as [stream]
   *         had. The number in each slot can have one of several meanings:
   *         1. A number greater than or equal to zero -- indicates that the
   *            command was processed successfully and is an update count giving the
   *            number of rows in the database that were affected by the command's execution
   *         2. A value of [SUCCESS_NO_INFO] -- indicates that the command was processed successfully
   *            but that the number of rows affected is unknown. pgjdbc reports this for `INSERT` statements when the
   *            connection sets `reWriteBatchedInserts=true`, because it merges the batch into multi-row statements
   *         3. A value of [EXECUTE_FAILED] -- indicates that the command failed to execute
   *            successfully and occurs only if a driver continues to process commands after a command fails
   */
  @Throws(SQLException::class)
  public fun <Input : Any> enqueueFrontierEntry(
    stream: Iterable<Input>,
    kind: (Input) -> String,
    datastoreId: (Input) -> Long,
    path: (Input) -> String,
    pageToken: (Input) -> String?,
    accumulatedItemCount: (Input) -> Long,
    accumulatedTotalBytes: (Input) -> Long,
    batchSize: Int,
  ): IntArray

  /**
   * ```sql
   * WITH inserted AS (
   *   INSERT INTO backlog (kind, datastore_id, path)
   *   VALUES (?, ?, ?)
   *   ON CONFLICT (kind, datastore_id, path) WHERE NOT claimed AND completed_at IS NULL DO NOTHING
   *   RETURNING id
   * )
   * INSERT INTO partial_listing (backlog_id, page_token, accumulated_item_count, accumulated_total_bytes)
   * SELECT id, ?, ?, ?
   * FROM inserted
   * WHERE CAST(? AS text) IS NOT NULL
   * ```
   *
   * Uses a batch size of 100.
   *
   * @return An array containing the result of each batch. The array has the same number as elements as [stream]
   *         had. The number in each slot can have one of several meanings:
   *         1. A number greater than or equal to zero -- indicates that the
   *            command was processed successfully and is an update count giving the
   *            number of rows in the database that were affected by the command's execution
   *         2. A value of [SUCCESS_NO_INFO] -- indicates that the command was processed successfully
   *            but that the number of rows affected is unknown. pgjdbc reports this for `INSERT` statements when the
   *            connection sets `reWriteBatchedInserts=true`, because it merges the batch into multi-row statements
   *         3. A value of [EXECUTE_FAILED] -- indicates that the command failed to execute
   *            successfully and occurs only if a driver continues to process commands after a command fails
   */
  @Throws(SQLException::class)
  public fun <Input : Any> enqueueFrontierEntry(
    stream: Iterable<Input>,
    kind: (Input) -> String,
    datastoreId: (Input) -> Long,
    path: (Input) -> String,
    pageToken: (Input) -> String?,
    accumulatedItemCount: (Input) -> Long,
    accumulatedTotalBytes: (Input) -> Long,
  ): IntArray = enqueueFrontierEntry(stream, kind, datastoreId, path, pageToken, accumulatedItemCount, accumulatedTotalBytes, 100)

  /**
   * ```sql
   * WITH inserted AS (
   *   INSERT INTO backlog (kind, datastore_id, path)
   *   VALUES (?, ?, ?)
   *   ON CONFLICT (kind, datastore_id, path) WHERE NOT claimed AND completed_at IS NULL DO NOTHING
   *   RETURNING id
   * )
   * INSERT INTO partial_listing (backlog_id, page_token, accumulated_item_count, accumulated_total_bytes)
   * SELECT id, ?, ?, ?
   * FROM inserted
   * WHERE CAST(? AS text) IS NOT NULL
   * ```
   *
   * @return The number of rows updated.
   */
  @Throws(SQLException::class)
  public fun enqueueFrontierEntry(
    kind: String,
    datastoreId: Long,
    path: String,
    pageToken: String?,
    accumulatedItemCount: Long,
    accumulatedTotalBytes: Long,
  ): Int
}
