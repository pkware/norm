package norm.generator

import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.INT_ARRAY
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.TypeSpec
import java.sql.PreparedStatement
import java.sql.ResultSet

/**
 * Adds implementation method(s) for the given SQL statement to the receiver `class` builder.
 */
internal fun TypeSpec.Builder.addSqlStatementImplementationMethod(statement: SqlStatement) {
  when (statement.command) {
    Command.ONE -> {
      addOneImplementation(statement)
      val batchSql = statement.batchSql
      if (batchSql != null) {
        addFunction(buildBatchWithReturn(statement, batchSql))
      }
    }
    Command.MANY -> addManyImplementation(statement)
    Command.EXEC_ROWS, Command.EXEC -> addExecImplementation(statement)
  }
}

/**
 * Generates the implementation for a `:one` query.
 *
 * These queries return exactly one result row, mapped via the provided mapper function.
 */
private fun TypeSpec.Builder.addOneImplementation(statement: SqlStatement) {
  val function = mapperFunction(statement).apply {
    addModifiers(KModifier.OVERRIDE)
    if (statement.optionalParameterIndices.isEmpty()) {
      addStatement("val sql = %S", statement.sql)
    } else {
      addDynamicInsertSqlDeclaration(statement, statement.sql) { parameterIndex ->
        CodeBlock.of("%N is %T", statement.getParameterName(parameterIndex), COLUMN_VALUE_SET_CLASS_NAME)
      }
    }
    buildOne(statement)
  }
  addFunction(function.build())
}

/**
 * Generates the implementation for a `:many` query.
 *
 * The `Many` method calls `driver.queryMany`. A dynamic-eligible query also gets a `Query` method that calls
 * `driver.dynamic`, and both methods map rows through one private function named after the query.
 */
private fun TypeSpec.Builder.addManyImplementation(statement: SqlStatement) {
  val resultRow = statement.resultRowShape.requireMapped(statement.command)
  if (statement.canBeDynamic) addFunction(buildRowMapperFunction(statement, resultRow))
  val manyFunction = mapperFunction(statement)
    .addModifiers(KModifier.OVERRIDE)
    .addStatement("val sql = %S", statement.sql)
    .addManyRowReader(statement, resultRow)
    .apply {
      if (statement.parameterBindings.isNotEmpty()) {
        beginControlFlow("return driver.queryMany(sql, rowReader) {")
        for (block in bindStatements(statement)) addCode("%L\n", block)
        endControlFlow()
      } else {
        addStatement("return driver.queryMany(sql, rowReader)")
      }
    }
    .build()
  addFunction(manyFunction)
  if (statement.canBeDynamic) {
    val dynamicFunction = dynamicFunction(statement)
      .addModifiers(KModifier.OVERRIDE)
      .addStatement("val sql = %S", statement.sql)
      .addManyRowReader(statement, resultRow)
      .addStatement("return driver.dynamic(sql, rowReader)")
      .build()
    addFunction(dynamicFunction)
  }
}

/**
 * Builds the private function that maps the current row of a `resultSet` through the mapper of a dynamic-eligible
 * `:many` query.
 */
private fun buildRowMapperFunction(statement: SqlStatement, resultRow: ReturnType.Mapped): FunSpec = FunSpec
  .builder(statement.name)
  .addModifiers(KModifier.PRIVATE)
  .addTypeVariable(resultRow.mapperReturnType)
  .addParameter(RESULT_SET_PARAMETER_NAME, ResultSet::class)
  .addParameter(resultRow.mapperParameter)
  .returns(resultRow.mapperReturnType)
  .beginControlFlow("return %N.run", RESULT_SET_PARAMETER_NAME)
  .addCode("%L\n", mapperInvocation(resultRow.reads))
  .endControlFlow()
  .build()

/**
 * Declares the `rowReader` local of a `:many` query, delegating to [buildRowMapperFunction] when the query has a
 * dynamic variant.
 */
private fun FunSpec.Builder.addManyRowReader(statement: SqlStatement, resultRow: ReturnType.Mapped): FunSpec.Builder =
  apply {
    if (statement.canBeDynamic) {
      beginControlFlow("val rowReader: %T.() -> %T = {", ResultSet::class, resultRow.mapperReturnType)
      addStatement("%N(this, %N)", statement.name, MAPPER_PARAMETER_NAME)
      endControlFlow()
    } else {
      addRowReader(resultRow)
    }
  }

/**
 * Generates the implementation for an `:exec` or `:execrows` query.
 *
 * These queries execute DML and return nothing or the number of affected rows.
 * If the statement can be batched, also generates a batch variant.
 */
private fun TypeSpec.Builder.addExecImplementation(statement: SqlStatement) {
  val function = sqlFunction(statement).apply {
    addModifiers(KModifier.OVERRIDE)
    addStatement("val sql = %S", statement.sql)
    if (statement.command == Command.EXEC_ROWS) buildExecRows(statement) else buildExec(statement)
  }
  addFunction(function.build())

  if (statement.canBeBatched) {
    addFunction(buildBatch(statement))
  }
}

