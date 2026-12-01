package norm.generator

import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeVariableName
import java.sql.ResultSet

/**
 * Internal representation of a SQL statement.
 *
 * Aims to carry the information need to generate Kotlin code for a SQL statement.
 */
internal class SqlStatement(
  private val catalog: Catalog,
  private val query: Query,
  private val typeRepository: TypeRepository,
) {

  /**
   * Unique input parameters for this statement's function signature.
   *
   * When a SQL query reuses the same named parameter (e.g., `:scannedAt` at two positions),
   * those positions are collapsed into a single entry here. For queries without named parameter
   * reuse, this contains one entry per `?` placeholder — identical to [Query.params].
   *
   * Use [parameterBindings] for JDBC `?`-position iteration in implementation bodies.
   */
  val parameters: List<Parameter>

  /**
   * Kotlin type, including nullability, of the entry at the same index in [parameters].
   */
  val parameterTypes: List<TypeName>

  /**
   * Column metadata of the entry at the same index in [parameters].
   */
  val parameterColumns: List<Column>

  /**
   * Command applied to the SQL statement.
   *
   * Statements are annotated with a Command that defines how they'll behave at runtime. Where [resultRowShape]
   * contains information about the shape of a single row, [command] impacts what the Kotlin return type of a statement
   * is.
   *
   * See [Command].
   */
  val command get() = query.cmd

  /**
   * Whether the SQL statement is batchable in JDBC.
   */
  val canBeBatched: Boolean
    get() {
      val command = command
      // SELECTs can't be batched
      if (command == Command.ONE || command == Command.MANY) return false

      // DML that isn't parameterized has no reason to run in batch
      if (parameters.isEmpty()) return false

      // DML statements that return (via SQL RETURNING, for example) can't be batched in JDBC
      return query.columns.isEmpty()
    }

  /**
   * Whether a batch variant returning generated values can be safely generated.
   *
   * JDBC's batch API ([java.sql.PreparedStatement.executeBatch]) does not support SQL `RETURNING`
   * clauses — batch results are only available via [java.sql.PreparedStatement.getGeneratedKeys].
   *
   * Only `true` for CRUD-synthesized `:one` INSERT queries that have both parameters (insertable
   * columns) and result columns (RETURNING columns). [batchSql] holds the `RETURNING`-free SQL for
   * this case, and the column names are passed to [java.sql.Connection.prepareStatement] for
   * [java.sql.PreparedStatement.getGeneratedKeys] retrieval.
   */
  val canBeBatchedWithReturn: Boolean
    get() = query.isSynthesizedInsert &&
      command == Command.ONE &&
      parameters.isNotEmpty() &&
      query.columns.isNotEmpty()

  /**
   * SQL text for the batch variant, without a `RETURNING` clause.
   *
   * Only valid when [canBeBatchedWithReturn] is `true`.
   *
   * @throws IllegalStateException if [Query.batchSql] is `null`.
   */
  val batchSql: String
    get() = checkNotNull(query.batchSql) { "Expected batchSql to be set on query \"${query.name}\"" }

  /**
   * Column names for [java.sql.Connection.prepareStatement]'s second argument.
   *
   * These are the column names that will be retrievable via
   * [java.sql.PreparedStatement.getGeneratedKeys] after [java.sql.PreparedStatement.executeBatch].
   */
  val returningColumnNames: List<String>
    get() = query.columns.map { it.name }

  /**
   * Whether this SQL statement can have a dynamic variant generated.
   *
   * Dynamic queries return [Query], allowing callers to append SQL fragments and bind parameters
   * at runtime. Only parameterless `:many` queries are eligible, as they
   * serve as a base for dynamic composition.
   */
  val canBeDynamic: Boolean
    get() = command == Command.MANY && parameters.isEmpty()

  /**
   * Name assigned to the SQL statement by the developer.
   */
  val name get() = query.name

  /**
   * Comments applied to the SQL statement in the SQL script.
   */
  val comments get() = query.comments

  /**
   * Intermediate information about the shape of a row this SQL statement produces.
   *
   * While [command] impacts the Kotlin function return type, this property only concerns itself with what a single
   * returned row would look like when projected into Kotlin.
   *
   * Has more type resolution than the raw query, but is not-yet formatted for output.
   */
  val resultRowShape: ReturnType

  /**
   * JDBC-friendly SQL text for the statement.
   */
  val sql: String

  /**
   * If this SQL statement targets just a single table, will contain a reference to that [Table]. Otherwise, `null`.
   */
  private val starProjectionTable: Table? by lazy(::determineStarProjectionTable)

  /**
   * Returns `true` if this SQL statement covers only a single table and returns every column of that table.
   */
  private val isSingleTableStarProjection: Boolean
    get() {
      val resolvedTable = starProjectionTable ?: return false
      val tableColumnNames = resolvedTable.columns.asSequence().map(Column::name).toSet()
      val queryColumnNames = query.columns.asSequence().map(Column::name).toSet()
      return tableColumnNames == queryColumnNames
    }

  /**
   * How each JDBC `?` placeholder maps to a parameter in [parameters].
   *
   * One entry per `?` in the SQL. Each binding carries the 1-based JDBC position,
   * the index into [parameters] that provides the value, and the column metadata
   * with its resolved [SqlMappable].
   *
   * When named parameters are reused (e.g., `:scannedAt` at positions 1 and 2), multiple
   * bindings share the same [ParameterBinding.parameterIndex]. When all parameters are
   * distinct, this is 1:1 with [parameters].
   */
  val parameterBindings: List<ParameterBinding>

  /**
   * 0-based indices into [parameters] for CRUD-synthesized INSERT columns that have a database
   * `DEFAULT` the caller may override (see [CrudQuerySynthesizer]).
   *
   * Always trailing: every index before the first one here is a required column, in table order,
   * followed by these in table order — see [ParsedQuery.overridableDefaultParameterPositions] and
   * [InterfaceBuilder]'s parameter ordering, which both rely on this.
   *
   * Empty for every statement except such an INSERT with at least one such column. This can't be
   * recovered from [parameters] itself: [JdbcAnalyzer.buildParameters] constructs each parameter's
   * [Column] fresh, always leaving `hasDefault` at its `false` default.
   */
  val optionalParameterIndices: List<Int>

  init {
    resultRowShape = computeReturnType()
    sql = query.text

    val allParams = query.params.sortedBy { it.number }
    for (param in allParams) {
      checkNotNull(param.column) { "Parameter at position ${param.number} in query '${query.name}' has no column" }
    }

    val seen = linkedMapOf<String, Int>()
    val unique = mutableListOf<Parameter>()
    val bindings = mutableListOf<ParameterBinding>()
    for (param in allParams) {
      val name = query.namedParameters[param.number]
      val parameterIndex = if (name != null && name in seen) {
        seen.getValue(name)
      } else {
        val index = unique.size
        unique.add(param)
        if (name != null) seen[name] = index
        index
      }
      val column = param.column!!
      bindings.add(ParameterBinding(param.number, parameterIndex, column, typeRepository.resolveMappableType(column)))
    }
    parameters = unique
    parameterBindings = bindings
    parameterColumns = unique.map { it.column!! }
    parameterTypes = parameterColumns.map(typeRepository::resolveColumnType)

    optionalParameterIndices = parameters.indices.filter { index ->
      parameters[index].number in query.overridableDefaultParameterPositions
    }
  }

  /**
   * Deduplicated parameter names, one per entry in [parameters].
   *
   * When the analyzer infers the same name for multiple parameters (e.g., all parameters of
   * `crosstab(?, ?)` get named "crosstab"), suffixes ensure uniqueness: "crosstab", "crosstab2".
   *
   * Reused named parameters (`:scannedAt` at two positions) are already collapsed in [parameters],
   * so they don't produce suffixes here.
   */
  private val deduplicatedParameterNames: List<String> by lazy {
    val nameCount = mutableMapOf<String, Int>()
    parameters.map { parameter ->
      val baseName = parameter.column!!.name
      val count = nameCount.compute(baseName) { _, v -> (v ?: 0) + 1 }!!
      if (count == 1) baseName else "$baseName$count"
    }
  }

  /**
   * Returns the deduplicated parameter name at the given index in [parameters].
   */
  fun getParameterName(index: Int): String = deduplicatedParameterNames.getOrElse(index) { "param$index" }

  private fun computeReturnType(): ReturnType {
    val queryResults = query.columns
    return if (queryResults.isEmpty()) {
      // The query doesn't return anything
      ReturnType.NoRows
    } else if (queryResults.size == 1 && queryResults.first().embedTable == null) {
      // The query returns a single column, so no wrapper is needed
      val column = queryResults.first()
      val columnType = typeRepository.resolveColumnType(column)
      ReturnType.Scalar(columnType, typeRepository.resolveMappableType(column).resultSetAction(1), column.name)
    } else if (isSingleTableStarProjection) {
      // The query is a star projection (eg SELECT * ...). Return a model of the table.
      typeRepository.getTypeProjectionForTable(starProjectionTable!!)
    } else {
      typeRepository.buildTypeProjectionForQuery(query.name, queryResults, query.text)
    }
  }

  private fun determineStarProjectionTable(): Table? {
    val queryColumns = query.columns

    // If any of the columns reference different tables then we don't need to keep going
    if (queryColumns.asSequence().map(Column::table).toSet().size > 1) return null

    // Table is `null` when using sqlc.embed(). Just means it's not a star projection.
    val table = queryColumns.first().table ?: return null
    return catalog.resolveTable(table)
  }
}

