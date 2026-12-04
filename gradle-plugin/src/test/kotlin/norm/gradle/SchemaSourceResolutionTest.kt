package norm.gradle

import assertk.assertThat
import assertk.assertions.isEqualTo
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path

class SchemaSourceResolutionTest {

  @TempDir
  private lateinit var projectDirectory: Path

  @Nested
  inner class PathResolution {

    @Test
    fun `relative path resolves against the project directory`() {
      assertThat(resolveDeclaredPath(projectDirectory.toFile(), "db/schema.sql"))
        .isEqualTo(projectDirectory.resolve("db/schema.sql").toFile())
    }

    @Test
    fun `parent segments are normalized`() {
      assertThat(resolveDeclaredPath(projectDirectory.toFile(), "../shared/./schema.sql"))
        .isEqualTo(projectDirectory.parent.resolve("shared/schema.sql").toFile())
    }

    @Test
    fun `absolute path is returned as declared`() {
      val absolute = projectDirectory.resolve("elsewhere/schema.sql")

      assertThat(resolveDeclaredPath(File("/unrelated"), absolute.toString())).isEqualTo(absolute.toFile())
    }
  }
}
