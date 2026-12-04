package com.pkware.gradle

import com.vanniktech.maven.publish.GradlePlugin
import com.vanniktech.maven.publish.JavaLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.apply
import org.gradle.kotlin.dsl.configure

/**
 * Configures a module to publish to Maven Central via the vanniktech maven-publish plugin.
 *
 * Plain Kotlin libraries publish an empty javadoc jar (their public API is Kotlin). The
 * `java-gradle-plugin` module publishes via the [GradlePlugin] platform, which covers both the
 * plugin artifact and its auto-generated plugin-marker publication. Signing is applied only on CI.
 *
 * The POM name and description default to the project name and can be overridden with the
 * `POM_NAME` and `POM_DESCRIPTION` Gradle properties.
 */
class PublishConventionPlugin : Plugin<Project> {
  override fun apply(target: Project): Unit = target.run {
    apply(plugin = "com.vanniktech.maven.publish.base")

    configure<MavenPublishBaseExtension> {
      if (plugins.hasPlugin("java-gradle-plugin")) {
        configure(GradlePlugin(javadocJar = JavadocJar.Empty(), sourcesJar = SourcesJar.Sources()))
      } else {
        configure(JavaLibrary(javadocJar = JavadocJar.Empty(), sourcesJar = SourcesJar.Sources()))
      }
      coordinates(group.toString(), name, version.toString())
      publishToMavenCentral(automaticRelease = true)
      if (System.getenv().containsKey("CI")) {
        signAllPublications()
      }
      pom {
        name.set(providers.gradleProperty("POM_NAME").getOrElse(this@run.name))
        description.set(providers.gradleProperty("POM_DESCRIPTION").getOrElse(this@run.name))
        url.set("https://github.com/pkware/norm")

        organization {
          name.convention("PKWARE, Inc.")
          url.convention("https://www.pkware.com")
        }
        developers {
          developer {
            id.set("all")
            name.set("PKWARE, Inc.")
          }
        }
        scm {
          connection.set("scm:git:git://github.com/pkware/norm.git")
          developerConnection.set("scm:git:ssh://github.com/pkware/norm.git")
          url.set("https://github.com/pkware/norm")
        }
        licenses {
          license {
            name.set("MIT License")
            distribution.set("repo")
            url.set("https://github.com/pkware/norm/blob/main/LICENSE")
          }
        }
      }
    }
  }
}
