package norm.generator

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.hasSize
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeSpec
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class ImplementationBuilderManyTest {

  private fun implementationOf(statement: SqlStatement): TypeSpec =
    TypeSpec.classBuilder("Test").apply { addSqlStatementImplementationMethod(statement) }.build()

  private fun TypeSpec.function(name: String, predicate: (FunSpec) -> Boolean): FunSpec =
    funSpecs.single { it.name == name && predicate(it) }

  private fun TypeSpec.render(): String = FileSpec.builder("test", "Test").addType(this).build().toString()

  @Nested
  inner class Parameterless {
    private val implementation = implementationOf(
      createStatement(
        sql = "SELECT id FROM author",
        cmd = Command.MANY,
        name = "listAuthors",
        columns = listOf(column("id", type = "int4")),
      ),
    )

    private val manyFunction = implementation.function("listAuthors") { KModifier.OVERRIDE in it.modifiers }
    private val dynamicFunction = implementation.function("listAuthorsDynamically") { true }
    private val privateFunction = implementation.function("listAuthors") { KModifier.PRIVATE in it.modifiers }

    @Test
    fun `many variant calls queryMany with the row reader and no binder`() {
      val body = manyFunction.body.toString()

      assertThat(body).contains("val sql = \"SELECT id FROM author\"")
      assertThat(body).contains("return driver.queryMany(sql, rowReader)")
    }

    @Test
    fun `dynamic variant declares its own sql and calls dynamic with the row reader`() {
      val body = dynamicFunction.body.toString()

      assertThat(body).contains("val sql = \"SELECT id FROM author\"")
      assertThat(body).contains("return driver.dynamic(sql, rowReader)")
    }

    @Test
    fun `both variants read rows through the one private function`() {
      assertThat(manyFunction.body.toString()).contains("listAuthors(this, mapper)")
      assertThat(dynamicFunction.body.toString()).contains("listAuthors(this, mapper)")
      assertThat(privateFunction.parameters.map { it.name }).isEqualTo(listOf("resultSet", "mapper"))
      assertThat(privateFunction.parameters.first().type.toString()).isEqualTo("java.sql.ResultSet")
      assertThat(privateFunction.body.toString()).contains("mapper(")
      assertThat(manyFunction.body.toString()).doesNotContain("mapper(")
      assertThat(dynamicFunction.body.toString()).doesNotContain("mapper(")
    }

    @Test
    fun `no generated function takes a processor or declares a Return type variable`() {
      val rendered = implementation.render()

      assertThat(rendered).doesNotContain("ManyProcessor")
      assertThat(rendered).doesNotContain("processor")
      assertThat(implementation.funSpecs.flatMap { it.typeVariables }.map { it.name }.distinct())
        .isEqualTo(listOf("T"))
    }
  }

  @Nested
  inner class Parameterized {
    private val implementation = implementationOf(
      createStatement(
        sql = "SELECT id FROM author WHERE name = ?",
        cmd = Command.MANY,
        name = "findAuthors",
        columns = listOf(column("id", type = "int4")),
        params = listOf(Parameter(1, column("name", type = "text"))),
      ),
    )

    @Test
    fun `many variant calls queryMany with a binder and an inline row reader`() {
      assertThat(implementation.funSpecs).hasSize(1)
      val function = implementation.funSpecs.single()
      val body = function.body.toString()

      assertThat(function.modifiers).contains(KModifier.OVERRIDE)
      assertThat(body).contains("val rowReader")
      assertThat(body).contains("return driver.queryMany(sql, rowReader) {")
      assertThat(body).contains("setString(1, name)")
    }

    @Test
    fun `no dynamic or private function is generated`() {
      assertThat(implementation.funSpecs.firstOrNull { it.name == "findAuthorsDynamically" }).isNull()
      assertThat(implementation.funSpecs.firstOrNull { KModifier.PRIVATE in it.modifiers }).isNull()
      assertThat(implementation.render()).doesNotContain("processor")
    }
  }

  @Nested
  inner class QueryNamedAsScopeFunction {

    @Test
    fun `row reader maps through an explicit receiver so a query named with or run cannot shadow the scope function`() {
      for (name in listOf("with", "run")) {
        val implementation = implementationOf(
          createStatement(
            sql = "SELECT id FROM author",
            cmd = Command.MANY,
            name = name,
            columns = listOf(column("id", type = "int4")),
          ),
        )

        val body = implementation.function(name) { KModifier.PRIVATE in it.modifiers }.body.toString()

        assertThat(body).contains("resultSet.run {")
        assertThat(body).doesNotContain("with(")
      }
    }
  }
}
