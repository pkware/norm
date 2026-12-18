package norm.generator

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LambdaTypeName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.TypeVariableName
import com.squareup.kotlinpoet.UNIT

private val NORM_DRIVER = ClassName(RUNTIME_PACKAGE, "NormDriver")
private val CONNECTION_PROVIDER = ClassName(RUNTIME_PACKAGE, "ConnectionProvider")
private val TRANSACTIONAL_CONNECTION_PROVIDER = ClassName(RUNTIME_PACKAGE, "TransactionalConnectionProvider")
private val TRANSACTION_SCOPE = ClassName(RUNTIME_PACKAGE, "TransactionScope")
private val ROLLBACK_EXCEPTION = ClassName(RUNTIME_PACKAGE, "RollbackException")
private val SQL_EXCEPTION = ClassName("java.sql", "SQLException")
private val ILLEGAL_STATE_EXCEPTION = ClassName("kotlin", "IllegalStateException")
private val TRANSACTABLE = ClassName(RUNTIME_PACKAGE, "Transactable")

/**
 * Generates Kotlin models and query files for use with the Norm runtime.
 *
 * @param catalog The Postgres schema catalog.
 * @param queries The queries for which to generate code.
 * @param packageName The package in which to generate code.
 * @param frameworks The frameworks for which to generate DI annotations and connection providers.
 * @param reservedWords The connected PostgreSQL server's reserved keywords, from
 *   [JdbcAnalyzer.fetchReservedWords] — used when rendering a `` `table.column` `` KDoc source
 *   reference for a relation or column named after a reserved word (`order`, `user`), which
 *   PostgreSQL rejects with a syntax error unless quoted. Has no default because the set must come
 *   from the server this run targets.
 * @param typeMappings User-configured type/column overrides. Type-level overrides suppress
 *   auto-generation of the matching enum or domain. Duplicate entries are ignored.
 * @param dataSourceName Name of the data source the generated beans bind to, or `null` to inject the unqualified
 *   `javax.sql.DataSource`. It qualifies the data source with `@Named` for the Micronaut frameworks and with
 *   `@Qualifier` for [Framework.SPRING_DATA]. Requires [frameworks] to hold exactly one framework.
 * @return The generated files. File names include the package hierarchy.
 * @throws IllegalStateException if two unequal [typeMappings] target the same Postgres type or column.
 *   Also thrown if two adapters share a property name, whether user-configured or generated for a
 *   referenced enum or domain.
 * @throws IllegalArgumentException if [dataSourceName] is blank, or is set while [frameworks] does not hold exactly
 *   one framework.
 */
@Throws(IllegalStateException::class, IllegalArgumentException::class)
public fun generateCode(
  catalog: Catalog,
  queries: List<Query>,
  packageName: String,
  frameworks: Set<Framework>,
  reservedWords: Set<String>,
  typeMappings: List<TypeMapping> = emptyList(),
  dataSourceName: String? = null,
): List<GeneratedFile> = renderCode(
  catalog,
  queries,
  packageName,
  frameworks,
  reservedWords,
  typeMappings,
  QueryClassNames("Queries", "PostgresQueries"),
  emitConnectionProviders = true,
  dataSourceName,
)

/**
 * Generates the code for queries that only one source set compiles, such as tests.
 *
 * The result holds `<SourceSetName>Queries`, `Postgres<SourceSetName>Queries` and the types only
 * [sourceSetQueries] need. A file [generateCode] produces for [mainQueries] at the same path is left out when
 * its contents are identical, so the main and source set output compile together in one module. No CRUD methods
 * and no connection providers are generated.
 *
 * @param catalog The Postgres schema catalog.
 * @param mainQueries The queries [generateCode] receives for the main source set.
 * @param sourceSetQueries The queries for which to generate code.
 * @param sourceSetName Name of the Kotlin source set, such as `test`.
 * @param packageName The package in which to generate code.
 * @param frameworks The frameworks for which to generate DI annotations.
 * @param reservedWords The connected PostgreSQL server's reserved keywords, see [generateCode].
 * @param typeMappings User-configured type/column overrides, see [generateCode].
 * @param dataSourceName Name of the data source the generated beans bind to, see [generateCode].
 * @return The generated files that main generation does not produce. File names include the package hierarchy.
 * @throws IllegalStateException if a file shares its path with a file of different contents generated for
 *   [mainQueries]. Also thrown for the conditions [generateCode] documents.
 * @throws IllegalArgumentException for the [dataSourceName] conditions [generateCode] documents.
 */
