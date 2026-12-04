package norm.generator

import java.sql.Connection
import java.sql.DatabaseMetaData
import java.sql.ResultSetMetaData
import java.sql.SQLException

/**
 * Analyzes PostgreSQL schemas and queries using JDBC metadata APIs.
 *
 * Produces the [Catalog] and [Query] model data classes (see
 * `generator/src/main/kotlin/norm/generator/Model.kt`) that the generator consumes,
 * using direct database introspection.
 *
 * Uses [DatabaseMetaData] for schema introspection and
 * [java.sql.PreparedStatement.getMetaData] / [java.sql.PreparedStatement.getParameterMetaData]
 * for query type analysis. This works because PostgreSQL's JDBC driver prepares statements
 * server-side and returns full type information without executing the query.
 *
 * @property connection An open JDBC connection to a PostgreSQL database with the schema applied.
 */
public class JdbcAnalyzer(private val connection: Connection) {

  private val catalogLoader = PgCatalogLoader(connection)
  private val parameterNullabilityProbe = ParameterNullabilityProbe(connection)
  private val parseTreeCapture = ParseTreeCapture(connection)
  private val reservedWords: Set<String> by lazy { readReservedWords(connection) }

  /**
   * Builds a [Catalog] representing the database schema.
   *
   * Introspects tables, columns, enums, and primary keys using JDBC metadata
   * and PostgreSQL system catalog queries.
   *
   * @param schemas Schema names to introspect. Defaults to `"public"`.
   * @return A [Catalog] with the same structure the generator expects.
   */
  public fun buildCatalog(schemas: List<String> = listOf("public")): Catalog {
    val schemaObjects = schemas.map { schemaName ->
      val tables = introspectTables(schemaName)
      val enums = catalogLoader.introspectEnums(schemaName)
      val domains = catalogLoader.introspectDomains(schemaName)
      Schema(
        name = schemaName,
        tables = tables,
        enums = enums,
        domains = domains,
      )
    }

    return Catalog(
      schemas = schemaObjects,
    )
  }

  /**
   * Analyzes a parsed query to determine its parameter types and result column types.
   *
   * Prepares the statement using the SQL's `?` placeholders and reads metadata from the
   * prepared statement without executing it.
   *
   * @param parsedQuery The query parsed from a SQL file.
   * @param catalog The schema catalog, used to attach table references to result columns.
   * @return A [Query] with full type information.
   */
  public fun analyzeQuery(parsedQuery: ParsedQuery, catalog: Catalog): Query {
    val parsedSql = ParsedSql(parsedQuery.sql)
    val isCall = parsedSql.tree?.statements?.firstOrNull()?.call != null

    val resultColumns: List<Column>
    val parameters: List<Parameter>

    if (isCall) {
      // CALL statements don't return result sets and may not support getMetaData()
      resultColumns = emptyList()
      parameters = analyzeCallParameters(parsedSql, parsedQuery.name, catalog)
    } else {
      connection.prepareStatement(parsedQuery.sql).use { ps ->
        // Describing the statement makes PostgreSQL parse it, so one it rejects fails here before the probe runs.
        val resultMetaData = ps.metaData
        val parameterMetaData = ps.parameterMetaData
        val inferredParameters = parameterNullabilityProbe.classify(parsedSql, parsedQuery.name)
        resultColumns = buildResultColumns(resultMetaData, catalog, parsedSql)
        parameters = buildParameters(parameterMetaData, inferredParameters, parsedQuery.namedParameters, catalog)
      }
    }

    return Query(
      text = parsedQuery.sql,
      name = parsedQuery.name,
      cmd = parsedQuery.command,
      columns = resultColumns,
      params = parameters,
      comments = parsedQuery.comments,
      namedParameters = parsedQuery.namedParameters,
      synthesizedInsert = parsedQuery.synthesizedInsert,
    )
  }

