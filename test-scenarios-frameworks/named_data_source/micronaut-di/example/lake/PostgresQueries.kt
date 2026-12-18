package example.lake

import io.micronaut.context.`annotation`.Requires
import jakarta.inject.Named
import jakarta.inject.Singleton
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.Any
import kotlin.Boolean
import kotlin.IllegalStateException
import kotlin.Int
import kotlin.IntArray
import kotlin.String
import kotlin.Unit
import kotlin.collections.Iterable
import kotlin.jvm.Throws
import norm.ColumnAdapter
import norm.NormDriver
import norm.RollbackException
import norm.TransactionScope
import norm.TransactionalConnectionProvider

@Singleton
@Requires(missingBeans = [Queries::class])
@Requires(beans = [DataSource::class])
public class PostgresQueries(
  @Named("lake")
  private val connectionProvider: TransactionalConnectionProvider,
  private val moodAdapter: ColumnAdapter<Mood, String> = MoodAdapter(),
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
  override fun <T : Any> getReading(id: Int, mapper: (
    id: Int,
    `value`: String,
    mood: Mood?,
  ) -> T): T {
    val sql = "SELECT * FROM reading WHERE id = ?"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getInt(1),
        getString(2),
        getString(3)?.let { moodAdapter.decode(it) },
      )
    }
    return driver.queryOne(sql, rowReader) {
      setInt(1, id)
    }
  }

  @Throws(SQLException::class)
  override fun addReading(id: Int, `value`: String): Int {
    val sql = "INSERT INTO reading (id, value) VALUES (?, ?)"
    return driver.executeRows(sql) {
      setInt(1, id)
      setString(2, `value`)
    }
  }

  @Throws(SQLException::class)
  override fun <Input : Any> addReading(
    stream: Iterable<Input>,
    id: (Input) -> Int,
    `value`: (Input) -> String,
    batchSize: Int,
  ): IntArray {
    val sql = "INSERT INTO reading (id, value) VALUES (?, ?)"
    return driver.executeBatch(sql, stream, batchSize) { entry ->
      setInt(1, id(entry))
      setString(2, `value`(entry))
    }
  }
}
