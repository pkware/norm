package norm.generator

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.INT_ARRAY
import com.squareup.kotlinpoet.ITERABLE
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.jvm.throws
import java.sql.SQLException

/**
 * Creates the builder for a method named after [statement], declaring `SQLException` for every command except `:many`.
 */
internal fun baseFunction(statement: SqlStatement): FunSpec.Builder {
  val function = FunSpec.builder(statement.name)

  if (statement.command != Command.MANY) {
    function.throws(SQLException::class)
  }
  return function
}

/**
 * Creates the builder for the query method of [statement], with the statement's parameters and result type.
 *
 * @throws IllegalArgumentException if the statement's command returns rows and the statement has no result columns.
 */
@Throws(IllegalArgumentException::class)
internal fun sqlFunction(statement: SqlStatement): FunSpec.Builder {
  val function = baseFunction(statement)

  val optionalIndices = statement.optionalParameterIndices.toSet()
  for (index in statement.parameters.indices) {
    val parameterName = statement.getParameterName(index)
    val columnType = statement.parameterTypes[index]
    val parameterType = if (index in optionalIndices) {
      COLUMN_VALUE_CLASS_NAME.parameterizedBy(columnType)
    } else {
      columnType
    }
    function.addParameter(parameterName, parameterType)
  }

  val command = statement.command
  function.returns(command.applyTo { statement.resultRowShape.requireMapped(command).rowType })

  return function
}

/**
 * Extends [sqlFunction] with a type variable for the mapped row and a trailing [MAPPER_PARAMETER_NAME] lambda that
 * produces it.
 */
internal fun mapperFunction(statement: SqlStatement): FunSpec.Builder {
  val resultRow = statement.resultRowShape.requireMapped(statement.command)
  val mapperReturnType = resultRow.mapperReturnType
  return sqlFunction(statement)
    .addTypeVariable(mapperReturnType)
    .returns(statement.command.applyTo { mapperReturnType })
    .addParameter(resultRow.mapperParameter)
}

/**
 * Creates the `<name>Dynamically` method of [statement], which takes a mapper and returns a `Query` of the mapped row.
 */
internal fun dynamicFunction(statement: SqlStatement): FunSpec.Builder {
  val resultRow = statement.resultRowShape.requireMapped(statement.command)
  val mapperReturnType = resultRow.mapperReturnType
  return FunSpec.builder("${statement.name}Dynamically")
    .addTypeVariable(mapperReturnType)
    .addParameter(resultRow.mapperParameter)
    .returns(Command.NORM_QUERY.parameterizedBy(mapperReturnType))
}

/**
 * Adds one lambda parameter per entry of [SqlStatement.parameters] that extracts the parameter's value from an
 * [inputType]. Parameters in [SqlStatement.optionalParameterIndices] take a nullable lambda.
 */
private fun FunSpec.Builder.addParameterExtractors(statement: SqlStatement, inputType: TypeVariableName) {
  val optionalIndices = statement.optionalParameterIndices.toSet()
  for (index in statement.parameters.indices) {
    val lambda = LambdaTypeName.get(
      parameters = arrayOf(ParameterSpec.unnamed(inputType)),
      returnType = statement.parameterTypes[index],
    )
    val parameterType = if (index in optionalIndices) lambda.copy(nullable = true) else lambda
    addParameter(statement.getParameterName(index), parameterType)
  }
}

/**
 * `:exec` and `:execrows` batch methods take a `stream` of inputs and return one update count per element.
 *
 * Extractor lambdas read each parameter from an input.
 */
internal fun batchFunction(statement: SqlStatement): FunSpec.Builder = baseFunction(statement).apply {
  val t = TypeVariableName("Input", ANY)
  addTypeVariable(t)
  returns(INT_ARRAY)
  addParameter("stream", ITERABLE.parameterizedBy(t))

  addParameterExtractors(statement, t)

  addParameter("batchSize", INT)
}

/**
 * The batch method of a synthesized INSERT maps each generated-key row through [MAPPER_PARAMETER_NAME] and returns
 * the mapped rows as a `List`.
 */
internal fun batchWithReturnFunction(statement: SqlStatement): FunSpec.Builder {
  val inputType = TypeVariableName("Input", ANY)
  val resultRow = statement.resultRowShape.requireMapped(statement.command)
  val mapperReturnType = resultRow.mapperReturnType

  return baseFunction(statement).apply {
    addTypeVariable(inputType)
    addTypeVariable(mapperReturnType)
    addParameter("stream", ITERABLE.parameterizedBy(inputType))

    addParameterExtractors(statement, inputType)

    addParameter(resultRow.mapperParameter)

    addParameter("batchSize", INT)
    returns(LIST.parameterizedBy(mapperReturnType))
  }
}

/**
 * The runtime type `ColumnValue` wraps the parameter of an overridable-default INSERT column (see
 * [SqlStatement.optionalParameterIndices]).
 */
internal val COLUMN_VALUE_CLASS_NAME = ClassName(RUNTIME_PACKAGE, "ColumnValue")

/** `ColumnValue.Default` is the runtime singleton that selects the column's own `DEFAULT`. */
internal val COLUMN_VALUE_DEFAULT_CLASS_NAME = COLUMN_VALUE_CLASS_NAME.nestedClass("Default")

/** `ColumnValue.Set` carries an explicit value to bind. */
internal val COLUMN_VALUE_SET_CLASS_NAME = COLUMN_VALUE_CLASS_NAME.nestedClass("Set")

/** Names the parameter that receives the lambda mapping a result row to the type the method returns. */
internal const val MAPPER_PARAMETER_NAME = "mapper"
