package packages.placeholder

import io.micronaut.context.annotation.Bean
import io.micronaut.context.annotation.Factory
import io.micronaut.context.annotation.Requires
import io.micronaut.context.annotation.Secondary
import jakarta.inject.Named
import jakarta.inject.Singleton
import norm.TransactionalConnectionProvider
import javax.sql.DataSource

@Factory
public class NormConnectionProviderFactory {
  @Singleton
  @Named(DATA_SOURCE_NAME_PLACEHOLDER)
  @Secondary
  @Bean(typed = [TransactionalConnectionProvider::class])
  @Requires(beans = [DataSource::class])
  public fun connectionProvider(
    @Named(DATA_SOURCE_NAME_PLACEHOLDER) dataSource: DataSource,
  ): TransactionalConnectionProvider = TransactionalConnectionProvider(dataSource)
}