/**
 * Builds a function that returns exactly 1, non-null result.
 *
 * The query author is in the best position to determine if a query is capable of returning no or some results.
 * The caller in Java shouldn't have to think about that.
 * Accordingly, we make `:one` queries be exact and `:many` queries flexible on return number.
 */
private fun FunSpec.Builder.buildOne(statement: SqlStatement) {
  addRowReader(statement.resultRowShape.requireMapped(statement.command))

  if (statement.optionalParameterIndices.isNotEmpty()) {
    beginControlFlow("return driver.queryOne(sql, rowReader) {")
    for (block in requiredBindStatements(statement)) addCode("%L\n", block)
    addStatement("var nextParameterIndex = %L", statement.parameters.size - statement.optionalParameterIndices.size)
    val optionalBindings = optionalBindings(statement)
    for (parameterIndex in statement.optionalParameterIndices) {
      val parameterName = statement.getParameterName(parameterIndex)
      val indexReference = "${parameterName}Index"
      bindOptional(
        condition = CodeBlock.of("%N is %T", parameterName, COLUMN_VALUE_SET_CLASS_NAME),
        mappable = optionalBindings.getValue(parameterIndex).mappable,
        indexReference = indexReference,
        value = CodeBlock.of("%N.value", parameterName),
      ) {
        addStatement("nextParameterIndex += 1")
        addStatement("val %N = nextParameterIndex", indexReference)
      }
    }
    endControlFlow()
  } else if (statement.parameterBindings.isNotEmpty()) {
    beginControlFlow("return driver.queryOne(sql, rowReader) {")
    for (block in bindStatements(statement)) addCode("%L\n", block)
    endControlFlow()
  } else {
    addStatement("return driver.queryOne(sql, rowReader)")
  }
}

private fun FunSpec.Builder.buildExecRows(statement: SqlStatement) {
  if (statement.parameterBindings.isNotEmpty()) {
    beginControlFlow("return driver.executeRows(sql) {")
    for (block in bindStatements(statement)) addCode("%L\n", block)
    endControlFlow()
  } else {
    addStatement("return driver.executeRows(sql)")
  }
}

private fun FunSpec.Builder.buildExec(statement: SqlStatement) {
  if (statement.parameterBindings.isNotEmpty()) {
    beginControlFlow("driver.execute(sql) {")
    for (block in bindStatements(statement)) addCode("%L\n", block)
    addCode("execute()\n")
    endControlFlow()
  } else {
    addStatement("driver.execute(sql, %T::execute)", PreparedStatement::class)
  }
}

/**
 * Builds a batch execution function for the given statement.
 *
 * Both `:exec` and `:execrows` batch overloads return an `IntArray` with one entry per element of `stream`.
 * Batching and result combination happen in [NormDriver.executeBatch].
 */
private fun buildBatch(statement: SqlStatement): FunSpec = batchFunction(statement).apply {
  addModifiers(KModifier.OVERRIDE)
  addStatement("val sql = %S", statement.sql)
  beginControlFlow("return driver.executeBatch(sql, stream, batchSize) { entry ->")
  for (block in bindStatements(statement) { CodeBlock.of("%L(entry)", it) }) addStatement("%L", block)
  endControlFlow()
  returns(INT_ARRAY)
}.build()

/**
 * Builds a batch-with-return function for the given synthesized INSERT statement.
 *
 * Calls [NormDriver.executeBatchReturning], which prepares the statement with column names and reads the generated
 * keys of each flush through the `rowReader` local.
 */
private fun buildBatchWithReturn(statement: SqlStatement, batchSql: String): FunSpec =
  batchWithReturnFunction(statement).apply {
    addModifiers(KModifier.OVERRIDE)

    if (statement.optionalParameterIndices.isEmpty()) {
      addStatement("val sql = %S", batchSql)
    } else {
      addDynamicInsertSqlDeclaration(statement, batchSql) { parameterIndex ->
        CodeBlock.of("%N != null", statement.getParameterName(parameterIndex))
      }
    }
    addStatement(
      "val columnNames = arrayOf(%L)",
      statement.returningColumnNames.joinToString(", ") { "\"$it\"" },
    )

    // Which optional columns are present, and their bind positions, are decided once per batch call
    // (per extractor argument), not per row -- unlike the single-row path, which re-checks per call.
    val optionalIndexNames = mutableMapOf<Int, String>()
    if (statement.optionalParameterIndices.isNotEmpty()) {
      addStatement("var nextParameterIndex = %L", statement.parameters.size - statement.optionalParameterIndices.size)
      for (parameterIndex in statement.optionalParameterIndices) {
        val parameterName = statement.getParameterName(parameterIndex)
        val indexName = "${parameterName}Index"
        optionalIndexNames[parameterIndex] = indexName
        addStatement(
          "val %N: %T = if (%N != null) { nextParameterIndex += 1; nextParameterIndex } else null",
          indexName,
          INT.copy(nullable = true),
          parameterName,
        )
      }
    }

    addRowReader(statement.resultRowShape.requireMapped(statement.command))

    beginControlFlow("return driver.executeBatchReturning(sql, columnNames, stream, batchSize, rowReader) { entry ->")
    for (block in requiredBindStatements(statement) { CodeBlock.of("%L(entry)", it) }) addStatement("%L", block)
    val optionalBindings = optionalBindings(statement)
    for (parameterIndex in statement.optionalParameterIndices) {
      val indexName = optionalIndexNames.getValue(parameterIndex)
      bindOptional(
        condition = CodeBlock.of("%N != null", indexName),
        mappable = optionalBindings.getValue(parameterIndex).mappable,
        indexReference = indexName,
        value = CodeBlock.of("%N!!(entry)", statement.getParameterName(parameterIndex)),
      )
    }
    endControlFlow()
  }.build()

