package norm.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.getByName
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.support.uppercaseFirstChar
import org.jetbrains.kotlin.gradle.dsl.KotlinProjectExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSet
import org.jetbrains.kotlin.gradle.plugin.KotlinSourceSetContainer

/**
 * Gradle build plugin for generating Kotlin code from SQL using Norm.
 *
 * For each configured database, registers a `normGenerate<Name>` task that:
 * 1. Starts a PostgreSQL container via Testcontainers
 * 2. Applies schema files to create the database structure
 * 3. Uses JDBC metadata to analyze queries and introspect the schema
 * 4. Generates type-safe Kotlin code
 *
 * Docker must be installed and running.
 */
public class NormPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = target.run {
    configurations.create("norm") {
      isCanBeConsumed = false
      isCanBeResolved = true
    }

    val norm = extensions.create(
      NormExtension::class.java,
      "norm",
      NormExtensionImplementation::class.java,
      this,
    )

    val kotlinSourceSets = project.extensions.getByName<KotlinProjectExtension>("kotlin").sourceSets
    val mainSourceSet: KotlinSourceSet = kotlinSourceSets.getByName("main")

    norm.databases.all {
      postgresVersion.convention("18-alpine")
      generateCrud.convention(true)
      typeMappings.convention(emptyList())

      val generateTask = tasks.register<NormGenerateTask>(
        "normGenerate${name.uppercaseFirstChar()}",
        this,
      )

      IdeIntegration.registerGeneratedSources(mainSourceSet, generateTask)

      val database = this
      sourceSets.all {
        val databaseSourceSet = this
        require(databaseSourceSet.name != "main") {
          "Norm: Database '${database.name}' declares source set 'main'. Declare main queries in `queries`."
        }
        val sourceSetTask = tasks.register<NormGenerateSourceSetTask>(
          "normGenerate${databaseSourceSet.name.uppercaseFirstChar()}${database.name.uppercaseFirstChar()}",
          database,
          databaseSourceSet,
        )
        kotlinSourceSets.matching { it.name == databaseSourceSet.name }.all {
          IdeIntegration.registerGeneratedSources(this, sourceSetTask)
        }
      }
    }

    IdeIntegration.configureGenerationOnIdeSync(project, norm.generateOnIdeSync)

    // Add the runtime dependency to the project
    val sourceSetApiConfigName =
      extensions.getByType<KotlinSourceSetContainer>().sourceSets.getByName("main").apiConfigurationName
    configurations.getByName(
      sourceSetApiConfigName,
    ).dependencies.add(project.dependencies.create("com.pkware.norm:runtime:$BUILD_VERSION"))
  }

  /**
   * Constants you might find useful.
   */
  public companion object {
    /**
     * Parent of the per-database directories, relative to the build directory, in which Norm generates main code.
     */
    public const val NORM_GENERATED_CODE: String = "generated/norm"
    internal const val NORM_GROUP: String = "norm"
  }
}
