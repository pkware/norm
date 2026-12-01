package norm.generator

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec

/**
 * Repository for types generated as part of query generation.
 *
 * Responsibilities:
 * - Generates Kotlin data classes for query results and table projections
 * - Resolves SQL types to Kotlin types
 *
 * These responsibilities are intentionally coupled: generating data classes requires
 * knowing how to resolve column types, and both operations use the same catalog
 * and query metadata.
 *
 * @property packageName to use for generated types.
 * @property catalog Postgres catalog to use when resolving projection information.
 * @property typeMappings User-configured type/column overrides. Type-level overrides take precedence
 *   over auto-generated enums/domains; column-level overrides take precedence over everything.
 *   Duplicate entries are ignored.
 * @property reservedWords The connected PostgreSQL server's reserved keywords, from
 *   [JdbcAnalyzer.fetchReservedWords] — consulted by [quoteSqlIdentifierIfNeeded] when rendering a
 *   `` `table.column` `` source reference, so a relation or column named after a reserved word
 *   (`order`, `user`) is quoted, since PostgreSQL rejects it unquoted with a syntax error.
 *   Defaults to `emptySet()` for callers (mostly tests building an in-memory [Catalog]
 *   with no live connection) whose fixtures never name anything after a reserved word;
 *   [generateCode] — the real production entry point — always supplies
 *   [JdbcAnalyzer.fetchReservedWords]'s live result explicitly.
 * @throws IllegalStateException if two unequal [typeMappings] target the same Postgres type or column.
 */
