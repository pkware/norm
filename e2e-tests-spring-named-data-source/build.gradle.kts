plugins {
  `kotlin-conventions`
  alias(libs.plugins.spring.kotlin)
}

dependencies {
  // Supplies the versions of the Spring Framework modules.
  implementation(platform(libs.spring.boot.bom))
  testImplementation(platform(libs.spring.boot.bom))

  implementation(projects.runtime)
  implementation(libs.spring.context)
  implementation(libs.spring.jdbc)

  // Spring resolves the defaults of Kotlin constructor parameters through kotlin-reflect.
  runtimeOnly(kotlin("reflect"))
  runtimeOnly(libs.postgresql)

  testImplementation(libs.bundles.testcontainers)
}

// One database on the primary data source and one on the data source qualified as `lake`.
sourceSets {
  main {
    kotlin {
      srcDir(layout.settingsDirectory.dir("test-scenarios-frameworks/comprehensive/spring"))
      srcDir(layout.settingsDirectory.dir("test-scenarios-frameworks/named_data_source/spring"))
    }
  }
  test {
    kotlin {
      srcDir(layout.settingsDirectory.dir("test-scenarios-frameworks/named_data_source/spring-test"))
    }
  }
}
