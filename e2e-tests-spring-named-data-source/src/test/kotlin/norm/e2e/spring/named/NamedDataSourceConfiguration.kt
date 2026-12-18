package norm.e2e.spring.named

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.ComponentScan
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.jdbc.datasource.DriverManagerDataSource
import javax.sql.DataSource

/**
 * Configures a primary data source for the unnamed Norm database and a data source qualified as `lake` for the
 * named one.
 *
 * Each data source points at its own Postgres container holding only its database's schema, so a query
 * fails when it reaches the other data source.
 */
@Configuration
@ComponentScan("example", "com.example")
class NamedDataSourceConfiguration {

  @Bean
  @Primary
  fun dataSource(): DataSource = containerDataSource("defaultdb", "comprehensive")

  @Bean
  @Qualifier("lake")
  fun lakeDataSource(): DataSource = containerDataSource("lakedb", "named_data_source")

  @Bean
  @Primary
  fun transactionManager(dataSource: DataSource): DataSourceTransactionManager =
    DataSourceTransactionManager(dataSource)

  @Bean
  fun lakeTransactionManager(@Qualifier("lake") dataSource: DataSource): DataSourceTransactionManager =
    DataSourceTransactionManager(dataSource)

  private fun containerDataSource(database: String, scenario: String): DataSource = DriverManagerDataSource(
    "jdbc:tc:postgresql:18-alpine:///$database?TC_INITSCRIPT=file:../test-scenarios-frameworks/$scenario/schema.sql",
    "test",
    "test",
  ).apply { setDriverClassName("org.testcontainers.jdbc.ContainerDatabaseDriver") }
}
