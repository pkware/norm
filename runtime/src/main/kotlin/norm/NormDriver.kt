package norm

import org.intellij.lang.annotations.Language
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import java.sql.SQLTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.stream.Stream
import java.util.stream.StreamSupport
import javax.sql.DataSource
import kotlin.jvm.Throws

/**
 * Provides APIs for executing SQL statements against a database.
 *
 * Connections are obtained through the [ConnectionProvider] supplied at construction time. For standalone use,
 * construct with a [DataSource]:
 * ```kotlin
 * val driver = NormDriver(dataSource)
 * ```
 *
 * For framework-managed transactions (Micronaut `@Transactional`, Spring `@Transactional`), supply a
 * [ConnectionProvider] that participates in the active transaction context. This ensures that Norm queries
 * automatically share the framework's connection and transaction scope.
 */
public class NormDriver(private val connectionProvider: ConnectionProvider) {

  /**
   * Creates a [NormDriver] backed by a [DataSource].
   *
   * Each query obtains a new connection from the [dataSource] and closes it after the operation completes.
   * This constructor is appropriate for standalone use without a framework.
   */
  public constructor(dataSource: DataSource) : this(TransactionalConnectionProvider(dataSource))

  /**
   * Executes a SQL statement.
   *
   * @param sql to execute.
   * @param action to execute with the [PreparedStatement].
   * @param RowType Type to return.
   *
   * @throws SQLException if a database access error occurs.
   * @throws SQLTimeoutException when the driver has determined that the timeout value specified by the
   * `setLoginTimeout` method has been exceeded and has at least tried to cancel the current database connection
   * attempt.
   */
  @Throws(SQLException::class, SQLTimeoutException::class)
  public fun <RowType> execute(@Language("PostgreSQL") sql: String, action: PreparedStatement.() -> RowType): RowType =
    connectionProvider.withConnection { connection ->
      connection.prepareStatement(sql).use(action)
    }

  /**
   * Executes a query that returns exactly 1 row.
   *
   * @param sql to execute.
   * @property rowReader Expression to extract a [RowType] from the [ResultSet].
   * @property queryBinder Expression to populate and prepare the [PreparedStatement]. `null` if no changes need to be made
   * to the [PreparedStatement], such as when not providing query arguments.
   * @param RowType Type to return.
   * @return A single [RowType].
   *
   * @throws IllegalStateException if the query returns 0 results or more than one result.
   * @throws SQLException if a database access error occurs.
   * @throws SQLTimeoutException when the driver has determined that the timeout value specified by the
   * `setLoginTimeout` method has been exceeded and has at least tried to cancel the current database connection
   * attempt.
   *
   * @see queryMany if multiple results should be allowed.
   */
  @Throws(IllegalStateException::class, SQLException::class, SQLTimeoutException::class)
  public fun <RowType> queryOne(
    @Language("PostgreSQL") sql: String,
    rowReader: (ResultSet) -> RowType,
    queryBinder: (PreparedStatement.() -> Unit)? = null,
  ): RowType = readRows(sql, queryBinder) { resultSet ->
    check(resultSet.next()) { "No results returned for $sql" }
    resultSet.readLastRow(sql, rowReader)
  }

  /**
   * Prepares a [Many] for loading multiple rows from a query.
   *
   * This function _does not_ execute the query.
   *
   * @param sql to execute.
   * @property rowReader Expression to extract a [RowType] from the [ResultSet].
   * @property queryBinder Expression to populate and prepare the [PreparedStatement].
   * @param RowType Type to return.
   * @return the deferred execution of the [sql] query.
   *
   * @see queryOne if a single result must exist.
   */
  public fun <RowType> queryMany(
    @Language("PostgreSQL") sql: String,
    rowReader: ResultSet.() -> RowType,
    queryBinder: (PreparedStatement.() -> Unit)? = null,
  ): Many<RowType> = JdbcMany(sql, rowReader, queryBinder)