internal class TypeRepository(
  private val packageName: String,
  private val catalog: Catalog,
  private val typeMappings: List<TypeMapping> = emptyList(),
  private val reservedWords: Set<String> = emptySet(),
) {

  /**
   * Projections of SQL tables.
   */
  private val tableModels = mutableMapOf<Table, Pair<ReturnType.Row, TypeSpec>>()

  /**
   * Projections needed to return results from queries.
   */
  private val queryModels = mutableListOf<Pair<ReturnType.Row, TypeSpec>>()

  /**
   * Index of all enum types in the catalog, keyed by Postgres type name.
   */
  private val enumsByName: Map<String, Enum> =
    catalog.schemas.flatMap(Schema::enums).associateBy(Enum::name)

  /**
   * Index of all domain types in the catalog, keyed by Postgres type name.
   */
  private val domainsByName: Map<String, Domain> =
    catalog.schemas.flatMap(Schema::domains).associateBy(Domain::name)

  init {
    checkMappingsDoNotConflict(typeMappings.distinct())
  }

  /** Type-level overrides, keyed by Postgres type name. */
  private val typeLevelOverrides: Map<String, TypeMapping> =
    typeMappings.filterIsInstance<TypeMapping.ByType>().associateBy { it.postgresType }

  /**
   * Column-level overrides, keyed by (table, column) pair.
   *
   * Both are truncated because a user configures an override with the full name they wrote in DDL,
   * while the catalog names these keys are matched against came back from the server already
   * truncated. Left untruncated, an override on an over-length name would never match and would be
   * silently dropped.
   */
  private val columnLevelOverrides: Map<Pair<String, String>, TypeMapping> =
    typeMappings.filterIsInstance<TypeMapping.ByColumn>()
      .associateBy { truncateIdentifier(it.table) to truncateIdentifier(it.column) }

  private val referencedAdapterTypeSet = linkedSetOf<GeneratedAdapterType>()

  /**
   * Enums and domains referenced by columns or parameters of resolved queries, excluding those
   * replaced by a user-configured mapping.
   *
   * Complete once every [SqlStatement] has been constructed. Only these types get a generated class
   * and adapter.
   */
  val referencedAdapterTypes: Set<GeneratedAdapterType>
    get() = referencedAdapterTypeSet

  /**
   * Types generated during query generation that are needed for complete compilation of query code.
   */
  val requiredTypes: Sequence<TypeSpec>
    get() = sequence {
      yieldAll(queryModels.asSequence().map { it.second })
      yieldAll(tableModels.values.asSequence().map { it.second })
    }

  /**
   * Computes the adapter constructor parameters of the generated `PostgresQueries`.
   *
   * User-configured adapters come first because they have no default value, followed by the generated
   * adapters of [referencedAdapterTypes]. Each group is sorted by property name. Call this once every
   * [SqlStatement] has been constructed.
   *
   * @throws IllegalStateException if two parameters, user-configured or generated, share a property name.
   *   Also thrown if a [TypeMapping.ByColumn] names a column absent from the catalog, or a mapped type
   *   has no [WireCodec].
   */
  @Throws(IllegalStateException::class)
  fun adapterParameters(): List<AdapterParameter> {
    val userParameters = typeMappings.distinct().map { mapping ->
      AdapterParameter(
        propertyName = userAdapterPropertyName(mapping),
        adapterType = COLUMN_ADAPTER.parameterizedBy(parseTypeName(mapping.kotlinType), resolveWireTypeName(mapping)),
        defaultClass = null,
        source = mapping.describe(),
      )
    }.sortedBy { it.propertyName }
    val generatedParameters = referencedAdapterTypeSet.map { adapterType ->
      AdapterParameter(
        propertyName = adapterType.adapterPropertyName,
        adapterType = COLUMN_ADAPTER.parameterizedBy(adapterType.className, adapterType.wireType),
        defaultClass = adapterType.adapterClassName,
        source = adapterType.description,
      )
    }.sortedBy { it.propertyName }

    val parameters = userParameters + generatedParameters
    for ((propertyName, group) in parameters.groupBy { it.propertyName }) {
      check(group.size == 1) {
        "The adapter parameter `$propertyName` is generated by ${group.joinToString(" and ") { it.source }}."
      }
    }
    return parameters
  }

  /**
   * Resolves the Kotlin [TypeName] for the database (wire) side of a user-configured adapter.
   *
   * A [TypeMapping.ByType] mapping names the Postgres type directly. A [TypeMapping.ByColumn] mapping takes the
   * column's type from the catalog.
   */
  private fun resolveWireTypeName(mapping: TypeMapping): TypeName {
    val postgresType = when (mapping) {
      is TypeMapping.ByType -> mapping.postgresType
      is TypeMapping.ByColumn -> resolveColumnPostgresType(mapping.table, mapping.column)
    }
    return resolveAdapterWireCodec(postgresType).kotlinType
  }

  /**
   * Looks up a column's Postgres type name from the catalog.
   *
   * [table] and [column] come from a user-configured [TypeMapping], spelled the way the user wrote
   * them in DDL, while the catalog's names came back from the server already truncated. Both are
   * truncated here so an override on an over-length name resolves in this lookup.
   */
  private fun resolveColumnPostgresType(table: String, column: String): String {
    val truncatedTable = truncateIdentifier(table)
    val truncatedColumn = truncateIdentifier(column)
    return catalog.findColumn(truncatedTable, truncatedColumn)?.type?.name
      ?: error("Column '$truncatedTable.$truncatedColumn' not found in catalog")
  }

  private fun checkMappingsDoNotConflict(mappings: List<TypeMapping>) {
    val sameTargetGroups = mappings.filterIsInstance<TypeMapping.ByType>().groupBy { it.postgresType }.values +
      mappings.filterIsInstance<TypeMapping.ByColumn>()
        .groupBy { truncateIdentifier(it.table) to truncateIdentifier(it.column) }.values
    for (group in sameTargetGroups) {
      check(group.size == 1) {
        "Conflicting mappings for the same target: ${group.joinToString(" and ") { it.describe() }}."
      }
    }
  }

  /**
   * Builds a type projection for a Kotlin representation of the columns in this table.
   *
   * This is similar to what ORM entity mappings are, in that the model will have a property for each column in the
   * table.
   *
   * A [TypeSpec] will be registered for the created Kotlin class.
   *
   * This function can be used to load types that are
   * [embedded](https://docs.sqlc.dev/en/latest/reference/macros.html#sqlc-embed). Embedded types may be at an index
   * other than `1`, so an offset can be provided to adjust how column accessors are generated.
   *
   * @param table for which to generate the model.
   * @param columnOffset Column index offset to use when generating column accessors.
   */
  // TODO Does the columnOffset result in a bug if the same table is sometimes standalone and sometimes embedded?
  fun getTypeProjectionForTable(table: Table, columnOffset: Int = 1): ReturnType.Row =
    tableModels.computeIfAbsent(table) {
      val nameOfTypeBeingDefined = tableClassName(table, packageName)
      val typeBeingDefined = TypeSpec.classBuilder(nameOfTypeBeingDefined)
        .addModifiers(KModifier.DATA)
        .addAnnotation(JvmRecord::class)
      val mapperArguments = mutableListOf<CodeBlock>()
      val primaryConstructor = FunSpec.constructorBuilder()
      // Parameters required to invoke the mapper
      val mapperParameters = mutableListOf<ParameterSpec>()
      for ((index, column) in table.columns.withIndex()) {
        val columnType = resolveColumnType(column)
        val parameter = ParameterSpec(column.name, columnType)
        primaryConstructor.addParameter(parameter)
        mapperParameters.add(parameter)
        mapperArguments.add(resolveMappableType(column).resultSetAction(index + columnOffset))
        typeBeingDefined.addProperty(
          PropertySpec.builder(column.name, columnType)
            .initializer(column.name)
            .build(),
        )
      }
      typeBeingDefined.addClassKdoc(
        table.comment,
        table.rel.name,
        table.columns.map { column ->
          PropertySource(column.name, column.comment, sourceTable = null, sourceColumn = null)
        },
      )
      typeBeingDefined.primaryConstructor(primaryConstructor.build())
      val returnType = ReturnType.Row(nameOfTypeBeingDefined, mapperArguments, mapperParameters)
      returnType to typeBeingDefined.build()
    }.first

  /**
   * Creates a type projection for a Kotlin representation of the columns returning from this query.
   *
   * The Kotlin class will have a property for each column returned by the query.
   *
   * A [TypeSpec] will be registered for the created Kotlin class.
   *
   * See [getTypeProjectionForTable] for building [TypeSpec]s based on Table layouts. This function specializes in
   * creating [TypeSpec]s for ad-hoc projections.
   *
   * @param queryName Name of the query. Used to generate the Kotlin model name.
   * @param queryResults Columns that are returned by the query.
   */
  fun buildTypeProjectionForQuery(
    queryName: String,
    queryResults: List<Column>,
    queryText: String = "",
  ): ReturnType.Row {
    val nameOfTypeBeingDefined = ClassName(packageName, queryName.titleCase())
    val typeBeingDefined = TypeSpec.classBuilder(nameOfTypeBeingDefined)
      .addModifiers(KModifier.DATA)
      .addAnnotation(JvmRecord::class)
    val mapperArguments = mutableListOf<CodeBlock>()
    val primaryConstructor = FunSpec.constructorBuilder()

    // `null` indicates a secondary constructor won't be needed.
    val secondaryConstructor = if (queryResults.any { it.embedTable != null }) FunSpec.constructorBuilder() else null
    val secondaryToPrimaryConstructorInputs = mutableListOf<CodeBlock>()

    // Parameters required to invoke the mapper
    val mapperParameters = mutableListOf<ParameterSpec>()
    var index = 1
    for (column in queryResults) {
      val columnType = if (column.embedTable != null) {
        // sqlc.embed() column. Ensure the embedded type is registered, then build inline constructor.
        val table = catalog.resolveTable(column.embedTable)

        // Register the embedded type itself (with default offset) so it gets generated
        getTypeProjectionForTable(table, columnOffset = 1)

        val embeddedTypeClassName = tableClassName(table, packageName)

        val embeddedTypeConstructorInvocation = CodeBlock.builder()
          .addStatement("%T(", embeddedTypeClassName)
          .indent()

        for (embeddedColumn in table.columns) {
          val embeddedColumnType = resolveColumnType(embeddedColumn)

          // Prefix parameter with embed column name to avoid duplicates across multiple embeds
          val paramName = "${column.name}_${embeddedColumn.name}"
          val parameter = ParameterSpec(paramName, embeddedColumnType)

          secondaryConstructor!!.addParameter(parameter)
          mapperParameters.add(parameter)
          mapperArguments.add(resolveMappableType(embeddedColumn).resultSetAction(index))
          index++

          embeddedTypeConstructorInvocation.addStatement("%N,", parameter)
        }

        embeddedTypeConstructorInvocation
          .unindent()
          .add(")")
        secondaryToPrimaryConstructorInputs.add(embeddedTypeConstructorInvocation.build())

        embeddedTypeClassName
      } else {
        // We have a regular column
        val columnType = resolveColumnType(column)
        val parameter = ParameterSpec(column.name, columnType)
        secondaryConstructor?.addParameter(parameter)

        // Add parameter to secondary-to-primary constructor call inputs
        secondaryToPrimaryConstructorInputs.add(CodeBlock.of("%N", parameter))

        mapperParameters.add(parameter)
        mapperArguments.add(resolveMappableType(column).resultSetAction(index))
        index++
        columnType
      }

      typeBeingDefined.addProperty(
        PropertySpec.builder(column.name, columnType)
          .initializer(column.name)
          .build(),
      )
      primaryConstructor.addParameter(column.name, columnType)
    }
    typeBeingDefined.addClassKdoc(
      classComment = "",
      tableName = null,
      properties = queryResults.map { column ->
        PropertySource(
          propertyName = column.name,
          comment = column.comment,
          sourceTable = column.table?.name,
          sourceColumn = column.originalName.ifEmpty { null },
          expression = column.computedExpression
            ?: (if (column.table == null) column.provenanceExpression else null)
            ?: "",
        )
      },
      sql = queryText,
      reservedWords = reservedWords,
    )
    typeBeingDefined.primaryConstructor(primaryConstructor.build())
    if (secondaryConstructor != null) {
      secondaryConstructor.callThisConstructor(secondaryToPrimaryConstructorInputs)
      typeBeingDefined.addFunction(secondaryConstructor.build())
    }

    val returnType = ReturnType.Row(nameOfTypeBeingDefined, mapperArguments, mapperParameters)
    queryModels.add(returnType to typeBeingDefined.build())
    return returnType
  }

  /**
   * Resolves the Kotlin [TypeName] for a column, with support for domain type resolution.
   *
   * Postgres domains (e.g., `CREATE DOMAIN email AS text`) are resolved to their base types
   * by analyzing query parameters. This method handles both standard types and domains.
   *
   * Uses [SqlMappable.typeName], which generated types (like enum classes) can provide directly
   * without needing a [kotlin.reflect.KClass] at generator time.
   *
   * [SqlMappable.typeName] of an array column is already the array type.
   */
  fun resolveColumnType(column: Column): TypeName =
    resolveMappableType(column).typeName.copy(nullable = !column.notNull)

  /**
   * Resolves the [SqlMappable] for a column.
   *
   * Resolution precedence: column override → type override → standard → enum → domain → error.
   */
  fun resolveMappableType(column: Column): SqlMappable {
    val typeName = column.type.name

    return tryResolveColumnOverride(column)
      ?: tryResolveTypeOverride(typeName, column.notNull, column.isArray)
      ?: tryResolveStandardType(typeName, column.notNull, column.isArray)
      ?: tryResolveEnumType(typeName, column.notNull, column.isArray)
      ?: tryResolveDomainType(typeName, column.notNull, column.isArray)
      ?: error("Postgres type $typeName for column ${column.fullyQualifiedName} is not mapped to a Kotlin type")
  }

  /**
   * Returns an adapted [SqlMappable] if the column has a column-level user override, or `null`.
   */
  private fun tryResolveColumnOverride(column: Column): SqlMappable? {
    val tableName = column.table?.name ?: return null
    val columnName = column.originalName.ifEmpty { column.name }
    // Truncated on both sides so the lookup stays symmetric with columnLevelOverrides' own keys,
    // whatever the caller built this Column from.
    val mapping = columnLevelOverrides[truncateIdentifier(tableName) to truncateIdentifier(columnName)]
      ?: return null
    return buildUserConfiguredMappable(mapping, column.type.name, column.notNull, column.isArray)
  }

  /**
   * Returns an adapted [SqlMappable] if [typeName] has a type-level user override, or `null`.
   */
  private fun tryResolveTypeOverride(typeName: String, notNull: Boolean, isArray: Boolean): SqlMappable? {
    val mapping = typeLevelOverrides[typeName] ?: return null
    return buildUserConfiguredMappable(mapping, typeName, notNull, isArray)
  }

  /**
   * Builds an adapted [SqlMappable] for a user-configured type mapping.
   *
   * Resolves the JDBC wire type for the Postgres type, then creates either an
   * [AdaptedTypeSqlMappable] (scalar) or [AdaptedArrayTypeSqlMappable] (array) with
   * the user's application type and adapter property name.
   *
   * @throws IllegalStateException if [postgresType] has no [WireCodec], or if [isArray] is `true` and
   *   [postgresType] is a domain over an array type.
   */
  @Throws(IllegalStateException::class)
  private fun buildUserConfiguredMappable(
    mapping: TypeMapping,
    postgresType: String,
    notNull: Boolean,
    isArray: Boolean,
  ): SqlMappable {
    val applicationTypeName = parseTypeName(mapping.kotlinType)
    val adapterPropertyName = userAdapterPropertyName(mapping)
    val codec = resolveAdapterWireCodec(postgresType)

    if (isArray) {
      domainsByName[postgresType]?.let { rejectArrayOfArrayBasedDomain(postgresType, it) }
      return AdaptedArrayTypeSqlMappable(
        applicationTypeName = applicationTypeName,
        adapterPropertyName = adapterPropertyName,
        columnNotNull = notNull,
        postgresTypeName = postgresType,
        elementCodec = codec,
        domainBaseTypeName = domainsByName[postgresType]?.baseType,
      )
    }
    return AdaptedTypeSqlMappable(applicationTypeName, adapterPropertyName, notNull, codec)
  }

  /**
   * Resolves the [WireCodec] that a user-configured adapter converts to and from.
   *
   * An enum resolves to [ENUM_CODEC], and a domain to the codec of its base type.
   *
   * @param postgresType Postgres type name of the mapped type or column.
   * @throws IllegalStateException if [postgresType] has no [WireCodec].
   */
  @Throws(IllegalStateException::class)
  private fun resolveAdapterWireCodec(postgresType: String): WireCodec {
    if (postgresType in enumsByName) return ENUM_CODEC
    val domain = domainsByName[postgresType]
    if (domain != null) return resolveAdapterWireCodec(domain.baseType)
    return resolveWireCodec(postgresType)
      ?: error(
        "Postgres type '$postgresType' cannot be used with a custom adapter — " +
          "no JDBC type mapping is available.",
      )
  }

  /**
   * Returns an adapted [SqlMappable] if [typeName] matches a known Postgres enum type, or `null`.
   *
   * For scalar columns, returns [AdaptedTypeSqlMappable]. For array columns (e.g., `mood[]`),
   * returns [AdaptedArrayTypeSqlMappable] which generates per-element adapter decode/encode calls.
   */
  private fun tryResolveEnumType(typeName: String, notNull: Boolean, isArray: Boolean): SqlMappable? {
    val enumDefinition = enumsByName[typeName] ?: return null
    val adapterType = GeneratedAdapterType.Enum(enumDefinition, packageName)
    referencedAdapterTypeSet.add(adapterType)

    if (isArray) {
      return AdaptedArrayTypeSqlMappable(
        applicationTypeName = adapterType.className,
        adapterPropertyName = adapterType.adapterPropertyName,
        columnNotNull = notNull,
        postgresTypeName = typeName,
        elementCodec = ENUM_CODEC,
        domainBaseTypeName = null,
      )
    }
    return AdaptedTypeSqlMappable(adapterType.className, adapterType.adapterPropertyName, notNull, ENUM_CODEC)
  }

  /** Returns the [SqlMappable] for a standard Postgres type, or `null` if not recognized. */
  private fun tryResolveStandardType(typeName: String, notNull: Boolean, isArray: Boolean): SqlMappable? {
    if (!isArray) return resolveBaseType(typeName, notNull)

    // oid[] diverges from scalar oid: resolveBaseType maps scalar oid to Blob (pgjdbc's setBlob
    // creates a large object and stores its oid), but an array of large-object handles has no
    // coherent JDBC semantics, and real-world oid[] columns hold plain catalog identifiers. oid is
    // an unsigned 32-bit integer, so Long (not Int) is required to hold values above Int.MAX_VALUE.
    //
    // Long is wider than oid's valid range of 0..4294967295, and the driver does not reject values
    // outside it symmetrically: a negative Long silently wraps to its unsigned 32-bit equivalent on
    // write (`-1L` is stored and read back as `4294967295`), with no error, while a value above
    // 4294967295 is rejected by Postgres with "value out of range". Callers must keep bound values
    // within `0..4294967295` themselves; this mapping does not validate that range.
    if (typeName == "oid" || typeName == "pg_catalog.oid") {
      val elementCodec = POSTGRES_BASE_TYPES.getValue("int8").codec
      return ScalarSqlMappable(ArrayWireCodec(elementCodec, postgresArrayElementTypeName(typeName)), notNull)
    }

    val elementCodec = POSTGRES_BASE_TYPES[typeName.removePrefix("pg_catalog.")]?.codec ?: return null
    return ScalarSqlMappable(ArrayWireCodec(elementCodec, postgresArrayElementTypeName(typeName)), notNull)
  }

  /**
   * Returns an adapted [SqlMappable] if [typeName] matches a known Postgres domain type, or `null`.
   *
   * For scalar columns, returns [AdaptedTypeSqlMappable]. For array columns (e.g., `email[]`),
   * returns [AdaptedArrayTypeSqlMappable] which generates per-element adapter decode/encode calls.
   *
   * [Domain.baseType] is always terminal (see its KDoc), but Postgres also allows a domain over an
   * array type (`CREATE DOMAIN int_set AS int[]`), which arrives here as a `baseType` like
   * `"_int4"`. That is supported for a scalar column of such a domain (`int_set`) — [codec]
   * resolves to an [ArrayWireCodec] and [AdaptedTypeSqlMappable] handles it exactly like any other
   * adapted type, with the value class wrapping `List<Int?>` (see
   * [domainKotlinPropertyType]'s KDoc for why not `Array<Int?>`). Two shapes still fail fast, each with a diagnostic
   * naming the domain, its base type, and the reason:
   * - an array column of an array-based domain (`int_set[]`, `isArray == true` here): decoding a
   *   `getArray` of `int[]` values as though each were a scalar element has no defined behavior,
   *   and is rejected before [codec] is even resolved.
   * - a scalar domain whose array base type [resolveWireCodec] itself cannot resolve: `_oid`
   *   (excluded explicitly — see [resolveWireCodec]'s KDoc), an array of an enum (`_mood`), or an
   *   array of a domain (`_email`) — each unsupported for the reason [unsupportedDomainBaseTypeMessage]
   *   names.
   */
  private fun tryResolveDomainType(typeName: String, notNull: Boolean, isArray: Boolean): SqlMappable? {
    val domain = domainsByName[typeName] ?: return null
    val adapterType = GeneratedAdapterType.Domain(domain, packageName)
    referencedAdapterTypeSet.add(adapterType)

    if (isArray) rejectArrayOfArrayBasedDomain(typeName, domain)

    val codec = resolveWireCodec(domain.baseType) ?: error(unsupportedDomainBaseTypeMessage(domain))

    if (isArray) {
      return AdaptedArrayTypeSqlMappable(
        applicationTypeName = adapterType.className,
        adapterPropertyName = adapterType.adapterPropertyName,
        columnNotNull = notNull,
        postgresTypeName = typeName,
        elementCodec = codec,
        domainBaseTypeName = domain.baseType,
      )
    }
    return AdaptedTypeSqlMappable(adapterType.className, adapterType.adapterPropertyName, notNull, codec)
  }

  /**
   * Rejects an array column whose element type is a domain over an array type (`int_set[]` for
   * `CREATE DOMAIN int_set AS int[]`). Does nothing for any other [domain].
   *
   * @param typeName Postgres type name of the array's element type, the name of [domain].
   * @throws IllegalStateException if [domain]'s [Domain.baseType] is an array type.
   */
  @Throws(IllegalStateException::class)
  private fun rejectArrayOfArrayBasedDomain(typeName: String, domain: Domain) {
    if (!domain.baseType.startsWith("_")) return
    error(
      "Column type '$typeName[]' uses domain ${domain.name} (over array type ${domain.baseType}) " +
        "as an array element — Norm does not support an array column whose element type is an " +
        "array-based domain.",
    )
  }

  /**
   * Builds the diagnostic message for [tryResolveDomainType] when [resolveWireCodec] cannot
   * resolve [Domain.baseType], naming the domain, the base type, and the specific reason —
   * distinguishing `_oid`, an array of an enum, and an array of a domain.
   */
  private fun unsupportedDomainBaseTypeMessage(domain: Domain): String {
    if (!domain.baseType.startsWith("_")) {
      return "Domain ${domain.name} has unsupported base type: ${domain.baseType}"
    }

    val elementTypeName = domain.baseType.removePrefix("_")
    val reason = when {
      domain.baseType == "_oid" ->
        "oid[] is unsupported as a domain base type: scalar oid maps to Blob, which would silently " +
          "contradict a plain oid[] column's own Long mapping"
      elementTypeName in enumsByName ->
        "its element type ($elementTypeName) is an enum, and Norm does not support a domain over an " +
          "array of an enum"
      elementTypeName in domainsByName ->
        "its element type ($elementTypeName) is itself a domain, and Norm does not support a domain " +
          "over an array of a domain"
      else ->
        "its element type ($elementTypeName) is not a Postgres base type Norm maps to Kotlin"
    }
    return "Domain ${domain.name} is over an array type (${domain.baseType}), which is unsupported: $reason."
  }

  /**
   * Maps a Postgres type name to its base [SqlMappable], or `null` if not recognized.
   *
   * [typeName] may carry a `pg_catalog.` qualification (e.g. `pg_catalog.int4`); it is stripped
   * once here, so every entry in [POSTGRES_BASE_TYPES] accepts both the qualified and unqualified spelling without
   * needing its own branch for each.
   */
  private fun resolveBaseType(typeName: String, notNull: Boolean): SqlMappable? =
    POSTGRES_BASE_TYPES[typeName.removePrefix("pg_catalog.")]?.let { ScalarSqlMappable(it.codec, notNull) }
}

/**
 * Returns the [ClassName] for the data class generated for a Postgres table.
 *
 * @param table The table definition from the catalog.
 * @param packageName The package in which the data class is generated.
 */
internal fun tableClassName(table: Table, packageName: String): ClassName =
  ClassName(packageName, table.rel.name.snakeToCamelCase().titleCase())

/**
 * A single adapter constructor parameter for the generated `PostgresQueries` implementation.
 *
 * @property propertyName The constructor parameter (and private property) name.
 * @property adapterType The `ColumnAdapter<Application, Database>` type of the parameter.
 * @property defaultClass The adapter class to instantiate as the parameter's default value
 *   (`= DefaultClass()`), or `null` for user-configured adapters, which have no default and must be
 *   supplied explicitly.
 * @property source Describes what generates the parameter, for error messages.
 */
internal data class AdapterParameter(
  val propertyName: String,
  val adapterType: TypeName,
  val defaultClass: ClassName?,
  val source: String,
)
