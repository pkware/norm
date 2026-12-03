package norm

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasMessage
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.mockito.Mock
import org.mockito.junit.jupiter.MockitoExtension
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.eq
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource

/**
 * Tests that [NormDriver] correctly delegates to [ConnectionProvider] and releases connections.
 *
 * The [ConnectionProvider] used in these tests tracks whether each connection-acquisition path was properly released:
 * - [withConnectionReleased] — set when [ConnectionProvider.withConnection] returns (via `finally`). Used by
 *   [queryOne][NormDriver.queryOne] and [executeRows][NormDriver.executeRows].
 * - [borrowReleaseCount] — number of times the [BorrowedConnection] release callback fired. Used by
 *   [stream][Many.stream], where the connection must outlive the method call.
 */
@ExtendWith(MockitoExtension::class)
class NormDriverTest {

  @Mock
  lateinit var connection: Connection

  @Mock
  lateinit var preparedStatement: PreparedStatement

  @Mock
  lateinit var resultSet: ResultSet

  /** Whether [ConnectionProvider.withConnection] released the connection (via its `finally` block). */
  private var withConnectionReleased = false

  /** Number of times [ConnectionProvider.borrowConnection]'s release callback was invoked. */
  private var borrowReleaseCount = 0

  /** Produces the result of [Connection.prepareStatement]; tests replace it to make preparation fail. */
  private var prepareStatement: () -> PreparedStatement = { preparedStatement }

  /** Names each batch interaction in the order it happens. */
  private val events = mutableListOf<String>()

  private lateinit var driver: NormDriver

  @BeforeEach
  fun setup() {
    withConnectionReleased = false
    borrowReleaseCount = 0
    prepareStatement = { preparedStatement }

    val provider = object : ConnectionProvider {
      override fun <R> withConnection(block: (Connection) -> R): R {
        try {
          return block(connection)
        } finally {
          withConnectionReleased = true
        }
      }

      override fun borrowConnection(): BorrowedConnection = BorrowedConnection(connection) {
        borrowReleaseCount++
      }
    }
    driver = NormDriver(provider)
  }

  private fun stubAddBatch() {
    doAnswer { events.add("addBatch") }.whenever(preparedStatement).addBatch()
  }

  private fun <T> recordingItems(items: List<T>): Iterable<T> = Iterable {
    events.add("iterate")
    items.iterator()
  }

  /** Routes the single-argument [Connection.prepareStatement] to [prepareStatement]. */
  private fun stubPrepareStatement() {
    whenever(connection.prepareStatement(any<String>())).thenAnswer { prepareStatement() }
  }

  /** Single-row queries use [ConnectionProvider.withConnection] — connection is scoped to the lambda. */
  @Nested
  inner class QueryOne {
    @BeforeEach
    fun stubPrepare() = stubPrepareStatement()

    @Test
    fun `returns mapped result`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, false)
      whenever(resultSet.getString(1)).thenReturn("Alice")

      val result = driver.queryOne("SELECT name FROM users WHERE id = ?", { it.getString(1) }) {
        setInt(1, 42)
      }

