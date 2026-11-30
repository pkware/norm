package norm

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsAll
import assertk.assertions.containsExactly
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isSameInstanceAs
import assertk.assertions.isTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.containers.wait.strategy.Wait
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException
import java.sql.Savepoint
import java.util.concurrent.ConcurrentHashMap
import javax.sql.DataSource

@Testcontainers
@Execution(ExecutionMode.SAME_THREAD)
class TransactionalConnectionProviderTest {

  private lateinit var provider: TransactionalConnectionProvider
  private lateinit var dataSource: DataSource

  @BeforeEach
  fun setup() {
    val connection = DriverManager.getConnection(
      postgres.jdbcUrl,
      postgres.username,
      postgres.password,
    )
    connection.createStatement().use { stmt ->
      stmt.execute("DROP TABLE IF EXISTS test_data CASCADE")
      stmt.execute("CREATE TABLE test_data (id SERIAL PRIMARY KEY, value TEXT NOT NULL)")
    }
    connection.close()

    dataSource = SimpleDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
    provider = TransactionalConnectionProvider(dataSource)
  }

  @Nested
  inner class BasicTransaction {

    @Test
    fun `successful transaction commits data`() {
      provider.transaction(readOnly = false) {
        provider.withConnection { conn ->
          conn.prepareStatement("INSERT INTO test_data (value) VALUES (?)").use { stmt ->
            stmt.setString(1, "committed")
            stmt.executeUpdate()
          }
        }
      }

      val count = provider.withConnection { conn ->
        conn.createStatement().use { stmt ->
          stmt.executeQuery("SELECT COUNT(*) FROM test_data").use { rs ->
            rs.next()
            rs.getInt(1)
          }
        }
      }
      assertThat(count).isEqualTo(1)
    }

    @Test
    fun `exception triggers rollback — data not persisted`() {
      class TestException : RuntimeException()

      assertThrows<TestException> {
        provider.transaction(readOnly = false) {
          provider.withConnection { conn ->
            conn.prepareStatement("INSERT INTO test_data (value) VALUES (?)").use { stmt ->
              stmt.setString(1, "should-not-persist")
              stmt.executeUpdate()
            }
          }
          throw TestException()
        }
      }

      val count = countRows()
      assertThat(count).isEqualTo(0)
    }

    @Test
    fun `explicit rollback — data not persisted`() {
      provider.transaction(readOnly = false) {
        provider.withConnection { conn ->
          conn.prepareStatement("INSERT INTO test_data (value) VALUES (?)").use { stmt ->
            stmt.setString(1, "should-not-persist")
            stmt.executeUpdate()
          }
        }
        rollback()
      }

      val count = countRows()
      assertThat(count).isEqualTo(0)
    }

    @Test
    fun `outermost explicit rollback — connection rolled back once, autoCommit restored, and closed`() {
      val recordingDataSource = RecordingDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
      val recordingProvider = TransactionalConnectionProvider(recordingDataSource)

      recordingProvider.transaction(readOnly = false) {
        recordingProvider.withConnection { conn ->
          conn.prepareStatement("INSERT INTO test_data (value) VALUES (?)").use { stmt ->
            stmt.setString(1, "should-not-persist")
            stmt.executeUpdate()
          }
        }
        rollback()
      }

      assertThat(recordingDataSource.connections.size).isEqualTo(1)
      val connection = recordingDataSource.connections.single()
      assertThat(connection.rollbackCount).isEqualTo(1)
      assertThat(connection.lastAutoCommit).isEqualTo(true)
      assertThat(connection.closed).isTrue()
    }
  }

