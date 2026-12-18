package norm.generator

import assertk.all
import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.hasClass
import assertk.assertions.messageContains
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource

class DataSourceNameTest {

  private val bookTable = Table(
    Identifier(name = "book"),
    listOf(
      Column(name = "id", notNull = true, type = Identifier(name = "int4"), table = Identifier(name = "book")),
      Column(name = "title", notNull = true, type = Identifier(name = "text"), table = Identifier(name = "book")),
      Column(name = "genre", notNull = true, type = Identifier(name = "genre"), table = Identifier(name = "book")),
    ),
  )

  private val genre = Enum(name = "genre", vals = listOf("fiction", "poetry"))

  private val catalog = Catalog(listOf(Schema("public", listOf(bookTable), listOf(genre))))

  private val listBooks =
    Query(name = "listBooks", cmd = Command.MANY, text = "SELECT * FROM book", columns = bookTable.columns)

  private fun generateMain(dataSourceName: String?, frameworks: Set<Framework>) =
    generateCode(catalog, listOf(listBooks), "example", frameworks, emptySet(), dataSourceName = dataSourceName)

  private fun generateTest(dataSourceName: String?, framework: Framework) = generateSourceSetCode(
    catalog,
    emptyList(),
    listOf(listBooks.copy(name = "listBooksForTest")),
    "test",
    "example",
    setOf(framework),
    emptySet(),
    dataSourceName = dataSourceName,
  )

  private fun List<GeneratedFile>.byType(typeName: String): String = single {
    it.name == "example/$typeName.kt"
  }.contents

  @Nested
  inner class Micronaut {

    private fun generateMain(dataSourceName: String?) = generateMain(dataSourceName, setOf(Framework.MICRONAUT))

    @Test
    fun `queries inject the connection provider of the named data source`() {
      val queries = generateMain("lake").byType("PostgresQueries")

      assertThat(
        queries,
      ).contains("@Named(\"lake\")\n  private val connectionProvider: TransactionalConnectionProvider,")
    }

    @Test
    fun `factory binds the connection provider to the named data source`() {
      val factory = generateMain("lake").byType("NormConnectionProviderFactory")

      assertThat(factory).all {
        contains("  @Singleton\n  @Named(\"lake\")\n  @Secondary\n")
        contains("@Named(\"lake\") dataSource: DataSource,")
      }
    }

    @Test
    fun `factory exposes the named provider only as TransactionalConnectionProvider`() {
      val factory = generateMain("lake").byType("NormConnectionProviderFactory")

      // A provider also typed as ConnectionProvider would trip the unnamed factory's missingBeans condition and
      // disable it.
      assertThat(factory).all {
        contains("@Bean(typed = [TransactionalConnectionProvider::class])")
        doesNotContain("missingBeans")
      }
    }

    @Test
    fun `source set queries inject the connection provider of the named data source`() {
      val files = generateTest("lake", Framework.MICRONAUT)

      assertThat(files.byType("PostgresTestQueries"))
        .contains("@Named(\"lake\")\n  private val connectionProvider: TransactionalConnectionProvider,")
    }

    @Test
    fun `escapes the name as a Kotlin string literal`() {
      val files = generateMain("a\"b\$c")
      val literal = "@Named(\"a\\\"b\${'\$'}c\")"

      assertThat(files.byType("PostgresQueries")).contains(literal)
      assertThat(files.byType("NormConnectionProviderFactory")).contains("$literal dataSource: DataSource")
    }
  }

