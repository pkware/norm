package norm.generator

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isSameInstanceAs
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.asTypeName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class ReturnTypeTest {

  private val inputValueReference = MemberName(RUNTIME_PACKAGE, "inputValue").reference()

  @Nested
  inner class MapperReturnType {

    @Test
    fun `non-null scalar produces non-null bounded T`() {
      val returnType = ReturnType.Scalar(String::class.asTypeName(), CodeBlock.of("getString(1)"), "name")

      assertThat(returnType.mapperReturnType).isEqualTo(
        TypeVariableName("T", ANY),
      )
    }

    @Test
    fun `nullable scalar produces nullable bounded T`() {
      val returnType = ReturnType.Scalar(
        String::class.asTypeName().copy(nullable = true),
        CodeBlock.of("getString(1)"),
        "name",
      )

      assertThat(returnType.mapperReturnType).isEqualTo(
        TypeVariableName("T", ANY.copy(nullable = true)),
      )
    }

    @Test
    fun `row produces non-null bounded T`() {
      val returnType = ReturnType.Row(ClassName("test", "Person"), emptyList(), emptyList())

      assertThat(returnType.mapperReturnType).isEqualTo(
        TypeVariableName("T", ANY),
      )
    }
  }

  @Nested
  inner class DefaultMapperReference {

    @Test
    fun `scalar uses inputValue`() {
      val returnType = ReturnType.Scalar(String::class.asTypeName(), CodeBlock.of("getString(1)"), "name")

      assertThat(returnType.defaultMapperReference).isEqualTo(inputValueReference)
    }

    @Test
    fun `row without parameters uses inputValue`() {
      val returnType = ReturnType.Row(ClassName("test", "Person"), emptyList(), emptyList())

      assertThat(returnType.defaultMapperReference).isEqualTo(inputValueReference)
    }

    @Test
    fun `row with one parameter uses inputValue`() {
      val returnType = ReturnType.Row(
        ClassName("test", "Person"),
        listOf(CodeBlock.of("getString(1)")),
        listOf(ParameterSpec.builder("name", String::class).build()),
      )

      assertThat(returnType.defaultMapperReference).isEqualTo(inputValueReference)
    }

    @Test
    fun `row with two parameters uses its constructor`() {
      val className = ClassName("test", "Person")
      val returnType = ReturnType.Row(
        className,
        listOf(CodeBlock.of("getString(1)"), CodeBlock.of("getString(2)")),
        listOf(
          ParameterSpec.builder("name", String::class).build(),
          ParameterSpec.builder("email", String::class).build(),
        ),
      )

      assertThat(returnType.defaultMapperReference).isEqualTo(className.constructorReference())
    }

    @Test
    fun `row with many parameters uses its constructor`() {
      val className = ClassName("test", "Person")
      val parameters = (1..5).map {
        ParameterSpec.builder("col$it", String::class).build()
      }
      val reads = (1..5).map {
        CodeBlock.of("getString($it)")
      }

      val returnType = ReturnType.Row(className, reads, parameters)

      assertThat(returnType.defaultMapperReference).isEqualTo(className.constructorReference())
    }
  }

  @Nested
  inner class RequireMapped {

    @Test
    fun `scalar and row narrow to themselves`() {
      val scalar = ReturnType.Scalar(String::class.asTypeName(), CodeBlock.of("getString(1)"), "name")
      val row = ReturnType.Row(ClassName("test", "Person"), emptyList(), emptyList())

      assertThat(scalar.requireMapped(Command.ONE)).isSameInstanceAs(scalar)
      assertThat(row.requireMapped(Command.MANY)).isSameInstanceAs(row)
    }

    @Test
    fun `no rows is rejected with the command in the message`() {
      assertFailure { ReturnType.NoRows.requireMapped(Command.MANY) }
        .isInstanceOf(IllegalArgumentException::class)
        .hasMessage("A DML statement marked as :many doesn't return anything")
    }
  }

  @Nested
  inner class MapperParameter {

    @Test
    fun `scalar keeps the column name as the lambda parameter name`() {
      val returnType = ReturnType.Scalar(String::class.asTypeName(), CodeBlock.of("getString(1)"), "name")

      assertThat(returnType.mapperParameter.toString()).isEqualTo("mapper: (name: kotlin.String) -> T")
    }
  }
}
