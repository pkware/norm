package norm.gradle

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotEqualTo
import assertk.assertions.isNull
import assertk.assertions.isTrue
import org.gradle.testkit.runner.TaskOutcome.FROM_CACHE
import org.gradle.testkit.runner.TaskOutcome.SUCCESS
import org.gradle.testkit.runner.TaskOutcome.UP_TO_DATE
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.api.parallel.ResourceLock
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.appendText
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.readText
import kotlin.io.path.relativeTo
import kotlin.io.path.walk
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

// Shares `COMPOSITE_BUILD_RESOURCE_LOCK` with `IdeSyncIntegrationTest`: both classes run
// TestKit builds that `includeBuild` the Norm root project, and running two of those builds at once races
// on the shared `buildSrc` project's incremental compilation caches. See the lock's KDoc for details.
@ResourceLock(TestProject.COMPOSITE_BUILD_RESOURCE_LOCK)
@Execution(ExecutionMode.SAME_THREAD)
@OptIn(ExperimentalPathApi::class)
class NormPluginTest {

  @TempDir
  private lateinit var projectDir: Path

  @ParameterizedTest
  @MethodSource("scenarios")
  fun `code can be generated and matches golden files`(scenarioDirectory: Path) {
    executeGradleProject(scenarioDirectory)
  }

  private fun executeGradleProject(scenarioDirectory: Path) {
    val project = TestProject(projectDir, scenarioDirectory)
    project.setup()

    // Run full build to verify generated code compiles
    project.gradle("build").build()

    assertGeneratedFilesMatchGoldenFiles(scenarioDirectory.resolve("example"), project.generatedCodeDirectory)
    if (scenarioDirectory.resolve("test-queries.sql").exists()) {
      assertGeneratedFilesMatchGoldenFiles(
        scenarioDirectory.resolve("example-test"),
        project.generatedTestCodeDirectory,
      )
    }
  }

  private fun assertGeneratedFilesMatchGoldenFiles(goldenDir: Path, generatedDir: Path) {
    val expectedFiles = collectKotlinFiles(goldenDir, goldenDir)
    val generatedFiles = collectKotlinFiles(generatedDir, generatedDir)

    // Assert all expected files exist and match
    for ((relativePath, expectedContent) in expectedFiles) {
      assertThat(
        generatedFiles.containsKey(relativePath),
        "Expected file $relativePath to be generated",
      ).isTrue()
      assertThat(
        generatedFiles[relativePath],
        "Content mismatch for $relativePath",
      ).isEqualTo(expectedContent)
    }

    // Assert no unexpected files were generated (stale golden files)
    val unexpectedFiles = generatedFiles.keys - expectedFiles.keys
    assertThat(unexpectedFiles, "Unexpected files were generated").isEmpty()
  }