  private fun introspectTables(schemaName: String): List<Table> {
    val dbMeta = connection.metaData
    val tableComments = catalogLoader.loadTableComments(schemaName)
    val columnComments = catalogLoader.loadColumnComments(schemaName)

    // Discover all table-like relations. PostgreSQL's JDBC driver reports different relkinds as separate types:
    //   "TABLE"              — regular tables (relkind='r') and partition children
    //   "PARTITIONED TABLE"  — partitioned parents (relkind='p')
    //   "VIEW"               — views (relkind='v')
    //   "MATERIALIZED VIEW"  — materialized views (relkind='m')
    // Partition children (e.g., event_2026) are excluded — they are implementation details of the parent.
    val partitionChildren = catalogLoader.loadPartitionChildren(schemaName)
    val tableEntries = mutableListOf<Pair<String, String>>() // (name, TABLE_TYPE)
    val tableTypes = arrayOf("TABLE", "PARTITIONED TABLE", "VIEW", "MATERIALIZED VIEW")
    dbMeta.getTables(null, dbMeta.escapeSearchPattern(schemaName), null, tableTypes).use { rs ->
      while (rs.next()) {
        val name = rs.getString("TABLE_NAME")
        val type = rs.getString("TABLE_TYPE")
        if (name !in partitionChildren) {
          tableEntries.add(name to type)
        }
      }
    }

    // For views and materialized views, JDBC's getColumns() reports all columns as nullable because
    // views carry no constraints. Resolve actual nullability by fully evaluating each view's own
    // defining query — see loadViewColumnNullability's KDoc.
    val viewNotNullColumns = catalogLoader.loadViewColumnNullability(schemaName)

    return tableEntries.map { (tableName, tableType) ->
      val primaryKeyColumns = loadPrimaryKeyColumns(dbMeta, schemaName, tableName)
      val columns =
        loadColumns(dbMeta, schemaName, tableName, columnComments, viewNotNullColumns, primaryKeyColumns)
      Table(
        rel = Identifier(name = tableName, schema = schemaName),
        columns = columns,
        comment = tableComments[tableName].orEmpty(),
        isView = tableType == "VIEW" || tableType == "MATERIALIZED VIEW",
      )
    }
  }

  private fun loadPrimaryKeyColumns(dbMeta: DatabaseMetaData, schemaName: String, tableName: String): Set<String> =
    buildSet {
      dbMeta.getPrimaryKeys(null, schemaName, tableName).use { rs ->
        while (rs.next()) {
          add(rs.getString("COLUMN_NAME"))
        }
      }
    }

  /**
   * Escapes the `LIKE` wildcards `_` and `%` in [value] so a JDBC metadata call that takes a pattern matches
   * the name literally.
   */
  private fun DatabaseMetaData.escapeSearchPattern(value: String): String {
    val escape = searchStringEscape
    return value.replace(escape, escape + escape).replace("_", escape + "_").replace("%", escape + "%")
  }

  private fun loadColumns(
    dbMeta: DatabaseMetaData,
    schemaName: String,
    tableName: String,
    columnComments: Map<Pair<String, String>, String>,
    viewNotNullColumns: Set<Pair<String, String>>,
    primaryKeyColumns: Set<String>,
  ): List<Column> = buildList {
    dbMeta.getColumns(
      null,
      dbMeta.escapeSearchPattern(schemaName),
      dbMeta.escapeSearchPattern(tableName),
      null,
    ).use { rs ->
      while (rs.next()) {
        val columnName = rs.getString("COLUMN_NAME")
        val typeName = rs.getString("TYPE_NAME")
        val nullable = rs.getString("IS_NULLABLE")
        val comment = columnComments[tableName to columnName]
        val isAutoIncrement = rs.getString("IS_AUTOINCREMENT") == "YES"
        val hasDefault = !rs.getString("COLUMN_DEF").isNullOrEmpty()
        val isGenerated = rs.getString("IS_GENERATEDCOLUMN") == "YES"

        val (baseName, isArray) = resolveTypeName(typeName)

        // For view/matview columns, override JDBC's nullable with the resolved value from pg_depend.
        val notNull = nullable == "NO" || (tableName to columnName) in viewNotNullColumns

        add(
          Column(
            name = columnName,
            notNull = notNull,
            isArray = isArray,
            comment = comment.orEmpty(),
            type = Identifier(name = baseName),
            table = Identifier(name = tableName, schema = schemaName),
            originalName = columnName,
            isPrimaryKey = columnName in primaryKeyColumns,
            isAutoIncrement = isAutoIncrement,
            hasDefault = hasDefault,
            isGenerated = isGenerated,
          ),
        )
      }
    }
  }