  @Nested
  inner class MicronautData {

    private fun generateMain(dataSourceName: String?) = generateMain(dataSourceName, setOf(Framework.MICRONAUT_DATA))

    @Test
    fun `queries inject the connection provider generated for the database`() {
      val queries = generateMain("lake").byType("PostgresQueries")

      assertThat(queries).contains("  connectionProvider: MicronautConnectionProvider,\n")
    }

    @Test
    fun `provider uses the connection operations of the named data source`() {
      val provider = generateMain("lake").byType("MicronautConnectionProvider")

      assertThat(provider).all {
        contains("@Named(\"lake\") private val connectionOperations: ConnectionOperations<Connection>,")
        contains("@Named(\"lake\") private val connectionManager: SynchronousConnectionManager<Connection>,")
      }
    }

    @Test
    fun `provider is exposed only as its own class`() {
      val provider = generateMain("lake").byType("MicronautConnectionProvider")

      // A provider also typed as ConnectionProvider would trip the unnamed provider's missingBeans condition and
      // disable it.
      assertThat(provider).all {
        contains("@Bean(typed = [MicronautConnectionProvider::class])")
        doesNotContain("missingBeans")
      }
    }

    @Test
    fun `source set queries inject the connection provider generated for the database`() {
      val files = generateTest("lake", Framework.MICRONAUT_DATA)

      assertThat(files.byType("PostgresTestQueries")).contains("  connectionProvider: MicronautConnectionProvider,\n")
    }

    @Test
    fun `escapes the name as a Kotlin string literal`() {
      val provider = generateMain("a\"b\$c").byType("MicronautConnectionProvider")

      assertThat(provider).contains("@Named(\"a\\\"b\${'\$'}c\") private val connectionOperations")
    }
  }

  @Nested
  inner class Spring {

    private fun generateMain(dataSourceName: String?) = generateMain(dataSourceName, setOf(Framework.SPRING_DATA))

    @Test
    fun `queries inject the connection provider generated for the database`() {
      val queries = generateMain("lake").byType("PostgresQueries")

      assertThat(queries).contains("  connectionProvider: SpringConnectionProvider,\n")
    }

    @Test
    fun `provider uses the named data source`() {
      val provider = generateMain("lake").byType("SpringConnectionProvider")

      assertThat(provider).contains("@Qualifier(\"lake\") private val dataSource: DataSource)")
    }

    @Test
    fun `provider is a fallback candidate for unqualified ConnectionProvider injection`() {
      val provider = generateMain("lake").byType("SpringConnectionProvider")

      assertThat(provider).contains("\n@Fallback\npublic class SpringConnectionProvider(")
    }

    @Test
    fun `components are named after their fully qualified class names`() {
      val files = generateMain("lake")

      assertThat(files.byType("PostgresQueries")).contains("@Component(\"example.PostgresQueries\")\n")
      assertThat(files.byType("GenreAdapter")).contains("@Component(\"example.GenreAdapter\")\n")
      assertThat(files.byType("SpringConnectionProvider"))
        .contains("@Component(\"example.SpringConnectionProvider\")\n")
    }

    @Test
    fun `source set queries are named after their fully qualified class name`() {
      val testQueries = generateTest("lake", Framework.SPRING_DATA).byType("PostgresTestQueries")

      assertThat(testQueries).all {
        contains("@Component(\"example.PostgresTestQueries\")\n")
        contains("  connectionProvider: SpringConnectionProvider,\n")
      }
    }

    @Test
    fun `components keep their default names without a data source name`() {
      val files = generateMain(null)

      assertThat(files.byType("PostgresQueries")).contains("@Component\npublic class PostgresQueries(")
      assertThat(files.byType("GenreAdapter")).contains("@Component\npublic class GenreAdapter")
    }

    @Test
    fun `escapes the name as a Kotlin string literal`() {
      val provider = generateMain("a\"b\$c").byType("SpringConnectionProvider")

      assertThat(provider).contains("@Qualifier(\"a\\\"b\${'\$'}c\") private val dataSource")
    }
  }

  @Nested
  inner class Rejected {

    @Test
    fun `with more than one framework`() {
      assertFailure { generateMain("lake", setOf(Framework.MICRONAUT_DATA, Framework.SPRING_DATA)) }.all {
        hasClass(IllegalArgumentException::class)
        messageContains("dataSourceName")
        messageContains("MICRONAUT_DATA")
      }
    }

    @Test
    fun `without a framework`() {
      assertFailure { generateMain("lake", emptySet()) }.all {
        hasClass(IllegalArgumentException::class)
        messageContains("dataSourceName")
      }
    }

    @ParameterizedTest
    @ValueSource(strings = ["", " "])
    fun `when blank`(name: String) {
      assertFailure { generateMain(name, setOf(Framework.MICRONAUT)) }.all {
        hasClass(IllegalArgumentException::class)
        messageContains("dataSourceName")
      }
    }

    @ParameterizedTest
    @EnumSource(Framework::class)
    fun `for source set queries when blank`(framework: Framework) {
      assertFailure { generateTest(" ", framework) }.hasClass(IllegalArgumentException::class)
    }
  }
}
