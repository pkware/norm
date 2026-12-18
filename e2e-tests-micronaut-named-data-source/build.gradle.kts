plugins {
  `kotlin-conventions`
  alias(libs.plugins.ksp)
}

dependencies {
  implementation(projects.runtime)
  implementation(libs.postgresql)
  implementation(libs.micronaut.inject)
  implementation(libs.micronaut.data.tx.jdbc)
  implementation(libs.micronaut.hikari)

  ksp(libs.micronaut.inject.kotlin)
  kspTest(libs.micronaut.inject.kotlin)

  testImplementation(libs.bundles.testcontainers)
}

// One database on the default data source and one on `datasources.lake`.
sourceSets {
  main {
    kotlin {
      srcDir(layout.settingsDirectory.dir("test-scenarios-frameworks/comprehensive/micronaut"))
      srcDir(layout.settingsDirectory.dir("test-scenarios-frameworks/named_data_source/micronaut"))
    }
  }
  test {
    kotlin {
      srcDir(layout.settingsDirectory.dir("test-scenarios-frameworks/named_data_source/micronaut-test"))
    }
  }
}
