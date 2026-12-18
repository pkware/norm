# Gradle plugin

## Requirements

- **Docker** must be installed and running (Testcontainers is used to start a PostgreSQL instance)
- **JDK 25+** — the plugin's classes are compiled to Java 25 bytecode (class file major version 69), so an
  older JDK rejects them with `UnsupportedClassVersionError` when Gradle loads the plugin
- **Gradle 9.1** — the only supported version, verified by `GradleVersionCompatibilityTest` in
  `gradle-plugin/src/test`. Older versions are expected to fail with `Unsupported class file major version
  69`, because this module's classes are compiled to Java 25 bytecode and older Gradle releases cannot
  process class files that new.
- **A PostgreSQL-compatible JDBC driver** on the project's runtime classpath (e.g., `org.postgresql:postgresql` or the [AWS JDBC Driver for PostgreSQL](https://github.com/awslabs/aws-postgresql-jdbc))

## Development

### Generating Golden Files

Test scenarios in [test-scenarios](../test-scenarios) and [test-scenarios-frameworks](../test-scenarios-frameworks)
contain golden files (expected generator output).
To regenerate them after changing the generator:

```bash
# Generate all scenarios
./gradlew :gradle-plugin:generateGoldenFiles

# Generate a specific scenario
./gradlew :gradle-plugin:generateGoldenFiles -Pscenario=all_types
```

The task runs the generator and copies output to test-scenarios directories, regardless of
whether the generated code compiles. This allows iterative development. A scenario with a `test-queries.sql` also
gets the output of its `test` source set in `example-test`.

## Configuration

### Basic Configuration

```kotlin
norm {
  databases {
    register("example") {
      packageName.set("example")
      schemas.add("src/main/sql/schema.sql")
      queries.add("src/main/sql/queries.sql")
    }
  }
}
```

### Directory-based Configuration

When a path points to a directory, Norm includes all `*.sql` files directly inside it
(non-recursive). Across every declared `schemas` entry, files matching the Flyway versioned
migration convention (`V<version>__<description>.sql`) are sorted into one global sequence by
ascending numeric version, regardless of which entry (directory) they came from. Flyway repeatable
migrations (`R__<description>.sql`) are always applied last, sorted lexically among themselves,
after every versioned migration in every entry. Flyway undo migrations
(`U<version>__<description>.sql`) are skipped. This works well with migration tools like Flyway
where schemas are a folder of ordered migration files.

The `V`/`U`/`R` prefixes and the `__` separator are Flyway's *defaults*; Norm does not read a
Flyway configuration file, so a project that has reconfigured them in Flyway will not get matching
behavior here.

A file that is not itself a versioned migration keeps its position: the position it has in a plain
lexicographic sort within its own directory, at the point that directory occupies among the
declared `schemas` entries. It is *not* moved earlier. **Limitation:** within a single directory,
that means a plain file only runs before the versioned migrations in it if its name sorts before
`V` (e.g. `Base.sql`, `A.sql`, `00_setup.sql`) — a lowercase name such as `base.sql` sorts *after*
every `V...` file in that same directory and is therefore applied after all of them, which will
break a migration that depends on it.

Schema entries — whether individual files or directories — are applied in the order you declare
them. To guarantee that shared setup runs before a directory of migrations regardless of its
filename, declare it as its own, earlier entry rather than placing it inside the migrations
directory:

```kotlin
norm {
  databases {
    register("example") {
      packageName.set("example")
      schemas.addAll("src/main/sql/base-schema.sql", "src/main/resources/db/migration")
      queries.add("src/main/sql/queries.sql")
    }
  }
}
```

### Configuration Properties

**Property: `postgresVersion`**
- **Type:** `Property<String>`
- **Default:** `"18"`
- **Valid values:** PostgreSQL version tags (e.g., "16", "15", "14", "16.1-alpine")
- **Effect:** Overrides the default PostgreSQL version for the database container

