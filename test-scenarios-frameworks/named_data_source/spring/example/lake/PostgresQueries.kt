package example.lake

import java.sql.ResultSet
import java.sql.SQLException
import kotlin.Any
import kotlin.Int
import kotlin.IntArray
import kotlin.String
import kotlin.collections.Iterable
import kotlin.jvm.Throws
import norm.ColumnAdapter
import norm.NormDriver
import org.springframework.stereotype.Component

@Component("example.lake.PostgresQueries")
public class PostgresQueries(
  connectionProvider: SpringConnectionProvider,
  private val moodAdapter: ColumnAdapter<Mood, String> = MoodAdapter(),
) : Queries {
  private val driver: NormDriver = NormDriver(connectionProvider)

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
