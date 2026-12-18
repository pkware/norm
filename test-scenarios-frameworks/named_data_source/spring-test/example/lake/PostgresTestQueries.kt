package example.lake

import java.sql.ResultSet
import java.sql.SQLException
import kotlin.Any
import kotlin.Long
import kotlin.jvm.Throws
import norm.NormDriver
import org.springframework.stereotype.Component

@Component("example.lake.PostgresTestQueries")
public class PostgresTestQueries(
  connectionProvider: SpringConnectionProvider,
) : TestQueries {
  private val driver: NormDriver = NormDriver(connectionProvider)

  @Throws(SQLException::class)
  override fun <T : Any> countReadings(mapper: (count: Long) -> T): T {
    val sql = "SELECT count(*) FROM reading"
    val rowReader: ResultSet.() -> T = {
      mapper(
        getLong(1),
      )
    }
    return driver.queryOne(sql, rowReader)
  }
}