private const val RESULT_SET_PARAMETER_NAME = "resultSet"

/**
 * Produces a [CodeBlock] per JDBC bind position that sets the parameter on the [PreparedStatement].
 *
 * @param nameTransform turns the `%N` name reference into the value expression. Batch functions wrap it
 *   as `%L(entry)` to call the extractor lambda.
 */
private fun bindStatements(
  statement: SqlStatement,
  nameTransform: (CodeBlock) -> CodeBlock = { it },
): List<CodeBlock> = statement.parameterBindings.map { bindStatement(statement, it, nameTransform) }

/**
 * Produces the [bindStatements] output for parameters outside [SqlStatement.optionalParameterIndices].
 *
 * Callers bind the optional parameters themselves at dynamic positions.
 */
private fun requiredBindStatements(
  statement: SqlStatement,
  nameTransform: (CodeBlock) -> CodeBlock = { it },
): List<CodeBlock> {
  val optionalIndices = statement.optionalParameterIndices.toSet()
  return statement.parameterBindings
    .filter { it.parameterIndex !in optionalIndices }
    .map { bindStatement(statement, it, nameTransform) }
}

/**
 * Builds the code that binds [binding] to its JDBC position, reading the value through [nameTransform] applied to
 * the parameter's name reference.
 */
private fun bindStatement(
  statement: SqlStatement,
  binding: ParameterBinding,
  nameTransform: (CodeBlock) -> CodeBlock,
): CodeBlock {
  val parameterNameReference = CodeBlock.of("%N", statement.getParameterName(binding.parameterIndex))
  val value = nameTransform(parameterNameReference)
  return binding.mappable.bind(CodeBlock.of("%L", binding.jdbcPosition), value)
}

/**
 * Declares the `rowReader` local that applies the mapper lambda to the columns of the current [ResultSet] row.
 */
private fun FunSpec.Builder.addRowReader(resultRow: ReturnType.Mapped) {
  beginControlFlow("val rowReader: %T.() -> %T = {", ResultSet::class, resultRow.mapperReturnType)
  addCode("%L\n", mapperInvocation(resultRow.reads))
  endControlFlow()
}

/**
 * Finds the binding that supplies each index in [SqlStatement.optionalParameterIndices]. When a parameter has several
 * bindings, the first wins.
 */
private fun optionalBindings(statement: SqlStatement): Map<Int, ParameterBinding> {
  val optionalIndices = statement.optionalParameterIndices.toSet()
  val bindings = mutableMapOf<Int, ParameterBinding>()
  for (binding in statement.parameterBindings) {
    if (binding.parameterIndex in optionalIndices) bindings.putIfAbsent(binding.parameterIndex, binding)
  }
  return bindings
}

/**
 * Emits `if (condition) { ... }` around the statement that binds [value] at [indexReference].
 *
 * @param declareIndex adds statements inside the `if`, before the bind statement.
 */
private fun FunSpec.Builder.bindOptional(
  condition: CodeBlock,
  mappable: SqlMappable,
  indexReference: String,
  value: CodeBlock,
  declareIndex: FunSpec.Builder.() -> Unit = {},
) {
  beginControlFlow("if (%L)", condition)
  declareIndex()
  addStatement("%L", mappable.bind(CodeBlock.of("%N", indexReference), value))
  endControlFlow()
}

/**
 * Generates the invocation of a mapper function.
 *
 * See [MAPPER_PARAMETER_NAME] for the name of the mapper.
 */
private fun mapperInvocation(blocks: Iterable<CodeBlock>): CodeBlock = CodeBlock.Builder()
  .addStatement("%N(", MAPPER_PARAMETER_NAME)
  .indent()
  .apply {
    for (block in blocks) {
      addStatement("%L,", block)
    }
  }
  .unindent()
  .add(")")
  .build()