@Throws(IllegalStateException::class, IllegalArgumentException::class)
public fun generateSourceSetCode(
  catalog: Catalog,
  mainQueries: List<Query>,
  sourceSetQueries: List<Query>,
  sourceSetName: String,
  packageName: String,
  frameworks: Set<Framework>,
  reservedWords: Set<String>,
  typeMappings: List<TypeMapping> = emptyList(),
  dataSourceName: String? = null,
): List<GeneratedFile> {
  val mainFiles = generateCode(
    catalog,
    mainQueries,
    packageName,
    frameworks,
    reservedWords,
    typeMappings,
    dataSourceName,
  )
    .associateBy(GeneratedFile::name)
  val interfaceName = "${sourceSetName.titleCase()}Queries"
  val sourceSetFiles = renderCode(
    catalog,
    sourceSetQueries,
    packageName,
    frameworks,
    reservedWords,
    typeMappings,
    QueryClassNames(interfaceName, "Postgres$interfaceName"),
    emitConnectionProviders = false,
    dataSourceName,
  )
  return sourceSetFiles.filter { file ->
    val mainFile = mainFiles[file.name] ?: return@filter true
    check(mainFile.contents == file.contents) {
      val typeName = file.name.substringAfterLast('/').removeSuffix(".kt")
      "The $sourceSetName queries generate type '$typeName' differently from the main queries. " +
        "Rename the query or type in one of them so both can compile together."
    }
    false
  }
}

private data class QueryClassNames(val interfaceName: String, val implementationName: String)

private fun renderCode(
  catalog: Catalog,
  queries: List<Query>,
  packageName: String,
  frameworks: Set<Framework>,
  reservedWords: Set<String>,
  typeMappings: List<TypeMapping>,
  names: QueryClassNames,
  emitConnectionProviders: Boolean,
  dataSourceName: String?,
): List<GeneratedFile> {
  requireDataSourceNameSupported(dataSourceName, frameworks)
  val typeRepository = TypeRepository(packageName, catalog, typeMappings, reservedWords)

  val resolvedQueries = queries.map { SqlStatement(catalog, it, typeRepository) }
  val queriesInterface = ClassName(packageName, names.interfaceName)
  val interfaceCode = generateQueryInterface(resolvedQueries, names.interfaceName, frameworks)

  val adapterTypeSpecs = typeRepository.referencedAdapterTypes
    .sortedBy { it.postgresName }
    .flatMap { it.typeSpecs(frameworks) }

  val adapterParameters = typeRepository.adapterParameters()

  val classCode = generateQueryImplementation(
    resolvedQueries,
    names.implementationName,
    queriesInterface,
    frameworks,
    adapterParameters,
    dataSourceName,
  )
  val connectionProviders =
    if (emitConnectionProviders) generateConnectionProviders(packageName, frameworks, dataSourceName) else emptyList()

  val typeSpecFiles = (
    sequenceOf(
      interfaceCode,
      classCode,
    ) + typeRepository.requiredTypes + adapterTypeSpecs
    ).map { if (dataSourceName == null) it else it.withQualifiedComponentName(packageName) }
    .map {
      val fileSpec = FileSpec.builder(packageName, "${it.name}.kt")
        .addType(it)
        .build()
      val contents = buildString { fileSpec.writeTo(this) }
      GeneratedFile(packageName.replace('.', '/') + "/" + fileSpec.name, contents)
    }
    .toList()
  return typeSpecFiles + connectionProviders
}