  /**
   * Executes a SQL statement, returning the number of modified rows.
   *
   * @param sql to execute.
   * @property queryBinder Expression to populate and prepare the [PreparedStatement].
   * @return The number of rows updated.
   *
   * @throws SQLException if a database access error occurs.
   * @throws SQLTimeoutException when the driver has determined that the timeout value specified by the
   * `setLoginTimeout` method has been exceeded and has at least tried to cancel the current database connection
   * attempt.
   */
  @Throws(SQLException::class, SQLTimeoutException::class)
  public fun executeRows(
    @Language("PostgreSQL") sql: String,
    queryBinder: (PreparedStatement.() -> Unit)? = null,
  ): Int = execute(sql) {
    queryBinder?.invoke(this)
    executeUpdate()
  }

  /**
   * Executes [sql] once per element of [items], sending the statements to the database in batches of [batchSize].
   *
   * Each element is bound with [bind] and added to the batch. A batch is sent whenever it holds [batchSize]
   * elements, and once more at the end if elements remain. A [batchSize] of zero or less sends a single batch after
   * the last element.
   *
   * @param sql to execute.
   * @param items elements to bind, one per execution of [sql].
   * @param batchSize number of elements sent per batch.
   * @param bind populates the parameters of the [PreparedStatement] from an element.
   * @param Input element type.
   * @return the update count of every element in iteration order. Empty when [items] is empty.
   *
   * @throws SQLException if a database access error occurs.
   * @throws SQLTimeoutException when the driver has determined that the timeout value specified by the
   * `setLoginTimeout` method has been exceeded and has at least tried to cancel the current database connection
   * attempt.
   */
  @Throws(SQLException::class, SQLTimeoutException::class)
  public fun <Input> executeBatch(
    @Language("PostgreSQL") sql: String,
    items: Iterable<Input>,
    batchSize: Int,
    bind: PreparedStatement.(Input) -> Unit,
  ): IntArray = connectionProvider.withConnection { connection ->
    connection.prepareStatement(sql).use { statement ->
      val results = mutableListOf<IntArray>()
      var totalCount = 0
      statement.addBatches(items, batchSize, bind) { batchCount ->
        results.add(statement.executeBatch())
        totalCount += batchCount
      }
      combineBatchResults(results, totalCount, batchSize)
    }
  }

  /**
   * Executes [sql] once per element of [items] in batches of [batchSize], reading the generated keys of every batch.
   *
   * Batching follows [executeBatch]. After each batch is sent, every row of [PreparedStatement.getGeneratedKeys] is
   * read with [rowReader].
   *
   * @param sql to execute. Must not contain a `RETURNING` clause. [columnNames] selects the returned columns.
   * @param columnNames columns whose generated values are read from each batch.
   * @param items elements to bind, one per execution of [sql].
   * @param batchSize number of elements sent per batch.
   * @param rowReader extracts a [RowType] from a row of generated keys.
   * @param bind populates the parameters of the [PreparedStatement] from an element.
   * @param Input element type.
   * @param RowType Type to return.
   * @return the rows read by [rowReader], in batch order and, within a batch, in [ResultSet] order. Empty when
   * [items] is empty.
   *
   * @throws SQLException if a database access error occurs.
   * @throws SQLTimeoutException when the driver has determined that the timeout value specified by the
   * `setLoginTimeout` method has been exceeded and has at least tried to cancel the current database connection
   * attempt.
   */
  @Throws(SQLException::class, SQLTimeoutException::class)
  public fun <Input, RowType> executeBatchReturning(
    @Language("PostgreSQL") sql: String,
    columnNames: Array<String>,
    items: Iterable<Input>,
    batchSize: Int,
    rowReader: ResultSet.() -> RowType,
    bind: PreparedStatement.(Input) -> Unit,
  ): List<RowType> = connectionProvider.withConnection { connection ->
    connection.prepareStatement(sql, columnNames).use { statement ->
      val rows = mutableListOf<RowType>()
      statement.addBatches(items, batchSize, bind) {
        statement.executeBatch()
        statement.generatedKeys.use { generatedKeys ->
          while (generatedKeys.next()) {
            rows.add(generatedKeys.rowReader())
          }
        }
      }
      rows
    }
  }

