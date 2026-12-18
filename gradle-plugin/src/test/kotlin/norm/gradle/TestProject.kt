package norm.gradle

import org.gradle.testkit.runner.GradleRunner
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Properties
import kotlin.io.path.exists
import kotlin.io.path.inputStream
import kotlin.io.path.isRegularFile
import kotlin.io.path.writeText

/**
 * Minimal `author` table DDL shared by tests that need a known, simple schema without exercising any
 * particular SQL feature.
 */
internal const val AUTHOR_TABLE_SCHEMA_SQL: String =
  "CREATE TABLE author (id serial PRIMARY KEY, name text NOT NULL);"

/**
 * Sets up a Gradle test project configured to use the Norm plugin with a specific scenario.
 *
 * The project uses Gradle's composite build feature to substitute the published `runtime` artifact
 * with the local project, enabling tests to run against unpublished changes.
 */
class TestProject(private val projectDir: Path, private val scenarioDirectory: Path) {

  val buildFile: Path = projectDir.resolve("build.gradle.kts")

  /**
   * Output directory of the main generation task for the database `Test` that [setup] declares.
   */
  val generatedCodeDirectory: Path
    get() = generatedCodeDirectory("Test")

  /**
   * Output directory of the `test` source set's generation task for the database `Test` that [setup] declares.
   */
  val generatedTestCodeDirectory: Path
    get() = projectDir.resolve("build").resolve("${NormPlugin.NORM_GENERATED_CODE}-test").resolve("Test")

  /**
   * Output directory of the main generation task for the database named [databaseName].
   */
  fun generatedCodeDirectory(databaseName: String): Path =
    projectDir.resolve("build").resolve(NormPlugin.NORM_GENERATED_CODE).resolve(databaseName)

  /**
   * Sets up both settings.gradle.kts and build.gradle.kts for a standard scenario test.
   *
   * Reads optional `norm.properties` from the scenario directory for per-scenario configuration.
   * Supported properties:
   * - `generateCrud=true` — enables CRUD method generation.
   * - `dataSourceName=<name>` — sets the database's `dataSourceName`.
   * - `typeMapping.type.<postgresType>=<kotlinType>:<adapterType>` — type-level override.
   * - `typeMapping.column.<table>.<column>=<kotlinType>:<adapterType>` — column-level override.
   *
   * When the scenario directory holds a `test-queries.sql`, its queries are declared for the `test` source set.
   *
   * When type mappings are present, user adapter source files from the scenario's `src/` directory
   * are copied into the test project's `src/main/kotlin/`.
   *
   * @param frameworks Optional set of framework names to enable. If empty, no frameworks are configured.
   */
  fun setup(frameworks: Set<String> = emptySet()) {
    setupSettingsOnly()

    val scenarioProperties = loadScenarioProperties()

    val frameworkImport = if (frameworks.isNotEmpty()) {
      "import norm.generator.Framework\n\n"
    } else {
      ""
    }

    val frameworksConfigBlock = if (frameworks.isNotEmpty()) {
      "frameworks.addAll(${frameworks.joinToString(", ") { "Framework.$it" }})"
    } else {
      ""
    }

    val generateCrud = scenarioProperties.getProperty("generateCrud", "false").toBoolean()
    val generateCrudBlock = "generateCrud = $generateCrud"

    val typeMappingsBlock = buildTypeMappingsBlock(scenarioProperties)

    val dataSourceNameBlock = scenarioProperties.getProperty("dataSourceName")?.let { "dataSourceName = \"$it\"" } ?: ""

    val testQueriesFile = scenarioDirectory.resolve("test-queries.sql")
    val hasTestQueries = testQueriesFile.exists()
    val testQueriesBlock = if (hasTestQueries) {
      "test { queries.add(\"${testQueriesFile.normalize().toAbsolutePath()}\") }"
    } else {
      ""
    }
    // The generated test sources contain no test classes, and `build` fails on a test task that finds none.
    val testTaskBlock = if (hasTestQueries) "tasks.test { failOnNoDiscoveredTests = false }" else ""

    val buildFileContent = """
      ${frameworkImport}plugins {
        kotlin("jvm")
        id("com.pkware.norm")
      }

      norm {
        databases {
          create("Test") {
            packageName = "${scenarioProperties.getProperty("packageName", "example")}"
            schemas.addAll("${scenarioDirectory.resolve("schema.sql").normalize().toAbsolutePath()}")
            queries.addAll("${scenarioDirectory.resolve("queries.sql").normalize().toAbsolutePath()}")
            $frameworksConfigBlock
            $generateCrudBlock
            $dataSourceNameBlock
            $typeMappingsBlock
            $testQueriesBlock
          }
        }
      }

      kotlin {
        compilerOptions {
          allWarningsAsErrors = true
        }
      }

      $testTaskBlock
    """.trimIndent()
    buildFile.writeText(buildFileContent)

    // Copy user source files from scenario's src/ directory into the test project
    copyUserSources()
  }