  @Nested
  inner class NestedTransactions {

    @Test
    fun `inner success + outer success = both committed`() {
      provider.transaction(readOnly = false) {
        insertRow("outer")
        provider.transaction(readOnly = false) {
          insertRow("inner")
        }
      }

      assertThat(countRows()).isEqualTo(2)
    }

    @Test
    fun `inner explicit rollback + outer success = only inner rolled back`() {
      provider.transaction(readOnly = false) {
        insertRow("outer")
        provider.transaction(readOnly = false) {
          insertRow("inner-rolled-back")
          rollback()
        }
      }

      assertThat(countRows()).isEqualTo(1)
      val value = provider.withConnection { conn ->
        conn.createStatement().use { stmt ->
          stmt.executeQuery("SELECT value FROM test_data").use { rs ->
            rs.next()
            rs.getString(1)
          }
        }
      }
      assertThat(value).isEqualTo("outer")
    }

    @Test
    fun `inner exception poisons outer — all rolled back`() {
      class InnerFailure : RuntimeException()

      provider.transaction(readOnly = false) {
        insertRow("outer")
        try {
          provider.transaction(readOnly = false) {
            insertRow("inner")
            throw InnerFailure()
          }
        } catch (_: InnerFailure) {
          // outer catches and continues — but transaction is poisoned
        }
      }

      assertThat(countRows()).isEqualTo(0)
    }

    @Test
    fun `exception two levels down poisons every enclosing transaction — all rolled back`() {
      class InnerFailure : RuntimeException()

      provider.transaction(readOnly = false) {
        insertRow("outer")
        provider.transaction(readOnly = false) {
          insertRow("middle")
          try {
            provider.transaction(readOnly = false) {
              insertRow("inner")
              throw InnerFailure()
            }
          } catch (_: InnerFailure) {
            // Swallowed so the middle transaction completes normally while poisoned.
          }
          insertRow("middle-after")
        }
      }

      assertThat(countRows()).isEqualTo(0)
    }

    @Test
    fun `explicit rollback in a poisoned middle transaction leaves outer unpoisoned`() {
      class InnerFailure : RuntimeException()

      provider.transaction(readOnly = false) {
        insertRow("outer")
        provider.transaction(readOnly = false) {
          insertRow("middle")
          try {
            provider.transaction(readOnly = false) {
              insertRow("inner")
              throw InnerFailure()
            }
          } catch (_: InnerFailure) {
            // Swallowed so the middle transaction reaches its explicit rollback.
          }
          rollback()
        }
      }

      assertThat(countRows()).isEqualTo(1)
      val value = provider.withConnection { conn ->
        conn.createStatement().use { stmt ->
          stmt.executeQuery("SELECT value FROM test_data").use { rs ->
            rs.next()
            rs.getString(1)
          }
        }
      }
      assertThat(value).isEqualTo("outer")
    }
  }

  @Nested
  inner class ReadOnly {

    @Test
    fun `readOnly=true prevents writes`() {
      assertThrows<java.sql.SQLException> {
        provider.transaction(readOnly = true) {
          insertRow("should-fail")
        }
      }
    }

    @Test
    fun `transaction without readOnly argument is read-only`() {
      assertThrows<SQLException> {
        provider.transaction {
          insertRow("should-fail")
        }
      }
    }

    @Test
    fun `transaction without readOnly argument is read-only through Transactable`() {
      val transactable: Transactable = provider
      assertThrows<SQLException> {
        transactable.transaction {
          insertRow("should-fail")
        }
      }
    }

    @Test
    fun `readOnly=false allows writes`() {
      provider.transaction(readOnly = false) {
        insertRow("allowed")
      }
      assertThat(countRows()).isEqualTo(1)
    }

    @Test
    fun `read-only outer with read-write inner throws IllegalStateException`() {
      val exception = assertThrows<IllegalStateException> {
        provider.transaction(readOnly = true) {
          provider.transaction(readOnly = false) {
            // should not reach here
          }
        }
      }
      assertThat(exception.message).isNotNull().contains("read-only")
    }

    @Test
    fun `read-write outer with read-only inner is allowed`() {
      provider.transaction(readOnly = false) {
        insertRow("outer-write")
        provider.transaction(readOnly = true) {
          // read-only intent marker — Postgres doesn't enforce per-savepoint
          val count = countRows()
          assertThat(count).isEqualTo(1)
        }
      }
    }
  }