/**
 * Shape of a single row produced by a [SqlStatement], before [Command] applies the query's arity.
 */
internal sealed interface ReturnType {

  /**
   * The statement does not produce rows.
   */
  data object NoRows : ReturnType

  /**
   * A row that a mapper function turns into a value of type [rowType].
   */
  sealed interface Mapped : ReturnType {

    /**
     * The base Kotlin type. For example, `Person` or `String`.
     */
    val rowType: TypeName

    /**
     * Code that reads each entry of [parameters] from a [ResultSet] receiver.
     */
    val reads: List<CodeBlock>

    /**
     * Inputs to a function (constructor, mapper, etc.) able to create a [rowType].
     */
    val parameters: List<ParameterSpec>

    /**
     * Mapper function that creates a [rowType] from [parameters]. It is a constructor reference when a class takes
     * several parameters and the runtime's `inputValue` otherwise.
     */
    val defaultMapperReference: CodeBlock

    /**
     * The KotlinPoet type to use as the return value when defining a mapper function capable of producing this
     * [ReturnType].
     *
     * A mapper function is any that produces a type `T` from a [ResultSet].
     */
    val mapperReturnType: TypeVariableName get() = TypeVariableName("T", ANY.copy(rowType.isNullable))

    /**
     * Lambda parameter of a function that maps a [ResultSet] row to [mapperReturnType].
     */
    val mapperParameter: ParameterSpec
      get() = ParameterSpec(
        MAPPER_PARAMETER_NAME,
        LambdaTypeName.get(parameters = parameters.toTypedArray(), returnType = mapperReturnType),
      )
  }

