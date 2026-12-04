import java.time.Duration

plugins {
  `kotlin-conventions`
}

dependencies {
  // Norm runtime (required by generated code)
  implementation(projects.runtime)

  // PostgreSQL JDBC driver
  implementation(libs.postgresql)

  // Testcontainers for real Postgres in Docker
  testImplementation(libs.bundles.testcontainers)
}

// Point test source set to generated code from test-scenarios
sourceSets {
  test {
    kotlin {
      // Include generated code for E2E query tests. Each scenario uses a distinct package to
      // avoid name conflicts between the generated PostgresQueries / Queries classes.
      // all_types uses package `example`; type_mappings uses `example.typemappings`;
      // crud_generation uses `example.crud`; test_queries uses `example.testqueries` for both its main
      // output (`example`) and its test source set output (`example-test`). null_test_parameters uses
      // `example.nulltestparameters`.
      srcDir(layout.settingsDirectory.dir("test-scenarios/all_types/example"))
      srcDir(layout.settingsDirectory.dir("test-scenarios/type_mappings/example"))
      srcDir(layout.settingsDirectory.dir("test-scenarios/crud_generation/example"))
      srcDir(layout.settingsDirectory.dir("test-scenarios/null_test_parameters/example"))
      srcDir(layout.settingsDirectory.dir("test-scenarios/test_queries/example"))
      srcDir(layout.settingsDirectory.dir("test-scenarios/test_queries/example-test"))
      // User-provided adapter source files (CustomMoodAdapter, JsonDataAdapter, etc.)
      // referenced by the generated type_mappings code.
      srcDir(layout.settingsDirectory.dir("test-scenarios/type_mappings/src"))
      // Note: Framework-generated code (test-scenarios-frameworks/) is NOT included as source
      // because it would conflict with the all_types scenario (same package/class names).
      // Framework annotation verification is done via source file inspection instead.
    }
  }
}

tasks.test {
  // E2E tests may take longer than unit tests
  timeout.set(Duration.ofMinutes(5))
  // Disable parallel execution - tests share database state
  systemProperty("junit.jupiter.execution.parallel.enabled", "false")
}
