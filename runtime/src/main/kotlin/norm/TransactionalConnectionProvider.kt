package norm

import java.sql.Connection
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.jvm.Throws

/**
 * A [ConnectionProvider] that supports [Transactable] transaction management.
 *
 * Routes [withConnection] to the active transaction's connection when a transaction is running on
 * the current thread, so all queries share one connection and participate in the same JDBC
 * transaction.
 *
 * For framework-managed transactions, use the framework's `ConnectionProvider` and `@Transactional`.
 *
 * @property dataSource The data source from which to acquire connections.
 */
public class TransactionalConnectionProvider(private val dataSource: DataSource) :
  ConnectionProvider,
  Transactable {

  private val activeTransaction: ThreadLocal<Transaction> = ThreadLocal()

  /**
   * Returns a connection for use within [block].
   *
   * If a transaction is active on the current thread, the transaction's connection is passed to
   * [block] so that the operation participates in the ongoing transaction. Otherwise, a new
   * connection is acquired from the [DataSource], used for [block], and then closed.
   *
   * @param block The operation to run with the connection.
   * @return The result produced by [block].
   */
  override fun <R> withConnection(block: (Connection) -> R): R {
    val tx = activeTransaction.get()
    return if (tx != null) {
      block(tx.connection)
    } else {
      dataSource.connection.use(block)
    }
  }

  /**
   * Returns a [BorrowedConnection] for extended-lifecycle use (e.g., lazy streaming).
   *
   * Inside a transaction, returns the transaction's connection with a no-op release — do not
   * close it directly. Outside a transaction, acquires a new connection from the [DataSource].
   */
  override fun borrowConnection(): BorrowedConnection {
    val tx = activeTransaction.get()
    if (tx != null) {
      // Return the transaction's connection with a no-op release. The transaction owns the
      // connection lifecycle. Callers must not call connection.close() directly on a borrowed
      // connection inside a transaction — doing so would close the transaction's connection and
      // corrupt all subsequent operations in that transaction.
      return BorrowedConnection(tx.connection) {}
    }
    val connection = dataSource.connection
    return BorrowedConnection(connection, connection::close)
  }

  @Throws(SQLException::class, IllegalStateException::class)
  override fun transaction(readOnly: Boolean, body: TransactionScope.() -> Unit) {
    try {
      transactionWithResult(readOnly, body)
    } catch (_: RollbackException) {
      // Explicit rollback already happened inside transactionWithResult; a void transaction has
      // nothing to return, so the signal ends here.
    }
  }

  @Throws(SQLException::class, IllegalStateException::class, RollbackException::class)
  override fun <R> transactionWithResult(readOnly: Boolean, body: TransactionScope.() -> R): R {
    val parent = activeTransaction.get()
    return if (parent != null) {
      executeNested(parent, readOnly, body)
    } else {
      executeOutermost(readOnly, body)
    }
  }

  private fun <R> executeOutermost(readOnly: Boolean, body: TransactionScope.() -> R): R {
    val connection = dataSource.connection
    val outcome = runCatching {
      val tx = beginOutermost(connection, readOnly)
      val result = try {
        TransactionScopeImpl().body()
      } catch (expected: Throwable) {
        throw rollBackAfter(expected, connection)
      }
      commitOrRollback(tx, connection)
      result
    }
    val failure = cleanupOutermost(connection, outcome.exceptionOrNull())
    if (failure != null) throw failure
    return outcome.getOrThrow()
  }

  private fun beginOutermost(connection: Connection, readOnly: Boolean): Transaction {
    connection.autoCommit = false
    connection.isReadOnly = readOnly
    val tx = Transaction(
      connection = connection,
      readOnly = readOnly,
    )
    activeTransaction.set(tx)
    return tx
  }

  private fun commitOrRollback(tx: Transaction, connection: Connection) {
    if (tx.poisoned) {
      connection.rollback()
    } else {
      connection.commit()
    }
  }

  /**
   * Returns the throwable the caller receives: [thrown] with a rollback failure suppressed onto it, or the rollback
   * failure itself when [thrown] is the [RollbackException] signal.
   */
  private fun rollBackAfter(thrown: Throwable, connection: Connection): Throwable {
    val primary = thrown.takeUnless { it is RollbackException }
    return primary.thenAttempt { connection.rollback() } ?: thrown
  }

  /**
   * Returns the throwable the caller receives, or `null` when there is none. The first failure among [failure] and the
   * cleanup steps is returned, with later failures added to its suppressed list. The [RollbackException] signal is
   * returned only when no step fails.
   */
  private fun cleanupOutermost(connection: Connection, failure: Throwable?): Throwable? {
    activeTransaction.remove()
    val primary = failure.takeUnless { it is RollbackException }
    // Order is significant: both isReadOnly and autoCommit must be reset before close()
    // because pooled connections may not reset them on return to the pool.
    return primary
      .thenAttempt { connection.isReadOnly = false }
      .thenAttempt { connection.autoCommit = true }
      .thenAttempt { connection.close() } ?: failure
  }

  private inline fun Throwable?.thenAttempt(step: () -> Unit): Throwable? {
    if (this != null) {
      suppressFailuresOf(step)
      return this
    }
    return try {
      step()
      null
    } catch (cause: Throwable) {
      cause
    }
  }

  private fun <R> executeNested(parent: Transaction, readOnly: Boolean, body: TransactionScope.() -> R): R {
    val tx = beginNested(parent, readOnly)
    try {
      val connection = tx.connection
      val savepoint = connection.setSavepoint()
      val scope = TransactionScopeImpl()
      val result: R
      try {
        result = scope.body()
      } catch (_: RollbackException) {
        // Explicit rollback: roll back this savepoint without poisoning the enclosing transaction.
        connection.rollback(savepoint)
        throw RollbackException()
      } catch (expected: Throwable) {
        parent.poisoned = true
        expected.suppressFailuresOf { connection.rollback(savepoint) }
        throw expected
      }
      if (tx.poisoned) {
        connection.rollback(savepoint)
        parent.poisoned = true
      } else {
        connection.releaseSavepoint(savepoint)
      }
      return result
    } finally {
      activeTransaction.set(parent)
    }
  }

  private fun beginNested(parent: Transaction, readOnly: Boolean): Transaction {
    check(!parent.readOnly || readOnly) {
      "Cannot open a read-write transaction nested inside a read-only transaction"
    }
    val tx = Transaction(
      connection = parent.connection,
      readOnly = readOnly,
    )
    activeTransaction.set(tx)
    return tx
  }

  private class TransactionScopeImpl : TransactionScope {
    override fun rollback(): Nothing = throw RollbackException()
  }
}