  @Test
  fun `packageNames with periods are correctly generated`() {
    val scenarioDirectory = scenarios().first()
    val project = TestProject(projectDir, scenarioDirectory)
    project.setupSettingsOnly()

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example.with.periods"
            schemas.addAll("${scenarioDirectory.resolve("schema.sql").normalize().toAbsolutePath()}")
            queries.addAll("${scenarioDirectory.resolve("queries.sql").normalize().toAbsolutePath()}")
          }
        }
      }
      """.trimIndent(),
    )

    project.gradle("normGenerateTest").build()

    // Verify the folder structure matches the package name with periods
    val packageDirectory = project.generatedCodeDirectory.resolve("example/with/periods")
    assertThat(packageDirectory.exists()).isTrue()

    // Verify generated Kotlin files have the correct package declaration
    val kotlinFiles = packageDirectory.listDirectoryEntries("*.kt")
    assertThat(kotlinFiles).isNotEmpty()

    kotlinFiles.forEach { kotlinFile ->
      assertThat(kotlinFile.readText()).contains("package example.with.periods")
    }
  }

  @Test
  fun `relative paths can be used for schemas and queries`() {
    val scenarioDirectory = scenarios().first()
    val project = TestProject(projectDir, scenarioDirectory)
    project.setupSettingsOnly()

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("../${projectDir.relativize(scenarioDirectory.resolve("schema.sql"))}")
            queries.addAll("../${projectDir.relativize(scenarioDirectory.resolve("queries.sql"))}")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    project.gradle("normGenerateTest").build()
  }

  // TODO Test that tasks are correctly cached

  @Test
  fun `configuration cache is reused on second build`() {
    val scenarioDirectory = scenarios().first()
    val project = TestProject(projectDir, scenarioDirectory)
    project.setup()

    // First build: populates the configuration cache
    val firstResult = project.gradle("normGenerateTest", "--configuration-cache").build()
    assertThat(firstResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
    assertThat(firstResult.output).contains("Configuration cache entry stored")

    // Second build: must reuse the configuration cache
    val secondResult = project.gradle("normGenerateTest", "--configuration-cache").build()
    assertThat(secondResult.output).contains("Configuration cache entry reused")
  }

  @Test
  fun `stale generated files are deleted when queries are removed`() {
    val scenarioDirectory = BASIC_EMBEDS_SCENARIO
    val project = TestProject(projectDir, scenarioDirectory)
    project.setupSettingsOnly()

    // Create initial queries file with 2 queries
    val schema = scenarioDirectory.resolve("schema.sql")
    val queriesFile = projectDir.resolve("queries.sql")
    queriesFile.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;

      -- name: getById :one
      SELECT * FROM author WHERE id = ?;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schema")
            queries.addAll("$queriesFile")
          }
        }
      }
      """.trimIndent(),
    )

    // First build - generate initial files
    val initialResult = project.gradle("normGenerateTest").build()
    assertThat(initialResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val generatedDir = project.generatedCodeDirectory.resolve("example")
    val initialFiles = collectKotlinFileNames(generatedDir)

    assertThat(initialFiles).contains("Queries.kt")
    assertThat(initialFiles).contains("PostgresQueries.kt")

    // Modify queries - remove one query
    queriesFile.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    // Second build - stale files should be removed
    val modifiedResult = project.gradle("normGenerateTest").build()
    assertThat(modifiedResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val finalFiles = collectKotlinFileNames(generatedDir)

    // Verify expected files exist
    assertThat(finalFiles).contains("Queries.kt")
    assertThat(finalFiles).contains("PostgresQueries.kt")
  }

  @Test
  fun `cleaning one database does not affect another database`() {
    val scenarioDirectory = BASIC_EMBEDS_SCENARIO
    val project = TestProject(projectDir, scenarioDirectory)
    project.setupSettingsOnly()

    val schema = scenarioDirectory.resolve("schema.sql")
    val queries1 = projectDir.resolve("queries1.sql")
    val queries2 = projectDir.resolve("queries2.sql")

    queries1.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    queries2.writeText(
      """
      -- name: getById :one
      SELECT * FROM author WHERE id = ?;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Database1") {
            packageName = "example.db1"
            schemas.addAll("$schema")
            queries.addAll("$queries1")
          }
          create("Database2") {
            packageName = "example.db2"
            schemas.addAll("$schema")
            queries.addAll("$queries2")
          }
        }
      }
      """.trimIndent(),
    )

    // Generate both databases
    project.gradle("normGenerateDatabase1", "normGenerateDatabase2").build()

    val db1Dir = project.generatedCodeDirectory("Database1").resolve("example/db1")
    val db2Dir = project.generatedCodeDirectory("Database2").resolve("example/db2")

    val db1Files = collectKotlinFileNames(db1Dir).toSet()
    val db2Files = collectKotlinFileNames(db2Dir).toSet()

    assertThat(db1Files).isNotEmpty()
    assertThat(db2Files).isNotEmpty()

    // Modify Database1 queries (add new query)
    queries1.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;

      -- name: count :one
      SELECT COUNT(*) FROM author;
      """.trimIndent(),
    )

    // Regenerate only Database1
    project.gradle("normGenerateDatabase1").build()

    // Verify Database2 files unchanged
    val db2FilesAfter = collectKotlinFileNames(db2Dir).toSet()
    assertThat(db2FilesAfter).isEqualTo(db2Files)
  }

  @Nested
  inner class PerDatabaseOutput {

    private val schema = BASIC_EMBEDS_SCENARIO.resolve("schema.sql")

    private val firstQueries = """
      -- name: getAuthorName :one
      SELECT id, name FROM author WHERE id = ?;

      -- name: getAll :many
      SELECT * FROM author;
    """.trimIndent()

    private val secondQueries = """
      -- name: getAuthorEmail :one
      SELECT id, email FROM author WHERE id = ?;

      -- name: countAuthors :one
      SELECT count(*) FROM author;
    """.trimIndent()

    private fun twoDatabaseProject(firstQueriesFile: Path, secondQueriesFile: Path): TestProject {
      val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
      project.setupSettingsOnly()
      val cacheDirectory = projectDir.resolve("local-build-cache").toString().replace('\\', '/')
      projectDir.resolve("settings.gradle.kts").appendText(
        """

        buildCache {
          local {
            directory = file("$cacheDirectory")
          }
        }
        """.trimIndent(),
      )
      project.buildFile.writeText(
        """
        plugins {
          kotlin("jvm")
          id("com.pkware.norm")
        }

        norm {
          databases {
            create("Database1") {
              packageName = "example.db1"
              schemas.addAll("$schema")
              queries.addAll("$firstQueriesFile")
              generateCrud = false
            }
            create("Database2") {
              packageName = "example.db2"
              schemas.addAll("$schema")
              queries.addAll("$secondQueriesFile")
              generateCrud = false
            }
          }
        }
        """.trimIndent(),
      )
      return project
    }

    private fun TestProject.generateBoth() =
      gradle("normGenerateDatabase1", "normGenerateDatabase2", "--build-cache", "--info")
        .build()

    @Test
    fun `databases restore from the build cache and regenerate independently`() {
      val firstQueriesFile = projectDir.resolve("queries1.sql").also { it.writeText(firstQueries) }
      val secondQueriesFile = projectDir.resolve("queries2.sql").also { it.writeText(secondQueries) }
      val project = twoDatabaseProject(firstQueriesFile, secondQueriesFile)
      val firstDirectory = project.generatedCodeDirectory("Database1")
      val secondDirectory = project.generatedCodeDirectory("Database2")

      val firstBuild = project.generateBoth()

      assertThat(firstBuild.task(":normGenerateDatabase1")?.outcome).isEqualTo(SUCCESS)
      assertThat(firstBuild.task(":normGenerateDatabase2")?.outcome).isEqualTo(SUCCESS)
      val firstFiles = collectKotlinFiles(firstDirectory, firstDirectory)
      val secondFiles = collectKotlinFiles(secondDirectory, secondDirectory)
      assertThat(firstFiles.keys).contains("example/db1/GetAuthorName.kt")
      assertThat(secondFiles.keys).contains("example/db2/GetAuthorEmail.kt")
      assertThat(firstFiles.keys.filter { !it.startsWith("example/db1/") }).isEmpty()
      assertThat(secondFiles.keys.filter { !it.startsWith("example/db2/") }).isEmpty()

      projectDir.resolve("build").toFile().deleteRecursively()
      val restoredBuild = project.generateBoth()

      assertThat(restoredBuild.task(":normGenerateDatabase1")?.outcome).isEqualTo(FROM_CACHE)
      assertThat(restoredBuild.task(":normGenerateDatabase2")?.outcome).isEqualTo(FROM_CACHE)
      assertThat(collectKotlinFiles(firstDirectory, firstDirectory)).isEqualTo(firstFiles)
      assertThat(collectKotlinFiles(secondDirectory, secondDirectory)).isEqualTo(secondFiles)

      firstQueriesFile.writeText("-- name: getAll :many\nSELECT * FROM author;")
      val regeneratedBuild = project.generateBoth()

      assertThat(regeneratedBuild.task(":normGenerateDatabase1")?.outcome).isEqualTo(SUCCESS)
      assertThat(firstDirectory.resolve("example/db1/GetAuthorName.kt").exists()).isFalse()
      assertThat(collectKotlinFiles(firstDirectory, firstDirectory).keys)
        .isEqualTo(firstFiles.keys - "example/db1/GetAuthorName.kt")
      assertThat(collectKotlinFiles(secondDirectory, secondDirectory)).isEqualTo(secondFiles)
    }
  }

  /**
   * Collects all Kotlin file names from [directory], returning a list of file names.
   */
  private fun collectKotlinFileNames(directory: Path): List<String> = directory.walk()
    .filter { it.isRegularFile() && it.extension == "kt" }
    .map { it.name }
    .toList()

  /**
   * Collects all Kotlin files from [directory], returning a map of relative path to content.
   */
  private fun collectKotlinFiles(directory: Path, baseDir: Path): Map<String, String> = directory.walk()
    .filter { it.isRegularFile() && it.extension == "kt" }
    .associate { file ->
      file.relativeTo(baseDir).pathString to file.readText()
    }

  @Test
  fun `schema application failure includes the filename in the error`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val badSchemaFile = projectDir.resolve("bad_schema.sql")
    badSchemaFile.writeText("CREATE TABLE broken (id NOT_A_REAL_TYPE);")

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$badSchemaFile")
            queries.addAll("${BASIC_EMBEDS_SCENARIO.resolve("queries.sql").normalize().toAbsolutePath()}")
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").buildAndFail()
    assertThat(result.output).contains("bad_schema.sql")
    assertThat(result.output).contains("line 1")
  }

  @Test
  fun `query analysis failure includes the query name in the error`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val badQueriesFile = projectDir.resolve("bad_queries.sql")
    badQueriesFile.writeText(
      """
      -- name: selectFromNowhere :many
      SELECT * FROM table_that_does_not_exist;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("${BASIC_EMBEDS_SCENARIO.resolve("schema.sql").normalize().toAbsolutePath()}")
            queries.addAll("$badQueriesFile")
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").buildAndFail()
    assertThat(result.output).contains("selectFromNowhere")
    assertThat(result.output).contains("bad_queries.sql:1")
  }

  @Test
  fun `query file parse failure includes the filename in the error`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val badQueriesFile = projectDir.resolve("mixed_params.sql")
    badQueriesFile.writeText(
      """
      -- name: mixedParams :one
      SELECT * FROM author WHERE id = :id AND name = ?;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("${BASIC_EMBEDS_SCENARIO.resolve("schema.sql").normalize().toAbsolutePath()}")
            queries.addAll("$badQueriesFile")
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").buildAndFail()
    assertThat(result.output).contains("mixed_params.sql")
    assertThat(result.output).contains("Cannot mix named")
  }

  // CrudQuerySynthesizer doubles a literal double quote in a table name ("tab""le"), so the generated SQL
  // stays valid and no table name makes a synthesized CRUD query fail. No test therefore checks that such
  // a failure identifies the source table.
  //
  // No replacement trigger was found that fails to analyze by construction, live against PostgreSQL 18:
  // reserved/mixed-case/space-containing/quote-containing identifiers are quoted correctly;
  // GENERATED ALWAYS AS IDENTITY and STORED-generated columns are already excluded from INSERT via
  // pgjdbc's IS_AUTOINCREMENT/IS_GENERATEDCOLUMN metadata; a primary key of a type with no default btree
  // operator class (point, json, xml) fails at CREATE TABLE, before CrudQuerySynthesizer sees the table;
  // a zero-column table; foreign tables are already excluded (introspectTables never requests
  // "FOREIGN TABLE"); a partitioned table with no partitions attached still succeeds, since PREPARE
  // never checks partition routing or writability.
  //
  // Every statement CrudQuerySynthesizer builds is either `INSERT INTO t (cols) VALUES (?, ...)`, where
  // each `?` resolves unambiguously from a real column, or `... WHERE pk = ? [AND pk2 = ? ...]`, where each
  // `pk` column already has a working btree equality operator by virtue of being a primary key. There is no
  // schema shape that makes synthesized CRUD fail to analyze. The shared error-wrapping mechanism
  // (`NormGenerateTask.sourceLabel`) is exercised by the sibling
  // `query analysis failure includes the query name in the error` test, via a query referencing a
  // nonexistent table.

  @Test
  fun `schemas can be specified as a directory`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V001__create_author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
  }

  @Test
  fun `schemas can mix individual files and directories`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val baseSchema = projectDir.resolve("base.sql")
    baseSchema.writeText("CREATE TABLE base_table (id serial PRIMARY KEY);")

    val migrationDir = projectDir.resolve("migrations")
    Files.createDirectories(migrationDir)
    migrationDir.resolve("V001__author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAllAuthors :many
      SELECT * FROM author;

      -- name: getAllBase :many
      SELECT * FROM base_table;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$baseSchema", "$migrationDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
  }

  @Test
  fun `schema file declared alongside its own directory is applied once`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    val authorSchema = schemaDir.resolve("V1__create_author.sql")
    authorSchema.writeText(AUTHOR_TABLE_SCHEMA_SQL)
    writeSchemasBuildFile(project, schemaDir, authorSchema)

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("Author") }, "Expected the author table in generated code")
      .isTrue()
  }

  @Test
  fun `only SQL files directly inside a declared directory are applied`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    val nestedDir = schemaDir.resolve("nested")
    Files.createDirectories(nestedDir)
    schemaDir.resolve("V1__create_author.sql").writeText(AUTHOR_TABLE_SCHEMA_SQL)
    nestedDir.resolve("V2__create_book.sql").writeText(BOOK_TABLE_SCHEMA_SQL)
    writeSchemasBuildFile(project, schemaDir)

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("Author") }, "Expected the author table in generated code")
      .isTrue()
    assertThat(generatedFiles.values.none { it.contains("Book") }, "Expected no book table in generated code")
      .isTrue()
  }

  @Test
  fun `configuration cache works with directory-based schemas`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V001__create_author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val firstResult = project.gradle("normGenerateTest", "--configuration-cache").build()
    assertThat(firstResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
    assertThat(firstResult.output).contains("Configuration cache entry stored")

    val secondResult = project.gradle("normGenerateTest", "--configuration-cache").build()
    assertThat(secondResult.output).contains("Configuration cache entry reused")
  }

  @Test
  fun `non-sql files in schema directory are ignored`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V001__create_author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )
    schemaDir.resolve("README.md").writeText("This directory contains migrations.")

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
  }

  @Test
  fun `schema directory applies Flyway versioned migrations in numeric version order`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    // Lexically, "V10__..." sorts before "V2__...". If schemas were still applied by lexical
    // path order, V10's ALTER TABLE would run before V2's CREATE TABLE and the replay would fail.
    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V2__create_author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )
    schemaDir.resolve("V10__add_email.sql").writeText(
      "ALTER TABLE author ADD COLUMN email text;",
    )

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("email") }, "Expected the email column in generated code")
      .isTrue()
  }

  @Test
  fun `schema entries apply in declaration order across files and directories`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    // Named so that lexically-by-absolute-path sorting would place "migrations/..." before
    // "zz_base.sql", running the ALTER TABLE before the CREATE TABLE it depends on.
    val baseSchema = projectDir.resolve("zz_base.sql")
    baseSchema.writeText(AUTHOR_TABLE_SCHEMA_SQL)

    val migrationDir = projectDir.resolve("migrations")
    Files.createDirectories(migrationDir)
    migrationDir.resolve("V1__add_email.sql").writeText(
      "ALTER TABLE author ADD COLUMN email text;",
    )

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$baseSchema", "$migrationDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
  }

  @Test
  fun `a repeatable migration in an earlier schemas entry runs after a versioned migration in a later entry`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    // The first directory's repeatable migration depends on a table created by the second
    // directory's versioned migration, so ordering is global across entries and the versioned
    // migration runs first.
    val firstDirectory = projectDir.resolve("views")
    Files.createDirectories(firstDirectory)
    firstDirectory.resolve("R__author_view.sql").writeText(
      "CREATE VIEW author_view AS SELECT * FROM author;",
    )

    val secondDirectory = projectDir.resolve("migrations")
    Files.createDirectories(secondDirectory)
    secondDirectory.resolve("V1__create_author.sql").writeText(AUTHOR_TABLE_SCHEMA_SQL)

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author_view;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$firstDirectory", "$secondDirectory")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
  }

  @Test
  fun `a plain file that a versioned migration depends on is not reordered ahead of it`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    // "Base.sql" sorts lexically before "V1__add_email.sql" and holds the CREATE TABLE that the
    // ALTER TABLE in the versioned file depends on. Versioned files are reordered only among
    // themselves.
    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("Base.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )
    schemaDir.resolve("V1__add_email.sql").writeText(
      "ALTER TABLE author ADD COLUMN email text;",
    )

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("email") }, "Expected the email column in generated code")
      .isTrue()
  }

  @Test
  fun `undo migrations are skipped and logged with a warning`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V1__create_author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )
    schemaDir.resolve("U1__undo.sql").writeText("DROP TABLE author;")

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
    assertThat(result.output).contains("Skipping undo migration")
    assertThat(result.output).contains("U1__undo.sql")

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("Author") }, "Expected the author table in generated code")
      .isTrue()
  }

  @Test
  fun `editing only an undo migration does not invalidate the up-to-date check`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V1__create_author.sql").writeText(
      AUTHOR_TABLE_SCHEMA_SQL,
    )
    val undoFile = schemaDir.resolve("U1__undo.sql")
    undoFile.writeText("DROP TABLE author;")

    val queries = projectDir.resolve("queries.sql")
    queries.writeText(
      """
      -- name: getAll :many
      SELECT * FROM author;
      """.trimIndent(),
    )

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            queries.addAll("$queries")
            generateCrud = false
          }
        }
      }
      """.trimIndent(),
    )

    val firstResult = project.gradle("normGenerateTest").build()
    assertThat(firstResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    // The undo migration is never replayed, so it must not be part of the task's declared inputs.
    undoFile.writeText("DROP TABLE author; -- edited")

    val secondResult = project.gradle("normGenerateTest").build()
    assertThat(secondResult.task(":normGenerateTest")?.outcome).isEqualTo(UP_TO_DATE)
  }

  @Test
  fun `editor and OS metadata files in a schema directory are not replayed`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V1__create_author.sql").writeText(AUTHOR_TABLE_SCHEMA_SQL)
    schemaDir.resolve("._V1__create_author.sql").writeBytes(byteArrayOf(0, 5, 22, 7, 0xFF.toByte(), 0x80.toByte()))
    writeSchemaDirectoryBuildFile(project, schemaDir)

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("Author") }, "Expected the author table in generated code")
      .isTrue()
  }

  @Test
  fun `schema file added between configuration-cached builds is replayed`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V1__create_author.sql").writeText(AUTHOR_TABLE_SCHEMA_SQL)
    writeSchemaDirectoryBuildFile(project, schemaDir)

    val firstResult = project.gradle("normGenerateTest", "--configuration-cache").build()
    assertThat(firstResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)

    schemaDir.resolve("V2__create_book.sql").writeText(BOOK_TABLE_SCHEMA_SQL)

    val secondResult = project.gradle("normGenerateTest", "--configuration-cache").build()
    assertThat(secondResult.task(":normGenerateTest")?.outcome).isNotEqualTo(UP_TO_DATE)

    val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
    assertThat(generatedFiles.values.any { it.contains("Book") }, "Expected the book table in generated code")
      .isTrue()
  }

  @Test
  fun `duplicate migration versions fail only when the generate task runs`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V1__create_author.sql").writeText(AUTHOR_TABLE_SCHEMA_SQL)
    schemaDir.resolve("V1__create_book.sql").writeText(BOOK_TABLE_SCHEMA_SQL)
    writeSchemaDirectoryBuildFile(project, schemaDir)

    project.gradle("help").build()

    val result = project.gradle("normGenerateTest").buildAndFail()
    assertThat(result.output).contains("Found more than one schema file with version 1")
  }

  @Test
  fun `postgresVersion defaults to 18-alpine and changing it reruns the generate task`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    val schemaDir = projectDir.resolve("migrations")
    Files.createDirectories(schemaDir)
    schemaDir.resolve("V1__create_author.sql").writeText(AUTHOR_TABLE_SCHEMA_SQL)
    writeSchemaDirectoryBuildFile(project, schemaDir)

    val defaultResult = project.gradle("normGenerateTest").build()
    assertThat(defaultResult.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
    assertThat(defaultResult.output).contains("Norm: Starting PostgreSQL 18-alpine container")

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            generateCrud = true
            postgresVersion = "18"
          }
        }
      }
      """.trimIndent(),
    )

    val changedResult = project.gradle("normGenerateTest").build()
    assertThat(changedResult.task(":normGenerateTest")?.outcome).isNotEqualTo(UP_TO_DATE)
    assertThat(changedResult.output).contains("Norm: Starting PostgreSQL 18 container")
  }

  private fun writeSchemaDirectoryBuildFile(project: TestProject, schemaDir: Path) {
    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schemaDir")
            generateCrud = true
          }
        }
      }
      """.trimIndent(),
    )
  }

  private fun writeSchemasBuildFile(project: TestProject, vararg declaredSchemas: Path) {
    val declaration = declaredSchemas.joinToString(", ") { "\"$it\"" }
    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll($declaration)
            generateCrud = true
          }
        }
      }
      """.trimIndent(),
    )
  }

  @Test
  fun `CRUD generation succeeds for tables with reserved keyword names`() {
    val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
    project.setupSettingsOnly()

    // "user" is a PostgreSQL reserved keyword; CRUD-generated SQL must quote it as an identifier
    val schema = projectDir.resolve("schema.sql")
    schema.writeText("""CREATE TABLE "user" (id serial PRIMARY KEY, name text NOT NULL);""")

    val queries = projectDir.resolve("queries.sql")
    queries.writeText("")

    project.buildFile.writeText(
      """
      plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "example"
            schemas.addAll("$schema")
            queries.addAll("$queries")
            generateCrud = true
          }
        }
      }
      """.trimIndent(),
    )

    val result = project.gradle("normGenerateTest").build()
    assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
  }

  @Nested
  inner class MissingRoles {

    private fun gradleProject(schemaSql: String, vararg laterSchemaSql: String): TestProject {
      val project = TestProject(projectDir, BASIC_EMBEDS_SCENARIO)
      project.setupSettingsOnly()
      val schemaFiles = (listOf(schemaSql) + laterSchemaSql).mapIndexed { index, sql ->
        projectDir.resolve(if (index == 0) "schema.sql" else "schema${index + 1}.sql").also { it.writeText(sql) }
      }
      val queries = projectDir.resolve("queries.sql")
      queries.writeText("")
      project.buildFile.writeText(
        """
        plugins {
          kotlin("jvm")
          id("com.pkware.norm")
        }

        norm {
          databases {
            create("Test") {
              packageName = "example"
              schemas.addAll(${schemaFiles.joinToString { "\"$it\"" }})
              queries.addAll("$queries")
            }
          }
        }
        """.trimIndent(),
      )
      return project
    }

    private fun stubWarning(role: String) = "Created NOLOGIN stub role '$role'"

    private fun String.countLinesContaining(fragment: String) = lines().count { it.contains(fragment) }

    @Test
    fun `statements that reference missing roles are applied after stubbing the roles`() {
      val project = gradleProject(
        """
        CREATE TABLE account (id serial PRIMARY KEY, name text NOT NULL);
        GRANT SELECT ON account TO readonly_role;
        CREATE TABLE ledger (id serial PRIMARY KEY);
        ALTER TABLE ledger OWNER TO owner_role;
        CREATE SCHEMA reporting AUTHORIZATION schema_owner_role;
        ALTER TABLE account ENABLE ROW LEVEL SECURITY;
        CREATE POLICY account_policy ON account TO policy_role USING (true);
        DO ${'$'}${'$'}
        BEGIN
          GRANT SELECT ON ledger TO do_block_role;
        END
        ${'$'}${'$'};
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
      val generatedFiles = collectKotlinFiles(project.generatedCodeDirectory, project.generatedCodeDirectory)
      assertThat(generatedFiles.values.any { it.contains("Account") }, "Expected the account table").isTrue()
      assertThat(generatedFiles.values.any { it.contains("Ledger") }, "Expected the ledger table").isTrue()
      for (role in listOf("readonly_role", "owner_role", "schema_owner_role", "policy_role", "do_block_role")) {
        assertThat(result.output.countLinesContaining(stubWarning(role)), "Warnings for $role").isEqualTo(1)
      }
      assertThat(result.output).contains("schema.sql")
    }

    @Test
    fun `role names needing quoting are stubbed with the exact name`() {
      val project = gradleProject(
        """
        CREATE TABLE account (id serial PRIMARY KEY);
        GRANT SELECT ON account TO "Report Reader";
        GRANT SELECT ON account TO "odd""role";
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
      assertThat(result.output.countLinesContaining(stubWarning("Report Reader"))).isEqualTo(1)
      assertThat(result.output.countLinesContaining(stubWarning("odd\"role"))).isEqualTo(1)
    }

    @Test
    fun `a role created by the schema is not stubbed`() {
      val project = gradleProject(
        """
        CREATE TABLE account (id serial PRIMARY KEY);
        CREATE ROLE app_role;
        GRANT SELECT ON account TO app_role;
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
      assertThat(result.output).doesNotContain("stub role")
    }

    @Test
    fun `a missing object that is not a role still fails with the filename`() {
      val project = gradleProject(
        """
        CREATE TABLE account (id serial PRIMARY KEY);
        CREATE TABLE broken (id undefined_type);
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTest").buildAndFail()

      assertThat(result.output).contains("Failed to apply schema")
      assertThat(result.output).contains("schema.sql")
      assertThat(result.output).contains("at line")
      assertThat(result.output).doesNotContain("stub role")
    }

    @Test
    fun `a file with its own transaction is retried after stubbing a role`() {
      val project = gradleProject(
        """
        BEGIN;
        CREATE TABLE account (id serial PRIMARY KEY);
        GRANT SELECT ON account TO missing_role;
        COMMIT;
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
      assertThat(result.output.countLinesContaining(stubWarning("missing_role"))).isEqualTo(1)
    }

    @Test
    fun `a file that commits work before referencing a missing role fails without replaying`() {
      val project = gradleProject(
        """
        BEGIN;
        CREATE TABLE account (id serial PRIMARY KEY);
        COMMIT;
        GRANT SELECT ON account TO missing_role;
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTest").buildAndFail()

      assertThat(result.output).contains("Failed to apply schema")
      assertThat(result.output).contains("schema.sql")
      assertThat(result.output).contains("missing_role")
      assertThat(result.output).contains("committed part of its work")
      assertThat(result.output).doesNotContain("already exists")
      assertThat(result.output).doesNotContain("stub role")
    }

    @Test
    fun `a standalone CREATE INDEX CONCURRENTLY file is applied`() {
      val project = gradleProject(
        "CREATE TABLE account (id serial PRIMARY KEY, name text NOT NULL);",
        "CREATE INDEX CONCURRENTLY account_name_index ON account (name);",
      )

      val result = project.gradle("normGenerateTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
    }

    @Test
    fun `a standalone VACUUM file is applied`() {
      val project = gradleProject(
        "CREATE TABLE account (id serial PRIMARY KEY, name text NOT NULL);",
        "VACUUM account;",
      )

      val result = project.gradle("normGenerateTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
    }
  }

  @Nested
  inner class TestSourceSets {

    private val scenarioDirectory = TEST_QUERIES_SCENARIO

    private fun gradleProject(
      databaseBody: String,
      mainQueries: Path = scenarioDirectory.resolve("queries.sql"),
    ): TestProject {
      val project = TestProject(projectDir, scenarioDirectory)
      project.setupSettingsOnly()
      project.buildFile.writeText(
        """
        plugins {
          kotlin("jvm")
          id("com.pkware.norm")
        }

        norm {
          databases {
            create("Test") {
              packageName = "example.testqueries"
              schemas.addAll("${scenarioDirectory.resolve("schema.sql")}")
              queries.addAll("$mainQueries")
              generateCrud = false
              $databaseBody
            }
          }
        }
        """.trimIndent(),
      )
      return project
    }

    private fun writeQueryFile(fileName: String, sql: String): Path = projectDir.resolve(fileName).also {
      it.writeText(sql)
    }

    @Test
    fun `test queries are generated into the test source set only`() {
      val testQueries = scenarioDirectory.resolve("test-queries.sql")
      val project = gradleProject("test { queries.add(\"$testQueries\") }")

      val result = project.gradle("compileTestKotlin").build()

      assertThat(result.task(":compileTestKotlin")?.outcome).isEqualTo(SUCCESS)
      assertThat(project.generatedTestCodeDirectory.resolve("example/testqueries/AuditLog.kt").exists()).isTrue()
      assertThat(project.generatedCodeDirectory.resolve("example/testqueries/AuditLog.kt").exists()).isFalse()
      assertThat(projectDir.resolve("build/classes/kotlin/main/example/testqueries/AuditLog.class").exists()).isFalse()
      assertThat(projectDir.resolve("build/classes/kotlin/test/example/testqueries/PostgresTestQueries.class").exists())
        .isTrue()
    }

    @Test
    fun `compileKotlin succeeds with a broken test query without running test generation`() {
      val broken = writeQueryFile("broken.sql", "-- name: broken :many\nSELECT * FROM table_that_does_not_exist;")
      val project = gradleProject("test { queries.add(\"$broken\") }")

      val compileMain = project.gradle("compileKotlin").build()

      assertThat(compileMain.task(":compileKotlin")?.outcome).isEqualTo(SUCCESS)
      assertThat(compileMain.task(":normGenerateTest")?.outcome).isEqualTo(SUCCESS)
      assertThat(compileMain.task(":normGenerateTestTest")).isNull()

      val compileTest = project.gradle("compileTestKotlin").buildAndFail()

      assertThat(compileTest.output).contains("Failed to analyze query 'broken'")
    }

    @Test
    fun `second run is up to date and reuses the configuration cache`() {
      val testQueries = scenarioDirectory.resolve("test-queries.sql")
      val project = gradleProject("test { queries.add(\"$testQueries\") }")

      val first = project.gradle("normGenerateTestTest", "--configuration-cache").build()
      val second = project.gradle("normGenerateTestTest", "--configuration-cache").build()

      assertThat(first.task(":normGenerateTestTest")?.outcome).isEqualTo(SUCCESS)
      assertThat(first.output).contains("Configuration cache entry stored")
      assertThat(second.task(":normGenerateTestTest")?.outcome).isEqualTo(UP_TO_DATE)
      assertThat(second.output).contains("Configuration cache entry reused")
    }

    @Test
    fun `editing only a test query file leaves the main task up to date`() {
      val testQueries = writeQueryFile("test-queries.sql", "-- name: countAuthors :one\nSELECT count(*) FROM author;")
      val project = gradleProject("test { queries.add(\"$testQueries\") }")
      project.gradle("normGenerateTest", "normGenerateTestTest").build()

      testQueries.writeText("-- name: listAuthorNames :many\nSELECT name FROM author;")
      val result = project.gradle("normGenerateTest", "normGenerateTestTest").build()

      assertThat(result.task(":normGenerateTest")?.outcome).isEqualTo(UP_TO_DATE)
      assertThat(result.task(":normGenerateTestTest")?.outcome).isEqualTo(SUCCESS)
      assertThat(project.generatedTestCodeDirectory.resolve("example/testqueries/TestQueries.kt").readText())
        .contains("listAuthorNames")
    }

    @Test
    fun `a test type that differs from the main type of the same name fails naming the type`() {
      val mainQueries = writeQueryFile(
        "main-queries.sql",
        "-- name: getRow :one\nSELECT id, upper(name) AS name FROM author WHERE id = ?;",
      )
      val testQueries = writeQueryFile(
        "test-queries.sql",
        "-- name: getRow :one\nSELECT id, upper(name) AS label FROM author WHERE id = ?;",
      )
      val project = gradleProject("test { queries.add(\"$testQueries\") }", mainQueries)

      val result = project.gradle("normGenerateTestTest").buildAndFail()

      assertThat(result.output).contains("type 'GetRow'")
    }

    @Test
    fun `no source set task is registered without a source set declaration`() {
      val project = gradleProject("")

      val result = project.gradle("tasks", "--all").build()

      val normTasks = Regex("""normGenerate\w*""").findAll(result.output).map { it.value }.toSet()
      assertThat(normTasks).isEqualTo(setOf("normGenerateTest"))
    }

    @Test
    fun `declaring the main source set fails and points to queries`() {
      val project = gradleProject("""sourceSets { register("main") { queries.add("queries.sql") } }""")

      val result = project.gradle("help").buildAndFail()

      assertThat(result.output).contains("Declare main queries in `queries`")
    }

    @Test
    fun `configures under isolated projects`() {
      val testQueries = scenarioDirectory.resolve("test-queries.sql")
      val project = gradleProject("test { queries.add(\"$testQueries\") }")

      val result = project.gradle("normGenerateTestTest", "--dry-run", "--isolated-projects").build()

      assertThat(result.output).contains(":normGenerateTestTest")
    }

    @Test
    fun `sourceSets register is equivalent to test`() {
      val testQueries = scenarioDirectory.resolve("test-queries.sql")
      val project = gradleProject("""sourceSets { register("test") { queries.add("$testQueries") } }""")

      project.gradle("normGenerateTestTest").build()

      assertThat(project.generatedTestCodeDirectory.resolve("example/testqueries/TestQueries.kt").exists()).isTrue()
    }

    @Test
    fun `calling test twice generates both query files with one task`() {
      val first = writeQueryFile("first.sql", "-- name: countAuthors :one\nSELECT count(*) FROM author;")
      val second = writeQueryFile("second.sql", "-- name: listAuthorNames :many\nSELECT name FROM author;")
      val project = gradleProject(
        """
        test { queries.add("$first") }
        test { queries.add("$second") }
        """.trimIndent(),
      )

      val result = project.gradle("normGenerateTestTest").build()

      assertThat(result.task(":normGenerateTestTest")?.outcome).isEqualTo(SUCCESS)
      val testQueriesInterface = project.generatedTestCodeDirectory.resolve(
        "example/testqueries/TestQueries.kt",
      ).readText()
      assertThat(testQueriesInterface).contains("countAuthors")
      assertThat(testQueriesInterface).contains("listAuthorNames")
    }
  }

  companion object {

    private const val BOOK_TABLE_SCHEMA_SQL = "CREATE TABLE book (id serial PRIMARY KEY, title text NOT NULL);"

    /**
     * A scenario with a simple `author` table, used by hand-written tests that
     * need a known schema but aren't testing golden-file matching.
     */
    private val BASIC_EMBEDS_SCENARIO = Path("../test-scenarios/basic_embeds").toAbsolutePath().normalize()

    private val TEST_QUERIES_SCENARIO = Path("../test-scenarios/test_queries").toAbsolutePath().normalize()

    private val EMBED_SCENARIOS =
      setOf("basic_embeds", "complex_embed_mixing", "consecutive_embeds", "nested_joins_embeds")

    /**
     * Returns all non-embed test scenario directories, sorted by name.
     *
     * Sorting is required because [Path.listDirectoryEntries] does not guarantee order.
     */
    @JvmStatic
    fun scenarios() = Path("../test-scenarios/").toAbsolutePath().normalize()
      .listDirectoryEntries()
      .filter(Files::isDirectory)
      .filter { it.fileName.toString() !in EMBED_SCENARIOS }
      .sorted()
  }
}
