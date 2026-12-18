package packages.placeholder

import norm.BorrowedConnection
import norm.ConnectionProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Fallback
import org.springframework.jdbc.datasource.DataSourceUtils
import org.springframework.stereotype.Component
import java.sql.Connection
import javax.sql.DataSource

@Component("packages.placeholder.SpringConnectionProvider")
@Fallback
public class SpringConnectionProvider(@Qualifier(DATA_SOURCE_NAME_PLACEHOLDER) private val dataSource: DataSource) :
  ConnectionProvider {
  override fun <R> withConnection(block: (Connection) -> R): R {
    val connection = DataSourceUtils.getConnection(dataSource)
    try {
      return block(connection)
    } finally {
      DataSourceUtils.releaseConnection(connection, dataSource)
    }
  }

  override fun borrowConnection(): BorrowedConnection {
    val connection = DataSourceUtils.getConnection(dataSource)
    return BorrowedConnection(connection) { DataSourceUtils.releaseConnection(connection, dataSource) }
  }
}