  private fun buildResultColumns(rsmd: ResultSetMetaData?, catalog: Catalog, parsedSql: ParsedSql): List<Column> {
    if (rsmd == null) return emptyList()

    val columnNullability = catalogLoader.queryColumnNullability(parsedSql)
    val selectItems = alignSelectItems(parsedSql, rsmd.columnCount)

    val columns = mutableListOf<Column>()
    for (i in 1..rsmd.columnCount) {
      val (baseName, isArray) = resolveTypeName(rsmd.getColumnTypeName(i))
      val tableName = rsmd.getTableName(i).ifEmpty { null }
      val columnLabel = rsmd.getColumnLabel(i)
      val selectItem = selectItems.getOrNull(i - 1)

      // The node tree is the authoritative source for nullability. `columnNullability[i-1].nullable`
      // is `true` when nullable. Default to nullable, with no provenance, when the index is out of
      // bounds.
      val analysis = columnNullability.getOrElse(i - 1) { ColumnAnalysis(nullable = true, provenanceExpression = null) }

      // analysis.originalColumnName (from the node tree's own :resorigtbl/:resorigcol) is the real
      // source column, resolved by PostgreSQL itself even through an intervening CTE alias -- prefer
      // it over the parsed SELECT item, which only sees the select-list text and would otherwise
      // report a CTE's own output alias as if it were the original column. PostgreSQL JDBC
      // returns the alias for both getColumnName and getColumnLabel when AS is used, so
      // rsmd.getColumnName is the least reliable of the three and stays the last resort.
      val originalColumnName = analysis.originalColumnName ?: selectItem?.columnName ?: rsmd.getColumnName(i)

      // Look up the catalog column for comment resolution.
      val catalogColumn = tableName?.let { catalog.findColumn(it, originalColumnName) }

      val comment = catalogColumn?.comment.orEmpty()

      columns.add(
        Column(
          name = columnLabel,
          notNull = !analysis.nullable,
          isArray = isArray,
          comment = comment,
          type = Identifier(name = baseName),
          table = tableName?.let { resolveTableIdentifier(it, catalog) },
          originalName = originalColumnName,
          provenanceExpression = analysis.provenanceExpression,
        ),
      )
    }
    return resolveComputedExpressions(parsedSql, columns)
  }