      assertThat(result).isEqualTo("Alice")
    }

    @Test
    fun `connection is released after completion`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, false)
      whenever(resultSet.getString(1)).thenReturn("Alice")

      driver.queryOne("SELECT name FROM users", { it.getString(1) })

      assertThat(withConnectionReleased).isTrue()
    }

    @Test
    fun `connection is released when query throws`() {
      whenever(preparedStatement.executeQuery()).thenThrow(SQLException("connection lost"))

      assertFailure {
        driver.queryOne("SELECT name FROM users", { it.getString(1) })
      }

      assertThat(withConnectionReleased).isTrue()
    }

    @Test
    fun `zero rows throws`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(false)

      assertFailure {
        driver.queryOne("SELECT name FROM users", { it.getString(1) })
      }.isInstanceOf<IllegalStateException>().hasMessage("No results returned for SELECT name FROM users")
    }

    @Test
    fun `two rows throws`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, true)
      whenever(resultSet.getString(1)).thenReturn("Alice")

      assertFailure {
        driver.queryOne("SELECT name FROM users", { it.getString(1) })
      }.isInstanceOf<IllegalStateException>().hasMessage(
        "ResultSet returned more than 1 row for SELECT name FROM users",
      )
    }

    @Test
    fun `single row mapped to null returns null`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, false)
      whenever(resultSet.getString(1)).thenReturn(null)

      val result = driver.queryOne("SELECT name FROM users", { it.getString(1) })

      assertThat(result).isNull()
    }
  }

  /** Write operations use [ConnectionProvider.withConnection] — connection is scoped to the lambda. */
  @Nested
  inner class ExecuteRows {
    @BeforeEach
    fun stubPrepare() = stubPrepareStatement()

    @Test
    fun `returns affected row count`() {
      whenever(preparedStatement.executeUpdate()).thenReturn(3)

      val result = driver.executeRows("UPDATE users SET active = true")

      assertThat(result).isEqualTo(3)
    }

    @Test
    fun `connection is released after completion`() {
      whenever(preparedStatement.executeUpdate()).thenReturn(1)

      driver.executeRows("DELETE FROM users WHERE id = ?") { setInt(1, 1) }

      assertThat(withConnectionReleased).isTrue()
    }
  }

  /**
   * Streaming queries use [ConnectionProvider.borrowConnection] — the connection outlives the method call
   * because the caller consumes the [java.util.stream.Stream] lazily. The caller must close the stream to
   * release the connection.
   */
  @Nested
  inner class StreamTests {
    @BeforeEach
    fun stubPrepare() = stubPrepareStatement()

    @Test
    fun `lazily reads ResultSet rows`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, true, true, false)
      whenever(resultSet.getString(1)).thenReturn("Alice", "Bob", "Charlie")

      val result = driver.queryMany("SELECT name FROM users", { getString(1) }).stream().toList()

      assertThat(result).containsExactly("Alice", "Bob", "Charlie")
    }

    @Test
    fun `borrowed connection is released when stream is closed`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)

      driver.queryMany("SELECT name FROM users", { getString(1) }).stream().close()

      assertThat(borrowReleaseCount).isEqualTo(1)
    }

    @Test
    fun `consumed stream closes each resource once when closed`() {
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, false)
      whenever(resultSet.getString(1)).thenReturn("Alice")

      val stream = driver.queryMany("SELECT name FROM users", { getString(1) }).stream()
      stream.toList()
      stream.close()

      assertThat(borrowReleaseCount).isEqualTo(1)
      verify(resultSet).close()
      verify(preparedStatement).close()
    }

    @Test
    fun `prepareStatement failure releases the borrowed connection`() {
      val failure = SQLException("prepare failed")
      prepareStatement = { throw failure }

      assertFailure {
        driver.queryMany("SELECT name FROM users", { getString(1) }).stream()
      }.isEqualTo(failure)

      assertThat(borrowReleaseCount).isEqualTo(1)
    }

    @Test
    fun `binder failure closes the statement and releases the borrowed connection`() {
      val failure = SQLException("bind failed")

      assertFailure {
        driver.queryMany("SELECT name FROM users", { getString(1) }) { throw failure }.stream()
      }.isEqualTo(failure)

      verify(preparedStatement).close()
      assertThat(borrowReleaseCount).isEqualTo(1)
    }

    @Test
    fun `executeQuery failure closes the statement and releases the borrowed connection`() {
      val failure = SQLException("query failed")
      whenever(preparedStatement.executeQuery()).thenThrow(failure)

      assertFailure {
        driver.queryMany("SELECT name FROM users", { getString(1) }).stream()
      }.isEqualTo(failure)

      verify(preparedStatement).close()
      assertThat(borrowReleaseCount).isEqualTo(1)
    }

    @Test
    fun `cleanup failure is suppressed and the original exception propagates`() {
      val failure = SQLException("query failed")
      val closeFailure = SQLException("close failed")
      whenever(preparedStatement.executeQuery()).thenThrow(failure)
      whenever(preparedStatement.close()).thenThrow(closeFailure)

      val thrown = runCatching {
        driver.queryMany("SELECT name FROM users", { getString(1) }).stream()
      }.exceptionOrNull()

      assertThat(thrown).isNotNull().isEqualTo(failure)
      assertThat(thrown!!.suppressed.toList()).containsExactly(closeFailure)
      assertThat(borrowReleaseCount).isEqualTo(1)
    }
  }

  /** Batch execution uses [ConnectionProvider.withConnection] — connection and statement are scoped to the call. */
  @Nested
  inner class ExecuteBatch {
    private val sql = "INSERT INTO t (name) VALUES (?)"

    @BeforeEach
    fun stubPrepare() {
      prepareStatement = {
        events.add("prepare")
        preparedStatement
      }
      stubPrepareStatement()
    }

    private fun stubFlushes(vararg flushResults: IntArray) {
      val remaining = ArrayDeque(flushResults.toList())
      whenever(preparedStatement.executeBatch()).thenAnswer {
        events.add("executeBatch")
        remaining.removeFirst()
      }
    }

    private fun executeBatch(items: List<Int>, batchSize: Int): IntArray =
      driver.executeBatch(sql, recordingItems(items), batchSize) { item -> events.add("bind $item") }

    private fun assertSingleFlushAtEnd(batchSize: Int) {
      val flushed = intArrayOf(1, 1, 1)
      stubAddBatch()
      stubFlushes(flushed)

      val result = executeBatch(listOf(1, 2, 3), batchSize)

      assertThat(events).containsExactly(
        "prepare", "iterate",
        "bind 1", "addBatch", "bind 2", "addBatch", "bind 3", "addBatch",
        "executeBatch",
      )
      assertThat(result).isSameInstanceAs(flushed)
    }

    @Test
    fun `empty input prepares the statement, does not flush, and returns an empty array`() {
      val result = executeBatch(emptyList(), batchSize = 3)

      assertThat(events).containsExactly("prepare", "iterate")
      verify(preparedStatement, never()).executeBatch()
      assertThat(result.toList()).isEmpty()
    }

    @Test
    fun `input equal to the batch size flushes once and returns that flush`() {
      val flushed = intArrayOf(1, 1, 1)
      stubAddBatch()
      stubFlushes(flushed)

      val result = executeBatch(listOf(1, 2, 3), batchSize = 3)

      assertThat(events).containsExactly(
        "prepare", "iterate",
        "bind 1", "addBatch", "bind 2", "addBatch", "bind 3", "addBatch",
        "executeBatch",
      )
      assertThat(result).isSameInstanceAs(flushed)
    }

    @Test
    fun `input of two batches and a remainder flushes three times and combines results in order`() {
      stubAddBatch()
      stubFlushes(intArrayOf(10, 11), intArrayOf(20, 21), intArrayOf(30))

      val result = executeBatch(listOf(1, 2, 3, 4, 5), batchSize = 2)

      assertThat(events).containsExactly(
        "prepare", "iterate",
        "bind 1", "addBatch", "bind 2", "addBatch", "executeBatch",
        "bind 3", "addBatch", "bind 4", "addBatch", "executeBatch",
        "bind 5", "addBatch", "executeBatch",
      )
      assertThat(result.toList()).containsExactly(10, 11, 20, 21, 30)
    }

    @Test
    fun `batch size of zero flushes once after the last item`() {
      assertSingleFlushAtEnd(batchSize = 0)
    }

    @Test
    fun `negative batch size flushes once after the last item`() {
      assertSingleFlushAtEnd(batchSize = -1)
    }

    @Test
    fun `statement is closed and connection is released after completion`() {
      stubAddBatch()
      stubFlushes(intArrayOf(1))

      executeBatch(listOf(1), batchSize = 1)

      verify(preparedStatement).close()
      assertThat(withConnectionReleased).isTrue()
    }

    @Test
    fun `statement is closed and connection is released when executeBatch throws`() {
      val failure = SQLException("batch failed")
      stubAddBatch()
      whenever(preparedStatement.executeBatch()).thenThrow(failure)

      assertFailure { executeBatch(listOf(1), batchSize = 1) }.isEqualTo(failure)

      verify(preparedStatement).close()
      assertThat(withConnectionReleased).isTrue()
    }
  }

  /**
   * Batch execution with generated keys prepares the statement with column names and reads
   * [PreparedStatement.getGeneratedKeys] after every flush.
   */
  @Nested
  inner class ExecuteBatchReturning {
    private val sql = "INSERT INTO t (name) VALUES (?)"
    private val columnNames = arrayOf("id")

    @BeforeEach
    fun stubPrepare() {
      prepareStatement = {
        events.add("prepare")
        preparedStatement
      }
      whenever(connection.prepareStatement(eq(sql), eq(columnNames))).thenAnswer { prepareStatement() }
    }

    private fun generatedKeys(ids: List<Int>): ResultSet {
      val keys = mock<ResultSet>()
      var cursor = -1
      whenever(keys.next()).thenAnswer { ++cursor < ids.size }
      whenever(keys.getInt(1)).thenAnswer { ids[cursor] }
      doAnswer { events.add("close keys") }.whenever(keys).close()
      return keys
    }

    private fun stubFlushes(vararg keyBatches: List<Int>) {
      val remaining = ArrayDeque(keyBatches.toList())
      whenever(preparedStatement.executeBatch()).thenAnswer {
        events.add("executeBatch")
        intArrayOf(1)
      }
      whenever(preparedStatement.generatedKeys).thenAnswer {
        events.add("generatedKeys")
        generatedKeys(remaining.removeFirst())
      }
    }

    private fun executeBatchReturning(items: List<Int>, batchSize: Int): List<Int> = driver.executeBatchReturning(
      sql,
      columnNames,
      recordingItems(items),
      batchSize,
      rowReader = { getInt(1).also { events.add("read $it") } },
    ) { item -> events.add("bind $item") }

    private fun assertSingleFlushAtEnd(batchSize: Int) {
      stubAddBatch()
      stubFlushes(listOf(10, 11, 12))

      val result = executeBatchReturning(listOf(1, 2, 3), batchSize)

      assertThat(events).containsExactly(
        "prepare", "iterate",
        "bind 1", "addBatch", "bind 2", "addBatch", "bind 3", "addBatch",
        "executeBatch", "generatedKeys", "read 10", "read 11", "read 12", "close keys",
      )
      assertThat(result).containsExactly(10, 11, 12)
    }

    @Test
    fun `empty input prepares the statement, does not flush, and returns an empty list`() {
      val result = executeBatchReturning(emptyList(), batchSize = 3)

      assertThat(events).containsExactly("prepare", "iterate")
      verify(preparedStatement, never()).executeBatch()
      assertThat(result).isEmpty()
    }

    @Test
    fun `input equal to the batch size flushes once`() {
      stubAddBatch()
      stubFlushes(listOf(10, 11, 12))

      val result = executeBatchReturning(listOf(1, 2, 3), batchSize = 3)

      assertThat(events).containsExactly(
        "prepare", "iterate",
        "bind 1", "addBatch", "bind 2", "addBatch", "bind 3", "addBatch",
        "executeBatch", "generatedKeys", "read 10", "read 11", "read 12", "close keys",
      )
      assertThat(result).containsExactly(10, 11, 12)
    }

    @Test
    fun `input of two batches and a remainder reads generated keys after each flush in order`() {
      stubAddBatch()
      stubFlushes(listOf(10, 11), listOf(20, 21), listOf(30))

      val result = executeBatchReturning(listOf(1, 2, 3, 4, 5), batchSize = 2)

      assertThat(events).containsExactly(
        "prepare", "iterate",
        "bind 1", "addBatch", "bind 2", "addBatch",
        "executeBatch", "generatedKeys", "read 10", "read 11", "close keys",
        "bind 3", "addBatch", "bind 4", "addBatch",
        "executeBatch", "generatedKeys", "read 20", "read 21", "close keys",
        "bind 5", "addBatch",
        "executeBatch", "generatedKeys", "read 30", "close keys",
      )
      assertThat(result).containsExactly(10, 11, 20, 21, 30)
    }

    @Test
    fun `batch size of zero flushes once after the last item`() {
      assertSingleFlushAtEnd(batchSize = 0)
    }

    @Test
    fun `negative batch size flushes once after the last item`() {
      assertSingleFlushAtEnd(batchSize = -1)
    }

    @Test
    fun `statement is closed and connection is released after completion`() {
      stubAddBatch()
      stubFlushes(listOf(10))

      executeBatchReturning(listOf(1), batchSize = 1)

      verify(preparedStatement).close()
      assertThat(withConnectionReleased).isTrue()
    }

    @Test
    fun `statement is closed and connection is released when executeBatch throws`() {
      val failure = SQLException("batch failed")
      stubAddBatch()
      whenever(preparedStatement.executeBatch()).thenThrow(failure)

      assertFailure { executeBatchReturning(listOf(1), batchSize = 1) }.isEqualTo(failure)

      verify(preparedStatement).close()
      assertThat(withConnectionReleased).isTrue()
    }
  }

  /** Verifies the convenience [NormDriver] constructor that accepts a raw [DataSource]. */
  @Nested
  inner class DataSourceConstructor {
    @Mock
    lateinit var dataSource: DataSource

    @BeforeEach
    fun stubPrepare() = stubPrepareStatement()

    @Test
    fun `produces working driver`() {
      whenever(dataSource.connection).thenReturn(connection)
      whenever(preparedStatement.executeQuery()).thenReturn(resultSet)
      whenever(resultSet.next()).thenReturn(true, false)
      whenever(resultSet.getString(1)).thenReturn("Alice")

      val dataSourceDriver = NormDriver(dataSource)
      val result = dataSourceDriver.queryOne("SELECT name FROM users", { it.getString(1) })

      assertThat(result).isEqualTo("Alice")
    }
  }
}
