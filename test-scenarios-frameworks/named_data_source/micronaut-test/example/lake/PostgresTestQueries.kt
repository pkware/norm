package example.lake

import io.micronaut.context.`annotation`.Requires
import jakarta.inject.Singleton
import java.sql.ResultSet
import java.sql.SQLException
import javax.sql.DataSource
import kotlin.Any
import kotlin.Long
import kotlin.jvm.Throws
import norm.NormDriver

@Singleton
@Requires(missingBeans = [TestQueries::class])
@Requires(beans = [DataSource::class])
public class PostgresTestQueries(
  connectionProvider: MicronautConnectionProvider,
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