  /**
   * Builds [Parameter] objects from JDBC [ParameterMetaData][java.sql.ParameterMetaData].
   *
   * JDBC's [java.sql.ParameterMetaData.getParameterTypeName] returns the base Postgres type name for
   * domain columns (e.g., `"text"` for a column of domain `"email"`). When [inferredParameters] maps a parameter
   * to a catalog column, the catalog column's type name is used instead to preserve domain information.
   *
   * A parameter's name is its entry in [namedParameters], else its inferred name, else `p<number>`. It is
   * non-nullable unless the inferred nullability says otherwise. A parameter written to a catalog column is nullable
   * when the column is. Every occurrence of a name is nullable when any of them is the operand of `IS NULL` or
   * `IS NOT NULL`, with only casts between.
   *
   * @param pmd The parameter metadata from a prepared statement.
   * @param inferredParameters Map from 1-based parameter number to what the probe inferred about the parameter.
   * @param namedParameters Map from 1-based parameter number to the name given in the query file.
   * @param catalog The schema catalog, used to look up column types, comments and nullability for parameters.
   */
  private fun buildParameters(
    pmd: java.sql.ParameterMetaData,
    inferredParameters: Map<Int, InferredParameter>,
    namedParameters: Map<Int, String>,
    catalog: Catalog,
  ): List<Parameter> {
    val parameters = mutableListOf<Parameter>()
    for (i in 1..pmd.parameterCount) {
      val (jdbcTypeName, isArray) = resolveTypeName(pmd.getParameterTypeName(i))
      val inferred = inferredParameters[i]

      // The identity selects the column override and the domain type.
      // The catalog must also hold the column, so a system column or a relation outside the catalog has none.
      val catalogColumn = inferred?.identity?.let { catalog.findColumn(it) }

      // JDBC's getParameterTypeName() returns the base Postgres type for domain columns (e.g., "text"
      // for a column of domain "email"), losing domain information. When the inferred parameter maps to a known
      // catalog column, use the catalog column's type name instead — it was populated via
      // DatabaseMetaData.getColumns() which preserves the domain name (e.g., "email").
      val typeName = catalogColumn?.type?.name ?: jdbcTypeName

      val notNull = when (val nullability = inferred?.nullability) {
        ParameterNullability.Nullable -> false
        ParameterNullability.NonNull, null -> true
        is ParameterNullability.Inherit -> catalog.findColumn(nullability.column)?.notNull ?: true
      }

      parameters.add(
        Parameter(
          number = i,
          column = Column(
            name = namedParameters[i] ?: inferred?.name ?: "p$i",
            notNull = notNull,
            isArray = isArray,
            comment = catalogColumn?.comment.orEmpty(),
            type = Identifier(name = typeName),
            table = catalogColumn?.table,
            originalName = catalogColumn?.name.orEmpty(),
          ),
        ),
      )
    }
    val nullTestedNames = parameters.indices
      .filter { inferredParameters[it + 1]?.isNullTested == true }
      .mapNotNull { namedParameters[it + 1] }
      .toSet()
    if (nullTestedNames.isEmpty()) return parameters
    return parameters.map { parameter ->
      if (namedParameters[parameter.number] in nullTestedNames) {
        parameter.copy(column = parameter.column.copy(notNull = false))
      } else {
        parameter
      }
    }
  }

  /**
   * Analyzes the parameters of a CALL statement from the procedure PostgreSQL resolves for it.
   *
   * A placeholder that is the only one in an argument is named after the argument's declared name. One that is the
   * whole argument also takes the declared type. Every other placeholder keeps `p<number>` and the type JDBC reports.
   * Arguments written as literals or defaults add no parameter.
   *
   * @throws SQLException if PostgreSQL rejects the statement, for example for an unknown procedure or an
   *   ambiguous overload.
   * @throws IllegalStateException if PostgreSQL did not log a readable parse tree for the statement.
   */
  @Throws(SQLException::class, IllegalStateException::class)
  private fun analyzeCallParameters(parsedSql: ParsedSql, queryName: String, catalog: Catalog): List<Parameter> {
    if (placeholderPositions(parsedSql).isEmpty()) {
      // Describing the statement makes PostgreSQL parse it, so a CALL it rejects fails here.
      connection.prepareStatement(parsedSql.sql).use { it.parameterMetaData }
      return emptyList()
    }

    val captured = parseTreeCapture.prepare(parsedSql.sql) { buildParameters(it, emptyMap(), emptyMap(), catalog) }
    val parseTreeDetail = checkNotNull(captured.parseTreeDetail) {
      "PostgreSQL logged no parse tree for the CALL in query '$queryName'"
    }
    val callTree = try {
      readCallTree(parseTreeDetail)
    } catch (failure: IllegalArgumentException) {
      throw IllegalStateException("The parse tree PostgreSQL logged for query '$queryName' is unreadable", failure)
    }
    val signature = catalogLoader.loadProcedureSignature(callTree.functionOid)
    val declarations = declarationsOf(callTree.inputArguments, signature.inputs, queryName) +
      declarationsOf(callTree.outputArguments, signature.outputs, queryName)
    return captured.value.map { parameter ->
      declarations[parameter.number]?.let { applyDeclaration(parameter, it) }
        ?: parameter
    }
  }