  /**
   * Loads scenario-specific configuration from `norm.properties` if it exists.
   */
  private fun loadScenarioProperties(): Properties {
    val propsFile = scenarioDirectory.resolve("norm.properties")
    return Properties().apply {
      if (propsFile.exists()) {
        propsFile.inputStream().use { load(it) }
      }
    }
  }

  /**
   * Builds the `typeMappings { }` DSL block from scenario properties, or returns an empty string.
   */
  private fun buildTypeMappingsBlock(properties: Properties): String {
    val mappingLines = mutableListOf<String>()
    for ((key, value) in properties) {
      val keyStr = key.toString()
      val valueStr = value.toString()
      if (!keyStr.startsWith("typeMapping.")) continue
      val parts = valueStr.split(":")
      require(parts.size == 2) { "Invalid type mapping value: $valueStr" }
      val (kotlinType, adapterType) = parts

      if (keyStr.startsWith("typeMapping.type.")) {
        val postgresType = keyStr.removePrefix("typeMapping.type.")
        mappingLines.add("""type("$postgresType") mapTo "$kotlinType" using "$adapterType"""")
      } else if (keyStr.startsWith("typeMapping.column.")) {
        val remainder = keyStr.removePrefix("typeMapping.column.")
        val dotIndex = remainder.indexOf('.')
        require(dotIndex > 0) { "Invalid column mapping key: $keyStr" }
        val table = remainder.substring(0, dotIndex)
        val column = remainder.substring(dotIndex + 1)
        mappingLines.add("""column("$table", "$column") mapTo "$kotlinType" using "$adapterType"""")
      }
    }
    if (mappingLines.isEmpty()) return ""
    return buildString {
      appendLine("typeMappings {")
      for (line in mappingLines.sorted()) {
        appendLine("              $line")
      }
      append("            }")
    }
  }

  /**
   * Copies user-provided source files from the scenario's `src/` directory into the test project.
   *
   * These are files like adapter implementations that must be present for the generated code to compile.
   */
  private fun copyUserSources() {
    val scenarioSrcDir = scenarioDirectory.resolve("src")
    if (!scenarioSrcDir.exists()) return

    val targetDir = projectDir.resolve("src/main/kotlin")
    Files.walk(scenarioSrcDir).use { stream ->
      stream.filter { it.isRegularFile() }.forEach { sourceFile ->
        val relativePath = scenarioSrcDir.relativize(sourceFile)
        val targetFile = targetDir.resolve(relativePath)
        targetFile.parent.toFile().mkdirs()
        Files.copy(sourceFile, targetFile, StandardCopyOption.REPLACE_EXISTING)
      }
    }
  }

  /**
   * Sets up only settings.gradle.kts, for tests that need custom build.gradle.kts content.
   */
  fun setupSettingsOnly() {
    val includePath = ROOT_NORM_PROJECT_PATH.toString().replace('\\', '/')
    val settingsContent = """
      rootProject.name = "norm-test-project"

      // Include the parent Norm build to substitute runtime dependency with local project
      includeBuild("$includePath")

      pluginManagement {
        repositories {
          mavenCentral()
          gradlePluginPortal()
        }
      }

      dependencyResolutionManagement {
        repositories {
          mavenCentral()
        }
      }
    """.trimIndent()
    projectDir.resolve("settings.gradle.kts").writeText(settingsContent)
  }

  fun gradle(vararg tasks: String): GradleRunner = gradleRunner(projectDir, *tasks)

  companion object {
    val ROOT_NORM_PROJECT_PATH: Path = Path.of("..").normalize().toAbsolutePath()

    /**
     * Shared JUnit `@ResourceLock` key for test classes whose TestKit builds `includeBuild` the Norm
     * root project. Every such build recompiles the shared `buildSrc` project; running two of these
     * builds at the same time races on `buildSrc`'s incremental compilation caches and intermittently
     * fails with `Could not close incremental caches`. Test classes that use [TestProject] or otherwise
     * `includeBuild` the Norm root must apply `@ResourceLock(COMPOSITE_BUILD_RESOURCE_LOCK)` at the class
     * level so JUnit's parallel test executor serializes them against each other, in addition to
     * `@Execution(ExecutionMode.SAME_THREAD)` to serialize their own test methods internally.
     */
    const val COMPOSITE_BUILD_RESOURCE_LOCK: String = "norm-composite-build"

    /**
     * Builds a [GradleRunner] against [projectDir] with the arguments and plugin classpath every test in
     * this module needs. Shared so that tests which manage their own project directory without a
     * [TestProject] instance don't each declare their own, identical builder.
     */
    fun gradleRunner(projectDir: Path, vararg tasks: String): GradleRunner = GradleRunner.create()
      .withProjectDir(projectDir.toFile())
      .withArguments(*tasks)
      .withPluginClasspath()
      .forwardOutput()
  }
}