**Property: `frameworks`**
- **Type:** `SetProperty<Framework>`
- **Default:** empty (no DI wiring)
- **Valid values:** `Framework.MICRONAUT_DATA`, `Framework.SPRING_DATA`
- **Effect:** When set, the generator produces framework-ready code:
  - **DI registration:** `PostgresQueries` is annotated with `@Singleton` (Micronaut) or `@Component` (Spring), so it auto-registers in the DI container.
  - **ConnectionProvider:** A framework-specific `ConnectionProvider` implementation is generated (`MicronautConnectionProvider` or `SpringConnectionProvider`) that bridges the framework's connection management to Norm, enabling `@Transactional` support.
  - **Override escape hatch (Micronaut):** Generated beans use `@Requires(missingBeans = [...])`, so providing your own `Queries` or `ConnectionProvider` bean disables the generated one.
  - When empty, no DI wiring is generated.

**Property: `dataSourceName`**
- **Type:** `Property<String>`
- **Default:** absent (the generated beans use the unqualified `DataSource`)
- **Requires:** exactly one entry in `frameworks`. Generation fails otherwise.
- **Effect:** Binds the database to a named data source, so it can share an application with a database on the
  default data source. `PostgresQueries` and the source set queries, such as `PostgresTestQueries`, inject a connection
  provider bound to that data source:
  - `Framework.MICRONAUT`: `NormConnectionProviderFactory` injects `@Named("lake") DataSource` and provides a
    `@Named("lake")` `TransactionalConnectionProvider`. The provider is `@Secondary`.
  - `Framework.MICRONAUT_DATA`: `MicronautConnectionProvider` uses the `@Named("lake")` `ConnectionOperations` and
    `SynchronousConnectionManager` that Micronaut Data creates for `datasources.lake`. Run the database's transactions
    with the `@Named("lake")` `TransactionOperations`.
  - `Framework.SPRING_DATA`: `SpringConnectionProvider` injects the `DataSource` qualified as `lake`, and is
    `@Fallback`. Every generated component is named after its fully qualified class name, since the default names of
    the two databases' components would clash. The default database's `DataSource` must be `@Primary`. Run the
    database's transactions with a transaction manager over its `DataSource`.
  - Neither Micronaut provider is registered as `ConnectionProvider`. The default database's provider is
    `@Requires(missingBeans = [ConnectionProvider::class])`, so a named one registered under that type would disable
    it.

```kotlin
norm {
  databases {
    register("main") {
      packageName = "com.example.main"
      frameworks.add(Framework.MICRONAUT)
      // ...
    }
    register("lake") {
      packageName = "com.example.lake"
      frameworks.add(Framework.MICRONAUT)
      dataSourceName = "lake"
      // ...
    }
  }
}
```

**Property: `generateCrud`**
- **Type:** `Property<Boolean>`
- **Default:** `true`
- **Effect:** When `true`, Norm auto-generates repository-style CRUD methods for every non-view table in the schema:
  - `insert<Table>(...)` — inserts a row, excluding auto-increment, server-default, and generated columns from parameters. Returns the excluded columns via `RETURNING` when applicable.
  - `find<Table>By<PkColumns>(...)` — selects by primary key (requires PK). The suffix is derived from actual PK column names, e.g. `findAuthorById`, `findSettingByKey`, `findOrderItemByOrderIdAndItemId`.
  - `exists<Table>By<PkColumns>(...)` — checks existence by primary key (requires PK)
  - `findAll<Table>()` — selects all rows
  - `count<Table>()` — counts all rows
  - `delete<Table>By<PkColumns>(...)` — deletes by primary key (requires PK)
  - `deleteAll<Table>()` — deletes all rows
- **Conflict resolution:** If a user-written query has the same name as a synthesized CRUD method, the user query takes priority and the CRUD method is skipped.
- **Disabling:** Set `generateCrud = false` to disable CRUD generation entirely.