  private fun declarationsOf(
    expressions: List<PgNodeValue.Node>,
    arguments: List<ProcedureArgument>,
    queryName: String,
  ): Map<Int, CallArgumentDeclaration> {
    check(expressions.size == arguments.size) {
      "The CALL in query '$queryName' passes ${expressions.size} arguments but the procedure declares ${arguments.size}"
    }
    return buildMap {
      for ((expression, argument) in expressions.zip(arguments)) {
        val number = expression.placeholderNumbers().singleOrNull() ?: continue
        put(number, CallArgumentDeclaration(argument, isWholeArgument = expression.name == "PARAM"))
      }
    }
  }

  private fun applyDeclaration(parameter: Parameter, declaration: CallArgumentDeclaration): Parameter {
    val column = parameter.column
    val named = column.copy(name = declaration.argument.name ?: column.name)
    if (!declaration.isWholeArgument) return parameter.copy(column = named)
    val (typeName, isArray) = resolveTypeName(declaration.argument.typeName)
    return parameter.copy(
      column = named.copy(type = Identifier(name = typeName), isArray = isArray),
    )
  }

  /**
   * Resolves a PostgreSQL type name, stripping the array prefix.
   *
   * Array types in Postgres are prefixed with `_` (e.g., `_int4` for `int4[]`).
   * Domain type names are preserved (not collapsed to their base type) so that the generator's
   * [TypeRepository] can resolve them to value classes.
   *
   * @return A pair of (type name, isArray).
   */
  private fun resolveTypeName(typeName: String): Pair<String, Boolean> {
    val isArray = typeName.startsWith("_")
    val rawBase = if (isArray) typeName.removePrefix("_") else typeName
    return rawBase to isArray
  }

  /**
   * Resolves a table name to an [Identifier] by finding it in the catalog.
   * Falls back to a simple identifier if the table isn't found.
   */
  private fun resolveTableIdentifier(tableName: String, catalog: Catalog): Identifier =
    catalog.findTable(tableName)?.rel ?: Identifier(name = tableName)

  /**
   * Queries PostgreSQL for reserved keywords that cannot be used as unquoted identifiers.
   *
   * Uses `pg_get_keywords()` and selects categories `R` (reserved) and `T` (reserved, can be
   * function or type name). These are the words that PostgreSQL rejects as bare identifiers in
   * column/table positions.
   *
   * The query runs once per analyzer, on first use. Later calls return the same set.
   *
   * @return A set of lowercase reserved words.
   */
  public fun fetchReservedWords(): Set<String> = reservedWords

  /**
   * Builds an identifier-quoting function based on the connected PostgreSQL instance's reserved words.
   *
   * The returned function wraps an identifier in double-quotes only when necessary:
   * - The identifier is a PostgreSQL reserved word (per [fetchReservedWords]).
   * - The identifier contains characters that require quoting (uppercase letters, leading digits,
   *   special characters other than `_` and `$`).
   *
   * Normal identifiers like `author`, `id`, `name` pass through unquoted.
   */
  public fun buildIdentifierQuoter(): (String) -> String {
    val reservedWords = fetchReservedWords()
    return { identifier -> quoteSqlIdentifierIfNeeded(identifier, reservedWords) }
  }
}

/** Reads the keywords that cannot name a table or column without quotes, lowercase, from `pg_get_keywords()`. */
internal fun readReservedWords(connection: Connection): Set<String> = buildSet {
  connection.createStatement().use { statement ->
    statement.executeQuery("SELECT word FROM pg_get_keywords() WHERE catcode IN ('R', 'T')").use { resultSet ->
      while (resultSet.next()) add(resultSet.getString(1))
    }
  }
}

/**
 * The declaration of the argument that holds a single placeholder of a `CALL`.
 *
 * @property isWholeArgument whether the placeholder is the entire argument, so the declared type is its type.
 */
private class CallArgumentDeclaration(val argument: ProcedureArgument, val isWholeArgument: Boolean)