  /**
   * Prepares a [Query] for executing a dynamic query.
   *
   * This function _does not_ execute the query.
   *
   * Unlike other methods in this class, this function doesn't take a `queryBinder`. That's because building a dynamic
   * query with arbitrary parameters in addition to parameters defined statically is extremely brittle. It requires
   * developers to look in multiple locations for the right combination of argument names, positions, and ordering.
   * Queries that are intended for dynamic use should define only the `SELECT` clause.
   *
   * @param sql to execute.
   * @property rowReader Expression to extract a [RowType] from the [ResultSet].
   * @param RowType Type to return.
   * @return the deferred execution of the [sql] query.
   */
  public fun <RowType> dynamic(
    @Language("PostgreSQL") sql: String,
    rowReader: ResultSet.() -> RowType,
  ): Query<RowType> = BindingQuery(sql, rowReader, this)

  /**
   * Binds each of [items] and adds it to the batch.
   *
   * @param flush sends the pending batch and receives its element count.
   */
  private fun <Input> PreparedStatement.addBatches(
    items: Iterable<Input>,
    batchSize: Int,
    bind: PreparedStatement.(Input) -> Unit,
    flush: (batchCount: Int) -> Unit,
  ) {
    var batchCount = 0
    for (item in items) {
      bind(item)
      addBatch()
      batchCount++
      if (batchCount == batchSize) {
        flush(batchCount)
        batchCount = 0
      }
    }
    if (batchCount > 0) {
      flush(batchCount)
    }
  }

  private fun combineBatchResults(results: List<IntArray>, totalCount: Int, batchSize: Int): IntArray =
    when (results.size) {
      0 -> IntArray(0)
      1 -> results[0]
      else -> {
        val result = results[0].copyOf(totalCount)
        for (i in 1 until results.size) {
          results[i].copyInto(result, batchSize * i)
        }
        result
      }
    }

  private fun <RowType> readRows(
    sql: String,
    queryBinder: (PreparedStatement.() -> Unit)?,
    read: (ResultSet) -> RowType,
  ): RowType = execute(sql) {
    queryBinder?.invoke(this)
    executeQuery().use(read)
  }

  private fun <RowType> ResultSet.readLastRow(sql: String, rowReader: (ResultSet) -> RowType): RowType {
    val result = rowReader(this)
    check(!next()) { "ResultSet returned more than 1 row for $sql" }
    return result
  }

  /**
   * @param sql to execute.
   * @property rowReader Expression to extract a [RowType] from the [ResultSet].
   * @property queryBinder Expression to populate and prepare the [PreparedStatement].
   * @param RowType Type to return.
   */
  private inner class JdbcMany<RowType>(
    @param:Language("PostgreSQL") private val sql: String,
    private val rowReader: ResultSet.() -> RowType,
    private val queryBinder: (PreparedStatement.() -> Unit)? = null,
  ) : Many<RowType> {

    override fun stream(): Stream<RowType> {
      val borrowed = connectionProvider.borrowConnection()
      var statement: PreparedStatement? = null
      try {
        val prepared = borrowed.connection.prepareStatement(sql)
        statement = prepared
        queryBinder?.invoke(prepared)
        val resultSet = prepared.executeQuery()
        val closed = AtomicBoolean(false)
        val closeAll = {
          if (closed.compareAndSet(false, true)) {
            resultSet.close()
            prepared.close()
            borrowed.close()
          }
        }
        val spliterator = ResultSetSpliterator(resultSet, closeAll, rowReader)
        return StreamSupport.stream(spliterator, false).onClose(closeAll)
      } catch (cause: Throwable) {
        cause.suppressFailuresOf { statement?.close() }
        cause.suppressFailuresOf { borrowed.close() }
        throw cause
      }
    }

    override fun <C : MutableCollection<RowType>> collection(factory: () -> C): C {
      val collection = factory()
      readRows(sql, queryBinder) { resultSet ->
        while (resultSet.next()) {
          collection.add(rowReader(resultSet))
        }
      }
      return collection
    }

    override fun firstOrNull(): RowType? = readRows(sql, queryBinder) { resultSet ->
      if (resultSet.next()) resultSet.readLastRow(sql, rowReader) else null
    }
  }
}