**Property: `typeMappings`**
- **Type:** DSL block / `ListProperty<TypeMapping>`
- **Default:** empty (use Norm's built-in type mappings)
- **Effect:** Override how specific Postgres types (or individual columns) map to Kotlin types in generated code.

Norm auto-generates adapters for Postgres enum types (→ Kotlin `enum class`) and domain types (→ `@JvmInline value class`). `typeMappings` lets you substitute your own Kotlin type and `ColumnAdapter` implementation whenever those defaults don't fit — for example, mapping a `jsonb` column to a custom data class, or representing an enum as a sealed class.

#### Type-level overrides

A type-level override applies to **every column** of that Postgres type across all tables, including **array columns** of that type. It also **suppresses Norm's auto-generation** of the corresponding enum or domain class — you're taking full ownership of the type.

```kotlin
norm {
  databases {
    register("main") {
      packageName.set("com.example")
      schemas.add("src/main/sql/schema.sql")
      queries.add("src/main/sql/queries.sql")

      typeMappings {
        // Map the Postgres "mood" enum to a hand-written Kotlin enum.
        // Norm will NOT generate Mood.kt or MoodAdapter.kt.
        // Applies to both `mood` columns and `mood[]` array columns.
        type("mood") mapTo "com.example.CustomMood" using "com.example.CustomMoodAdapter"

        // Map all jsonb columns to a wrapper type.
        // Applies to both `jsonb` columns and `jsonb[]` array columns.
        type("jsonb") mapTo "com.example.JsonData" using "com.example.JsonDataAdapter"
      }
    }
  }
}
```

For a schema with both scalar and array columns:

```sql
CREATE TABLE users (
  current_mood  mood    NOT NULL,  -- scalar: CustomMood
  past_moods    mood[],            -- array:  Array<CustomMood?>?
  metadata      jsonb   NOT NULL,  -- scalar: JsonData
  tag_list      jsonb[]            -- array:  Array<JsonData?>?
);
```

No extra configuration is needed for the array columns — the same adapter is applied per element. Array elements are always nullable (`Array<CustomMood?>`) because Postgres arrays can contain `NULL` values regardless of the column's `NOT NULL` constraint. The column-level nullability controls whether the array *itself* is nullable.

#### Column-level overrides

A column-level override applies only to one specific column. It takes **precedence over any type-level override** for the same column. Norm still generates the type-level enum/domain adapter for other columns of that type. Column-level overrides also work for array columns.

```kotlin
typeMappings {
  // users.preferences uses UserPreferences, even though jsonb is mapped to JsonData above.
  column("users", "preferences") mapTo "com.example.UserPreferences" using "com.example.UserPreferencesAdapter"

  // Override a specific array column independently.
  column("users", "past_moods") mapTo "com.example.LegacyMood" using "com.example.LegacyMoodAdapter"
}
```

#### Adapter injection

Each user-configured mapping becomes a **constructor parameter on `PostgresQueries` without a default value**, so you must supply an instance. Auto-generated adapters (for enums and domains not overridden by `typeMappings`) have default values and can be omitted.

**Parameter naming convention:**

| Override kind | Naming rule | Example |
|---|---|---|
| Type-level | `${postgresType}Adapter` | `type("mood")` → `moodAdapter`, `type("jsonb")` → `jsonbAdapter` |
| Column-level | `${table}${Column}Adapter` | `column("users", "preferences")` → `usersPreferencesAdapter` |
| Auto-generated enum | `${enumType}Adapter` | Postgres `mood` enum → `moodAdapter` |
| Auto-generated domain | `${domainType}Adapter` | Postgres `email` domain → `emailAdapter` |

Names are derived from the **Postgres type/column name** (not the Kotlin class name), converted to camelCase.

```kotlin
val queries = PostgresQueries(
  connectionProvider = connectionProvider,
  jsonbAdapter = JsonDataAdapter(),        // type("jsonb") → jsonbAdapter
  moodAdapter = CustomMoodAdapter(),       // type("mood") → moodAdapter
  usersPreferencesAdapter = UserPreferencesAdapter(), // column("users", "preferences") → usersPreferencesAdapter
  // Auto-generated adapter — has a default, can be omitted
  // emailAdapter = EmailAdapter(),
)
```

When a `frameworks` setting is present, the DI container satisfies these dependencies automatically. Provide your adapter as a `@Singleton` (Micronaut) or `@Bean` (Spring) and it will be injected into `PostgresQueries`.

#### Writing a `ColumnAdapter`

```kotlin
class CustomMoodAdapter : ColumnAdapter<CustomMood, String> {
  override fun decode(databaseValue: String): CustomMood = when (databaseValue) {
    "happy" -> CustomMood.HAPPY
    "sad"   -> CustomMood.SAD
    else    -> error("Unknown mood: $databaseValue")
  }
  override fun encode(value: CustomMood): String = when (value) {
    CustomMood.HAPPY -> "happy"
    CustomMood.SAD   -> "sad"
  }
}
```

The type parameters are `ColumnAdapter<ApplicationType, DatabaseType>` where `DatabaseType` is the Kotlin type Norm uses to read/write the column over JDBC (typically `String` for text-backed types, `Int` for integer-backed domains, etc.).

### How It Works

Norm uses direct JDBC metadata analysis to generate type-safe Kotlin code:
1. Starts a PostgreSQL container using Testcontainers
2. Applies your schema files to the database
3. Uses `DatabaseMetaData` to introspect tables, columns, enums, and domains
4. Uses `PreparedStatement.getMetaData()` and `PreparedStatement.getParameterMetaData()` to analyze queries
5. Generates Kotlin code via KotlinPoet
6. Stops the container

**Performance:**
- First run: ~10-20 seconds to pull Docker image (cached afterwards)
- Subsequent runs: ~2-5 seconds to start container + apply schemas
- Container is created fresh for each task execution (not shared across builds)
- Container automatically stops after task completes

### Customization Examples

**Override PostgreSQL version:**
```kotlin
norm {
  databases {
    register("example") {
      packageName.set("example")
      schemas.add("src/main/sql/schema.sql")
      queries.add("src/main/sql/queries.sql")
      postgresVersion.set("16") // Use PostgreSQL 16 instead of 18
    }
  }
}
```

### Test-Only Queries

Queries that only tests need, such as ones that inspect the database, are generated into the `test` source set,
which keeps them out of production code:

```kotlin
norm {
  databases {
    register("example") {
      packageName.set("example")
      schemas.add("src/main/sql/schema.sql")
      queries.add("src/main/sql/queries.sql")

      test {
        queries.add("src/test/sql/queries.sql")
      }
    }
  }
}
```

`test { }` may be called more than once. `sourceSets { register("test") { ... } }` is the general form of the same
declaration. Each entry of `sourceSets` names the Kotlin source set that compiles its code. Only `test` is
documented, and `main` is rejected because main queries belong in `queries`. A database without a `test` or
`sourceSets` declaration registers nothing extra.

- **Task:** `normGenerateTest<Name>` for a database named `<Name>`, in the pattern `normGenerate<SourceSet><Name>`.
  `compileTestKotlin` and `prepareKotlinIdeaImportNorm` depend on it, `compileKotlin` does not. Editing only a test
  query file leaves `normGenerate<Name>` up to date.
- **Output:** `build/generated/norm-test/<Name>/`. Main output is in `build/generated/norm/<Name>/`.
- **Generated names:** `TestQueries` and `PostgresTestQueries`. `PostgresTestQueries` takes the same connection
  provider type as `PostgresQueries`: a `TransactionalConnectionProvider` when Norm manages transactions (no
  `frameworks`, or `Framework.MICRONAUT`), otherwise a `ConnectionProvider`. It carries the DI annotations of the
  configured `frameworks` with `missingBeans = [TestQueries::class]`, and generates no `ConnectionProvider` of its own.
  Test queries get no CRUD methods. `typeMappings` apply as for main queries.
- **Shared types:** The test code compiles together with the main code. A type that the test queries need and main
  generates identically, such as the model of a table both read, is generated once, in the main output. A type only
  the test queries need, such as an enum used by no main query, is generated into the test output. When both
  generate a type of the same name with different contents, the task fails naming the type. Renaming the query or
  type in one source set resolves it.
- **Container and analysis:** The test task starts its own PostgreSQL container, applies the schemas, and analyzes
  the main queries again, so it does not depend on `normGenerate<Name>`.

### Multi-Database Projects

```kotlin
norm {
  databases {
    register("standard") {
      packageName.set("com.example.standard")
      schemas.add("src/main/sql/standard-schema.sql")
      queries.add("src/main/sql/standard-queries.sql")
    }

    // Custom version: database-backed with PostgreSQL 16
    register("legacy") {
      packageName.set("com.example.legacy")
      schemas.add("src/main/sql/legacy-schema.sql")
      queries.add("src/main/sql/legacy-queries.sql")
      postgresVersion.set("16") // Different version for compatibility
    }
  }
}
```

## IntelliJ IDEA Integration

When you first import a Norm-enabled project into IntelliJ IDEA, generated sources don't exist yet.
This causes unresolved-reference errors (red squiggles) until you run a build. Norm avoids this by
generating automatically on every IntelliJ Gradle sync, including first import.

### Automatic Generation on Sync

Norm registers its own `prepareKotlinIdeaImportNorm` task and wires each `normGenerate<Name>` task as a
dependency of it. No configuration is needed, and no changes to your project structure are required —
this works whether Norm is applied to the root project or to a subproject, including under Gradle's
[Isolated Projects](https://docs.gradle.org/current/userguide/isolated_projects.html) feature, because the
wiring only ever touches the project Norm is applied to.

**How IntelliJ finds this task:** IntelliJ IDEA discovers sync-time tasks by scanning for any task whose
name *starts with* `prepareKotlinIdeaImport` and running all of them — an undocumented, internal
IntelliJ/Kotlin Gradle Plugin behavior, not a public contract. It's why Norm's task is named
`prepareKotlinIdeaImportNorm` rather than something unrelated: the prefix match is the only thing that
makes IntelliJ find it. This has been stable since IDEA 2022.1, but if a future IDE version stops
honoring it, the failure mode is a silent no-op — generated sources simply won't be refreshed on sync —
rather than a build failure; running a `normGenerate<Name>` task (or `build`) manually always still works.

Norm registers `prepareKotlinIdeaImportNorm` under a name it owns outright, so it never collides with a
task a consumer (or Kotlin Gradle Plugin) may register under the unrelated exact name
`prepareKotlinIdeaImport`, regardless of when that registration happens.

### Opting Out (`generateOnIdeSync`)

Generation starts a PostgreSQL container via Testcontainers, so a sync on a machine where Docker isn't
running would otherwise fail the sync. Set `generateOnIdeSync = false` on the `norm` extension to skip
the `prepareKotlinIdeaImportNorm` dependency wiring entirely:

```kotlin
norm {
  generateOnIdeSync = false
}
```

With this set, generation only happens when a `normGenerate<Name>` task is run explicitly, for example
as part of `build`.

### Kotlin 2.3.0+ `generatedKotlin` API

When your project uses Kotlin 2.3.0 or later, Norm registers its output via the `generatedKotlin`
source directory API. As of IntelliJ 2026.1, this marks the directory as a generated source root. It
does not, by itself, trigger generation on sync — that is handled separately by the
`prepareKotlinIdeaImportNorm` wiring above. No configuration is needed; Norm detects the API automatically.