  @Nested
  inner class DeclaredExceptions {

    @Test
    fun `transaction declares SQLException and IllegalStateException`() {
      val method = TransactionalConnectionProvider::class.java
        .getMethod("transaction", Boolean::class.javaPrimitiveType, Function1::class.java)

      assertThat(
        method.exceptionTypes.toList(),
      ).containsAll(SQLException::class.java, IllegalStateException::class.java)
    }

    @Test
    fun `transactionWithResult declares SQLException and IllegalStateException`() {
      val method = TransactionalConnectionProvider::class.java
        .getMethod("transactionWithResult", Boolean::class.javaPrimitiveType, Function1::class.java)

      assertThat(
        method.exceptionTypes.toList(),
      ).containsAll(SQLException::class.java, IllegalStateException::class.java)
    }
  }

  @Nested
  inner class TransactionWithResult {

    @Test
    fun `returns value on success`() {
      val result = provider.transactionWithResult {
        provider.withConnection { conn ->
          conn.createStatement().use { stmt ->
            stmt.executeQuery("SELECT 42").use { rs ->
              rs.next()
              rs.getInt(1)
            }
          }
        }
      }
      assertThat(result).isEqualTo(42)
    }

    @Test
    fun `rolls back on exception`() {
      class TestException : RuntimeException()

      assertThrows<TestException> {
        provider.transactionWithResult(readOnly = false) {
          insertRow("should-not-persist")
          throw TestException()
        }
      }
      assertThat(countRows()).isEqualTo(0)
    }

    @Test
    fun `explicit rollback — data not persisted, RollbackException thrown`() {
      assertThrows<RollbackException> {
        provider.transactionWithResult(readOnly = false) {
          insertRow("should-not-persist")
          rollback()
        }
      }
      assertThat(countRows()).isEqualTo(0)
    }

    @Test
    fun `nested explicit rollback does not poison outer`() {
      provider.transaction(readOnly = false) {
        insertRow("outer")
        runCatching {
          provider.transactionWithResult(readOnly = false) {
            insertRow("inner-rolled-back")
            rollback()
          }
        }
      }
      // outer committed, inner rolled back via savepoint
      assertThat(countRows()).isEqualTo(1)
    }
  }

