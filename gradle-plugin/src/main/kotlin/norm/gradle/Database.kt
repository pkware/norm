package norm.gradle

import norm.generator.Framework
import norm.generator.TypeMapping
import org.gradle.api.Action
import org.gradle.api.Named
import org.gradle.api.NamedDomainObjectContainer
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.SetProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.Optional
import javax.inject.Inject

/**
 * Database for which to generate source code.
 */
public abstract class Database(private val name: String) : Named {

  /**
   * Paths to files or directories containing the SQL schema.
   *
   * When an entry points to a directory, all `*.sql` files directly inside it are included
   * (non-recursive). Across every declared entry, files are ordered the way Flyway would apply
   * migrations merged from multiple `locations`: files matching the Flyway versioned migration
   * convention (`V<version>__<description>.sql`) are sorted into one global sequence by ascending
   * numeric version, regardless of which entry they came from. Flyway repeatable migrations
   * (`R__<description>.sql`) are always applied last, sorted lexically among themselves, after
   * every versioned migration in every entry. Flyway undo migrations
   * (`U<version>__<description>.sql`) are skipped entirely, matching Flyway's own behavior during
   * `migrate`. The `V`/`U`/`R` prefixes and the `__` separator are Flyway's defaults; a project
   * that has reconfigured them in Flyway will not get matching behavior here.
   *
   * A file that is not itself a versioned migration keeps its position: the position it has in a
   * plain lexicographic sort within its own directory, at the point that directory occupies among
   * the entries declared here. It is not moved earlier. Limitation: within a single
   * directory, that means a plain file only runs before the versioned migrations in it if its name
   * sorts before `V` (e.g. `Base.sql`, `A.sql`, `00_setup.sql`) — a lowercase name such as
   * `base.sql` sorts after every `V...` file in that same directory and is therefore applied
   * after all of them, which can break a migration that depends on it. To guarantee that shared
   * setup runs before a directory of migrations regardless of its filename, declare it as its own,
   * earlier entry in [schemas]. Entries are always applied in the order declared here.
   *
   * Relative paths are resolved against the project directory.
   */
  @get:Input
  public abstract val schemas: ListProperty<String>

  /**
   * Paths to files or directories containing the queries for which to generate code.
   *
   * When a path points to a directory, all `*.sql` files directly inside it are included
   * (non-recursive). Files are parsed in lexicographic order by absolute path.
   *
   * Relative paths are resolved against the project directory.
   */
  @get:Input
  public abstract val queries: ListProperty<String>

  /**
   * Name of the package in which code should be generated.
   */
  @get:Input
  public abstract val packageName: Property<String>

  /**
   * PostgreSQL version to use for the database container.
   *
   * Defaults to `"18-alpine"`.
   *
   * Example values: `"17", "16.2"`.
   * The value is used as the Docker image tag for `postgres:<version>`.
   */
  @get:Input
  public abstract val postgresVersion: Property<String>

  /**
   * Frameworks for which to generate DI annotations and connection providers.
   *
   * When specified, Norm generates:
   * - **DI registration:** `PostgresQueries` is annotated with `@Singleton` (Micronaut) or `@Component` (Spring),
   *   so it auto-registers in the DI container.
   * - **ConnectionProvider:** A framework-specific `ConnectionProvider` implementation is generated
   *   (`MicronautConnectionProvider` or `SpringConnectionProvider`) that bridges the framework's connection
   *   management to Norm, enabling `@Transactional` support.
   * - **Override escape hatch (Micronaut):** Generated beans use `@Requires(missingBeans = [...])`,
   *   so providing your own `Queries` or `ConnectionProvider` bean disables the generated one.
   *
   * When empty (the default), no DI annotations or connection providers are generated.
   */
  @get:Input
  public abstract val frameworks: SetProperty<Framework>

  /**
   * Name of the data source that this database's generated beans bind to, such as `lake` for Micronaut's
   * `datasources.lake` or for a Spring `DataSource` bean qualified as `lake`.
   *
   * Requires [frameworks] to hold exactly one framework. The generated connection provider then uses that data source,
   * and the generated `PostgresQueries` and source set queries inject that provider. Unqualified injection keeps
   * resolving to the provider of a database without a name, so both databases run in one application. Spring
   * components are named after their fully qualified class names to keep the bean names of the two databases apart.
   *
   * When absent (the default), the generated beans use the unqualified `DataSource`.
   */
  @get:Input
  @get:Optional
  public abstract val dataSourceName: Property<String>

  /**
   * Whether to generate CRUD methods (insert, find, exists, count, delete) for each table.
   *
   * When `true`, Norm synthesizes repository-style methods for every non-view table in the schema.
   * If a user-written query has the same name as a synthesized one, the user query takes priority.
   *
   * Defaults to `true`.
   */
  @get:Input
  public abstract val generateCrud: Property<Boolean>

  /**
   * User-configured type mappings that override Norm's default type resolution.
   *
   * Type-level overrides apply to all columns of that Postgres type and suppress auto-generation
   * of the matching enum or domain adapter. Column-level overrides apply to a single column and
   * leave auto-generation in place, because other columns of the same type may still need it.
   *
   * Use the [typeMappings] builder for a concise DSL:
   * ```kotlin
   * typeMappings {
   *   type("jsonb") mapTo "com.example.JsonData" using "com.example.JsonDataAdapter"
   *   column("users", "metadata") mapTo "com.example.Metadata" using "com.example.MetadataAdapter"
   * }
   * ```
   */
  @get:Input
  public abstract val typeMappings: ListProperty<TypeMapping>

  @get:Inject
  protected abstract val objects: ObjectFactory

  @Transient
  private val sourceSetContainer: NamedDomainObjectContainer<DatabaseSourceSet> =
    objects.domainObjectContainer(DatabaseSourceSet::class.java)

  /**
   * Source sets whose own queries generate code compiled only by the Kotlin source set of the same name.
   *
   * Excluded from the configuration cache, since the actions registered on it reference the Kotlin source sets.
   */
  @get:Internal
  public val sourceSets: NamedDomainObjectContainer<DatabaseSourceSet>
    get() = sourceSetContainer

  /**
   * Configures user-defined type mappings via DSL.
   *
   * @see typeMappings
   */
  public fun typeMappings(action: TypeMappingDsl.() -> Unit) {
    val dsl = TypeMappingDsl()
    action(dsl)
    typeMappings.addAll(dsl.build())
  }

  /**
   * Configures [sourceSets], so a build script can write `sourceSets { register("test") { ... } }`.
   */
  public fun sourceSets(action: Action<in NamedDomainObjectContainer<DatabaseSourceSet>>) {
    action.execute(sourceSets)
  }

  /**
   * Configures the queries of the `test` source set, registering it in [sourceSets] on the first call.
   *
   * Equivalent to `sourceSets { register("test") { ... } }`, and may be called more than once.
   */
  public fun test(action: Action<DatabaseSourceSet>) {
    if ("test" in sourceSets.names) sourceSets.named("test", action) else sourceSets.register("test", action)
  }

  /**
   * Returns the name of this database configuration.
   */
  @Input
  override fun getName(): String = name
}
