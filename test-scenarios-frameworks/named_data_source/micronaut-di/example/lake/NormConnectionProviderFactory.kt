package example.lake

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
  @Named("lake")
  @Secondary
  @Bean(typed = [TransactionalConnectionProvider::class])
  @Requires(beans = [DataSource::class])
  public fun connectionProvider(
    @Named("lake") dataSource: DataSource,
  ): TransactionalConnectionProvider = TransactionalConnectionProvider(dataSource)
}