  /**
   * A row consisting of one column, represented by the column's own type.
   *
   * @property type Kotlin type of the column.
   * @property read Reads the column at JDBC position 1.
   * @property parameterName name of the column, used as the mapper lambda's parameter name.
   */
  data class Scalar(val type: TypeName, val read: CodeBlock, val parameterName: String) : Mapped {
    override val rowType: TypeName get() = type
    override val reads: List<CodeBlock> get() = listOf(read)
    override val parameters: List<ParameterSpec> get() = listOf(ParameterSpec(parameterName, type))
    override val defaultMapperReference: CodeBlock get() = INPUT_VALUE_REFERENCE
  }

  /**
   * A row represented by a generated class with one property per column.
   *
   * @property className The generated class.
   * @property reads One read per entry of [parameters].
   * @property parameters Constructor parameters of [className].
   */
  data class Row(
    val className: ClassName,
    override val reads: List<CodeBlock>,
    override val parameters: List<ParameterSpec>,
  ) : Mapped {
    override val rowType: TypeName get() = className
    override val defaultMapperReference: CodeBlock
      get() = if (parameters.size > 1) className.constructorReference() else INPUT_VALUE_REFERENCE
  }

  /**
   * Narrows this shape to one that produces rows.
   *
   * @param command the command that needs rows to produce its return type.
   * @throws IllegalArgumentException if this is [NoRows].
   */
  @Throws(IllegalArgumentException::class)
  fun requireMapped(command: Command): Mapped = when (this) {
    is Mapped -> this
    NoRows -> throw IllegalArgumentException("A DML statement marked as $command doesn't return anything")
  }
}

/**
 * Reference to a runtime method that returns the input value.
 *
 * Using this is more readable than using an inline lamda at each call site, and lets the JIT inline sooner.
 *
 * Not to be confused with `norm.ColumnValue` ([COLUMN_VALUE_CLASS_NAME]) — that's the public runtime
 * type wrapping an overridable-default column's parameter; this is an internal mapper-reference helper.
 */
private val INPUT_VALUE_REFERENCE = MemberName(RUNTIME_PACKAGE, "inputValue").reference()

/**
 * Maps a single JDBC `?` placeholder to the [SqlStatement] parameter that provides its value.
 *
 * @property jdbcPosition 1-based position of the `?` in the prepared statement.
 * @property parameterIndex Index into [SqlStatement.parameters] (and [SqlStatement.getParameterName]).
 * @property column Column metadata of this occurrence (always non-null; validated in [SqlStatement.init]).
 * @property mappable Type mapping of [column], used to bind the value at [jdbcPosition].
 */
internal data class ParameterBinding(
  val jdbcPosition: Int,
  val parameterIndex: Int,
  val column: Column,
  val mappable: SqlMappable,
)