private fun generateQueryImplementation(
  queries: List<SqlStatement>,
  implementationName: String,
  interfaceType: ClassName,
  frameworks: Set<Framework>,
  adapterParameters: List<AdapterParameter>,
  dataSourceName: String?,
): TypeSpec {
  val managesTransactions = usesNormManagedTransactions(frameworks)
  val connectionProviderParameter = connectionProviderParameter(frameworks, interfaceType.packageName, dataSourceName)
  val constructorBuilder = FunSpec.constructorBuilder()
    .addParameter(connectionProviderParameter)

  val classBuilder = TypeSpec.classBuilder(implementationName)
    .addSuperinterface(interfaceType)

  if (managesTransactions) {
    classBuilder.addProperty(
      PropertySpec.builder("connectionProvider", connectionProviderParameter.type, KModifier.PRIVATE)
        .initializer("connectionProvider")
        .build(),
    )
    classBuilder.addFunction(transactionOverride())
    classBuilder.addFunction(transactionWithResultOverride())
  }

  for (param in adapterParameters) {
    val paramBuilder = ParameterSpec.builder(param.propertyName, param.adapterType)
    if (param.defaultClass != null) {
      paramBuilder.defaultValue("%T()", param.defaultClass)
    }
    constructorBuilder.addParameter(paramBuilder.build())
    classBuilder.addProperty(
      PropertySpec.builder(param.propertyName, param.adapterType, KModifier.PRIVATE)
        .initializer(param.propertyName)
        .build(),
    )
  }

  classBuilder.primaryConstructor(constructorBuilder.build())
    .addProperty(
      PropertySpec.builder("driver", NORM_DRIVER, KModifier.PRIVATE)
        .initializer("%T(connectionProvider)", NORM_DRIVER)
        .build(),
    )

  addDependencyInjectionAnnotations(classBuilder, frameworks, interfaceType)

  queries.forEach(classBuilder::addSqlStatementImplementationMethod)

  return classBuilder.build()
}

/**
 * Builds the `connectionProvider` constructor parameter of a generated queries class.
 *
 * A named [Framework.MICRONAUT_DATA] or [Framework.SPRING_DATA] database injects the provider class generated into
 * [packageName], since only that database generates it. A named [Framework.MICRONAUT] database selects its
 * `TransactionalConnectionProvider` with `@Named`.
 */
private fun connectionProviderParameter(
  frameworks: Set<Framework>,
  packageName: String,
  dataSourceName: String?,
): ParameterSpec {
  val framework = frameworks.singleOrNull()
  if (dataSourceName == null || framework == null) {
    val type = if (usesNormManagedTransactions(frameworks)) TRANSACTIONAL_CONNECTION_PROVIDER else CONNECTION_PROVIDER
    return ParameterSpec.builder("connectionProvider", type).build()
  }
  return when (framework) {
    Framework.MICRONAUT -> ParameterSpec.builder("connectionProvider", TRANSACTIONAL_CONNECTION_PROVIDER)
      .addAnnotation(AnnotationSpec.builder(JAKARTA_NAMED).addMember("%S", dataSourceName).build())
      .build()
    Framework.MICRONAUT_DATA, Framework.SPRING_DATA ->
      ParameterSpec.builder("connectionProvider", ClassName(packageName, framework.connectionProviderTemplate)).build()
  }
}

/**
 * Names the Spring bean of a `@Component` type after its fully qualified class name.
 *
 * Spring names a component after its simple class name by default, so the `PostgresQueries` of two databases would
 * register the same bean name.
 */
private fun TypeSpec.withQualifiedComponentName(packageName: String): TypeSpec {
  val component = AnnotationSpec.builder(SPRING_COMPONENT).build()
  if (component !in annotations) return this
  val namedComponent = AnnotationSpec.builder(SPRING_COMPONENT).addMember("%S", "$packageName.$name").build()
  return toBuilder().apply { annotations.replaceAll { if (it == component) namedComponent else it } }.build()
}

private fun throwsAnnotation(vararg exceptions: ClassName): AnnotationSpec = AnnotationSpec.builder(Throws::class)
  .apply { exceptions.forEach { addMember("%T::class", it) } }
  .build()

private fun transactionOverride(): FunSpec = FunSpec.builder("transaction")
  .addModifiers(KModifier.OVERRIDE)
  .addAnnotation(throwsAnnotation(SQL_EXCEPTION, ILLEGAL_STATE_EXCEPTION))
  .addParameter("readOnly", Boolean::class)
  .addParameter("body", LambdaTypeName.get(receiver = TRANSACTION_SCOPE, returnType = UNIT))
  .addStatement("connectionProvider.transaction(readOnly, body)")
  .build()