  @Nested
  inner class OutermostCleanupFailures {

    private val recordingDataSource = RecordingDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
    private val recordingProvider = TransactionalConnectionProvider(recordingDataSource)
    private val bodyFailure = IllegalArgumentException("body failed")
    private val beginCalls = listOf("setAutoCommit(false)", "setReadOnly(true)")
    private val resetCalls = listOf("setReadOnly(false)", "setAutoCommit(true)", "close")

    private fun thrownBy(block: () -> Any?): Throwable = assertThrows<Throwable> { block() }

    private fun assertClosedAfter(vararg expectedCalls: String) {
      val connection = recordingDataSource.connections.single()
      assertThat(connection.calls).isEqualTo(beginCalls + expectedCalls)
      assertThat(connection.closed).isTrue()
    }

    @Test
    fun `body failure with rollback failing — body failure thrown with rollback failure suppressed`() {
      val rollbackFailure = recordingDataSource.failOn("rollback")

      val thrown = thrownBy { recordingProvider.transaction { throw bodyFailure } }

      assertThat(thrown).isSameInstanceAs(bodyFailure)
      assertThat(thrown.suppressed.toList()).containsExactly(rollbackFailure)
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `body failure with setReadOnly failing — body failure thrown with reset failure suppressed`() {
      val resetFailure = recordingDataSource.failOn("setReadOnly(false)")

      val thrown = thrownBy { recordingProvider.transaction { throw bodyFailure } }

      assertThat(thrown).isSameInstanceAs(bodyFailure)
      assertThat(thrown.suppressed.toList()).containsExactly(resetFailure)
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `body failure with setAutoCommit failing — body failure thrown with reset failure suppressed`() {
      val resetFailure = recordingDataSource.failOn("setAutoCommit(true)")

      val thrown = thrownBy { recordingProvider.transaction { throw bodyFailure } }

      assertThat(thrown).isSameInstanceAs(bodyFailure)
      assertThat(thrown.suppressed.toList()).containsExactly(resetFailure)
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `body failure with close failing — body failure thrown with close failure suppressed`() {
      val closeFailure = recordingDataSource.failOn("close")

      val thrown = thrownBy { recordingProvider.transaction { throw bodyFailure } }

      assertThat(thrown).isSameInstanceAs(bodyFailure)
      assertThat(thrown.suppressed.toList()).containsExactly(closeFailure)
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `body failure with every step failing — body failure thrown with all failures suppressed in step order`() {
      val failures = listOf("rollback", "setReadOnly(false)", "setAutoCommit(true)", "close")
        .map { recordingDataSource.failOn(it) }

      val thrown = thrownBy { recordingProvider.transactionWithResult { throw bodyFailure } }

      assertThat(thrown).isSameInstanceAs(bodyFailure)
      assertThat(thrown.suppressed.toList()).containsExactly(*failures.toTypedArray())
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `body failure with no cleanup failure — nothing suppressed`() {
      val thrown = thrownBy { recordingProvider.transaction { throw bodyFailure } }

      assertThat(thrown).isSameInstanceAs(bodyFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `normal return with setReadOnly failing — reset failure thrown and connection closed`() {
      val resetFailure = recordingDataSource.failOn("setReadOnly(false)")

      val thrown = thrownBy { recordingProvider.transactionWithResult { 42 } }

      assertThat(thrown).isSameInstanceAs(resetFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("commit", *resetCalls.toTypedArray())
    }

    @Test
    fun `normal return with setAutoCommit failing — reset failure thrown and connection closed`() {
      val resetFailure = recordingDataSource.failOn("setAutoCommit(true)")

      val thrown = thrownBy { recordingProvider.transaction { } }

      assertThat(thrown).isSameInstanceAs(resetFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("commit", *resetCalls.toTypedArray())
    }

    @Test
    fun `normal return with later steps failing — first failure thrown with later failures suppressed`() {
      val readOnlyFailure = recordingDataSource.failOn("setReadOnly(false)")
      val autoCommitFailure = recordingDataSource.failOn("setAutoCommit(true)")
      val closeFailure = recordingDataSource.failOn("close")

      val thrown = thrownBy { recordingProvider.transaction { } }

      assertThat(thrown).isSameInstanceAs(readOnlyFailure)
      assertThat(thrown.suppressed.toList()).containsExactly(autoCommitFailure, closeFailure)
      assertClosedAfter("commit", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback without failures — transaction returns normally`() {
      recordingProvider.transaction { rollback() }

      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback without failures — transactionWithResult throws RollbackException`() {
      val thrown = thrownBy { recordingProvider.transactionWithResult { rollback() } }

      assertThat(thrown).isInstanceOf<RollbackException>()
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback with rollback failing — transaction throws the rollback failure`() {
      val rollbackFailure = recordingDataSource.failOn("rollback")

      val thrown = thrownBy { recordingProvider.transaction { rollback() } }

      assertThat(thrown).isSameInstanceAs(rollbackFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback with rollback failing — transactionWithResult throws the rollback failure`() {
      val rollbackFailure = recordingDataSource.failOn("rollback")

      val thrown = thrownBy { recordingProvider.transactionWithResult { rollback() } }

      assertThat(thrown).isSameInstanceAs(rollbackFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback with a reset step failing — transaction throws the reset failure`() {
      val resetFailure = recordingDataSource.failOn("setAutoCommit(true)")

      val thrown = thrownBy { recordingProvider.transaction { rollback() } }

      assertThat(thrown).isSameInstanceAs(resetFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback with a reset step failing — transactionWithResult throws the reset failure`() {
      val resetFailure = recordingDataSource.failOn("setAutoCommit(true)")

      val thrown = thrownBy { recordingProvider.transactionWithResult { rollback() } }

      assertThat(thrown).isSameInstanceAs(resetFailure)
      assertThat(thrown.suppressed.toList()).isEmpty()
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback with every step failing — transaction throws first failure, rest suppressed`() {
      val failures = listOf("rollback", "setReadOnly(false)", "setAutoCommit(true)", "close")
        .map { recordingDataSource.failOn(it) }

      val thrown = thrownBy { recordingProvider.transaction { rollback() } }

      assertThat(thrown).isSameInstanceAs(failures.first())
      assertThat(thrown.suppressed.toList()).containsExactly(*failures.drop(1).toTypedArray())
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }

    @Test
    fun `explicit rollback with every step failing — transactionWithResult throws first failure, rest suppressed`() {
      val failures = listOf("rollback", "setReadOnly(false)", "setAutoCommit(true)", "close")
        .map { recordingDataSource.failOn(it) }

      val thrown = thrownBy { recordingProvider.transactionWithResult { rollback() } }

      assertThat(thrown).isSameInstanceAs(failures.first())
      assertThat(thrown.suppressed.toList()).containsExactly(*failures.drop(1).toTypedArray())
      assertClosedAfter("rollback", *resetCalls.toTypedArray())
    }
  }

  @Nested
  inner class NestedRollbackFailure {

    @Test
    fun `savepoint rollback failing — body failure thrown with rollback failure suppressed and outer rolled back`() {
      val recordingDataSource = RecordingDataSource(postgres.jdbcUrl, postgres.username, postgres.password)
      val recordingProvider = TransactionalConnectionProvider(recordingDataSource)
      val bodyFailure = IllegalArgumentException("body failed")
      val savepointFailure = recordingDataSource.failOn("rollback(savepoint)")
      var nestedThrown: Throwable? = null

      recordingProvider.transaction(readOnly = false) {
        insertRow("outer", recordingProvider)
        try {
          recordingProvider.transaction(readOnly = false) {
            insertRow("inner", recordingProvider)
            throw bodyFailure
          }
        } catch (caught: IllegalArgumentException) {
          nestedThrown = caught
        }
      }

      assertThat(nestedThrown).isSameInstanceAs(bodyFailure)
      assertThat(bodyFailure.suppressed.toList()).containsExactly(savepointFailure)
      val calls = recordingDataSource.connections.single().calls
      assertThat(calls).contains("rollback")
      assertThat(calls).doesNotContain("commit")
      assertThat(countRows()).isEqualTo(0)
    }
  }

  @Nested
  inner class VirtualThreads {

    @Test
    fun `transactions work correctly on virtual threads`() {
      val results = ConcurrentHashMap<String, Int>()

      val threads = (1..10).map { i ->
        Thread.ofVirtual().start {
          provider.transaction(readOnly = false) {
            insertRow("vt-$i")
          }
          results["vt-$i"] = 1
        }
      }
      threads.forEach { it.join() }

      assertThat(results.size).isEqualTo(10)
      assertThat(countRows()).isEqualTo(10)
    }
  }

  private fun countRows(): Int = provider.withConnection { conn ->
    conn.createStatement().use { stmt ->
      stmt.executeQuery("SELECT COUNT(*) FROM test_data").use { rs ->
        rs.next()
        rs.getInt(1)
      }
    }
  }

  private fun insertRow(value: String, target: ConnectionProvider = provider) {
    target.withConnection { conn ->
      conn.prepareStatement("INSERT INTO test_data (value) VALUES (?)").use { stmt ->
        stmt.setString(1, value)
        stmt.executeUpdate()
      }
    }
  }

  companion object {
    @Container
    @JvmStatic
    val postgres: PostgreSQLContainer<*> = PostgreSQLContainer("postgres:18-alpine")
      .withDatabaseName("test")
      .withUsername("test")
      .withPassword("test")
      .waitingFor(Wait.forListeningPort())
  }

  /**
   * Minimal DataSource that creates new connections on each call.
   * Suitable for tests where real connection lifecycle matters (unlike
   * SingleConnectionDataSource in e2e-tests which wraps a single connection).
   */
  private class SimpleDataSource(private val url: String, private val username: String, private val password: String) :
    DataSource {
    override fun getConnection() = DriverManager.getConnection(url, username, password)
    override fun getConnection(username: String?, password: String?) =
      DriverManager.getConnection(url, username ?: this.username, password ?: this.password)
    override fun <T> unwrap(iface: Class<T>?): T = throw UnsupportedOperationException()
    override fun isWrapperFor(iface: Class<*>?): Boolean = false
    override fun getLogWriter() = throw UnsupportedOperationException()
    override fun setLogWriter(out: java.io.PrintWriter?) = throw UnsupportedOperationException()
    override fun setLoginTimeout(seconds: Int) = throw UnsupportedOperationException()
    override fun getLoginTimeout(): Int = throw UnsupportedOperationException()
    override fun getParentLogger() = throw UnsupportedOperationException()
  }

  /**
   * A real JDBC connection that records its lifecycle calls so tests can assert on them without mocking.
   * A call listed in [failures] throws its mapped exception; every call except `close` throws before
   * reaching the underlying connection, and `close` always closes it first.
   *
   * @property calls the calls received so far, as `name(argument)` for the calls that take one.
   */
  private class RecordingConnection(
    private val delegate: Connection,
    private val failures: Map<String, SQLException>,
  ) : Connection by delegate {
    val calls: MutableList<String> = mutableListOf()
    var rollbackCount: Int = 0
      private set
    var lastAutoCommit: Boolean? = null
      private set
    var closed: Boolean = false
      private set

    private fun record(call: String) {
      calls.add(call)
      failures[call]?.let { throw it }
    }

    override fun rollback() {
      rollbackCount++
      record("rollback")
      delegate.rollback()
    }

    override fun rollback(savepoint: Savepoint) {
      record("rollback(savepoint)")
      delegate.rollback(savepoint)
    }

    override fun commit() {
      record("commit")
      delegate.commit()
    }

    override fun setReadOnly(readOnly: Boolean) {
      record("setReadOnly($readOnly)")
      delegate.setReadOnly(readOnly)
    }

    override fun setAutoCommit(autoCommit: Boolean) {
      lastAutoCommit = autoCommit
      record("setAutoCommit($autoCommit)")
      delegate.setAutoCommit(autoCommit)
    }

    override fun close() {
      closed = true
      calls.add("close")
      delegate.close()
      failures["close"]?.let { throw it }
    }

    override fun isClosed(): Boolean = closed
  }

  /**
   * A [DataSource] that hands out real [DriverManager] connections wrapped in [RecordingConnection],
   * keeping every connection it created so tests can assert on their recorded lifecycle.
   * [failOn] makes the named call fail on every connection it creates.
   */
  private class RecordingDataSource(
    private val url: String,
    private val username: String,
    private val password: String,
  ) : DataSource {
    val connections: MutableList<RecordingConnection> = mutableListOf()
    private val failures: MutableMap<String, SQLException> = mutableMapOf()

    fun failOn(call: String): SQLException = SQLException("$call failed").also { failures[call] = it }

    override fun getConnection(): Connection {
      val connection = RecordingConnection(DriverManager.getConnection(url, username, password), failures)
      connections.add(connection)
      return connection
    }

    override fun getConnection(username: String?, password: String?): Connection {
      val connection = RecordingConnection(
        DriverManager.getConnection(url, username ?: this.username, password ?: this.password),
        failures,
      )
      connections.add(connection)
      return connection
    }

    override fun <T> unwrap(iface: Class<T>?): T = throw UnsupportedOperationException()
    override fun isWrapperFor(iface: Class<*>?): Boolean = false
    override fun getLogWriter() = throw UnsupportedOperationException()
    override fun setLogWriter(out: java.io.PrintWriter?) = throw UnsupportedOperationException()
    override fun setLoginTimeout(seconds: Int) = throw UnsupportedOperationException()
    override fun getLoginTimeout(): Int = throw UnsupportedOperationException()
    override fun getParentLogger() = throw UnsupportedOperationException()
  }
}
