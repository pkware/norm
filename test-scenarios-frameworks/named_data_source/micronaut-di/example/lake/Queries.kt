package example.lake

import java.sql.SQLException
import java.sql.Statement.EXECUTE_FAILED
import java.sql.Statement.SUCCESS_NO_INFO
import kotlin.Any
import kotlin.Int
import kotlin.IntArray
import kotlin.String
import kotlin.collections.Iterable
import kotlin.jvm.Throws
import norm.Transactable

public interface Queries : Transactable {
  /**
   * ```sql
   * SELECT * FROM reading WHERE id = ?
   * ```
   */
  @Throws(SQLException::class)
  public fun <T : Any> getReading(id: Int, mapper: (
    id: Int,
    `value`: String,
    mood: Mood?,
  ) -> T): T

  /**
   * ```sql
   * SELECT * FROM reading WHERE id = ?
   * ```
   */
  @Throws(SQLException::class)
  public fun getReading(id: Int): Reading = getReading(id, ::Reading)

  /**
   * ```sql
   * INSERT INTO reading (id, value) VALUES (?, ?)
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
  public fun <Input : Any> addReading(
    stream: Iterable<Input>,
    id: (Input) -> Int,
    `value`: (Input) -> String,
    batchSize: Int,
  ): IntArray

  /**
   * ```sql
   * INSERT INTO reading (id, value) VALUES (?, ?)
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
  public fun <Input : Any> addReading(
    stream: Iterable<Input>,
    id: (Input) -> Int,
    `value`: (Input) -> String,
  ): IntArray = addReading(stream, id, `value`, 100)

  /**
   * ```sql
   * INSERT INTO reading (id, value) VALUES (?, ?)
   * ```
   *
   * @return The number of rows updated.
   */
  @Throws(SQLException::class)
  public fun addReading(id: Int, `value`: String): Int
}