private fun transactionWithResultOverride(): FunSpec {
  val result = TypeVariableName("R")
  return FunSpec.builder("transactionWithResult")
    .addModifiers(KModifier.OVERRIDE)
    .addAnnotation(throwsAnnotation(SQL_EXCEPTION, ILLEGAL_STATE_EXCEPTION, ROLLBACK_EXCEPTION))
    .addTypeVariable(result)
    .addParameter("readOnly", Boolean::class)
    .addParameter("body", LambdaTypeName.get(receiver = TRANSACTION_SCOPE, returnType = result))
    .returns(result)
    .addStatement("return connectionProvider.transactionWithResult(readOnly, body)")
    .build()
}

private fun addDependencyInjectionAnnotations(
  classBuilder: TypeSpec.Builder,
  frameworks: Set<Framework>,
  missingBeanType: TypeName,
) {
  frameworks.flatMap { it.queriesAnnotations(missingBeanType) }.forEach { classBuilder.addAnnotation(it) }
}

/**
 * Whether transactions are managed by Norm's own `norm.Transactable` API (backed by a
 * `norm.TransactionalConnectionProvider`), without a framework's `@Transactional`.
 */
private fun usesNormManagedTransactions(frameworks: Set<Framework>): Boolean =
  frameworks.none { it.delegatesTransactions }

private fun generateQueryInterface(
  queries: List<SqlStatement>,
  interfaceName: String,
  frameworks: Set<Framework>,
): TypeSpec {
  val interfaceBuilder = TypeSpec.interfaceBuilder(interfaceName)

  if (usesNormManagedTransactions(frameworks)) {
    // Data-integration frameworks route transactions through @Transactional and the concrete class has no
    // transaction methods, so declaring them here would break the implements relationship.
    interfaceBuilder.addSuperinterface(TRANSACTABLE)
  }

  queries.forEach(interfaceBuilder::addSqlStatementInterfaceMethod)

  return interfaceBuilder.build()
}

private const val PACKAGE_PLACEHOLDER = "packages.placeholder"

/** Replaced by the data source name as a Kotlin string literal. */
private const val DATA_SOURCE_NAME_PLACEHOLDER = "DATA_SOURCE_NAME_PLACEHOLDER"

/**
 * Throws unless [dataSourceName] is `null`, or is not blank and [frameworks] holds exactly one framework.
 */
@Throws(IllegalArgumentException::class)
private fun requireDataSourceNameSupported(dataSourceName: String?, frameworks: Set<Framework>) {
  if (dataSourceName == null) return
  require(dataSourceName.isNotBlank()) { "dataSourceName must not be blank." }
  require(frameworks.size == 1) {
    "dataSourceName requires exactly one framework, but frameworks are $frameworks."
  }
}

/**
 * Loads one [ConnectionProvider] implementation per framework from its template resource.
 *
 * The implementations have no per-schema variation, so they ship as plain `.kt` templates with a package
 * placeholder and bypass KotlinPoet.
 *
 * @param dataSourceName Name of the data source the providers bind to, or `null` for the unqualified one.
 * @return the [GeneratedFile]s to include in the generated output. Empty when no frameworks are configured.
 */
private fun generateConnectionProviders(
  packageName: String,
  frameworks: Set<Framework>,
  dataSourceName: String?,
): List<GeneratedFile> = frameworks.map { framework ->
  val className = framework.connectionProviderTemplate
  if (dataSourceName == null) {
    loadTemplate(packageName, className, className)
  } else {
    val nameLiteral = CodeBlock.of("%S", dataSourceName).toString()
    loadTemplate(packageName, "named/$className", className, mapOf(DATA_SOURCE_NAME_PLACEHOLDER to nameLiteral))
  }
}

/**
 * Renders the `.kt` template resource [templateName] as the file of [className] in [packageName].
 *
 * Each key of [substitutions] is replaced by its value.
 */
private fun loadTemplate(
  packageName: String,
  templateName: String,
  className: String,
  substitutions: Map<String, String> = emptyMap(),
): GeneratedFile {
  val resourcePath = "/norm/generator/$templateName.kt"
  val template = object {}.javaClass.getResourceAsStream(resourcePath)
    ?.bufferedReader()?.readText()
    ?: error("Template resource not found: $resourcePath")
  val contents = substitutions.entries.fold(template.replace(PACKAGE_PLACEHOLDER, packageName)) { text, (key, value) ->
    text.replace(key, value)
  }
  val path = packageName.replace('.', '/') + "/$className.kt"
  return GeneratedFile(path, contents)
}
