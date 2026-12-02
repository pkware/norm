package norm.generator

import com.squareup.kotlinpoet.ARRAY
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.ParameterizedTypeName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.TypeName
import com.squareup.kotlinpoet.TypeSpec

/**
 * Builds a `@JvmInline value class` [TypeSpec] from a Postgres domain type definition.
 *
 * Generates:
 * ```kotlin
 * @JvmInline
 * value class Email(val value: String)
 * ```
 *
 * @param domainType The domain to generate a value class for.
 */
internal fun buildDomainValueClassTypeSpec(domainType: GeneratedAdapterType.Domain): TypeSpec {
  val domain = domainType.definition
  val className = domainType.className

  val propertyType = domainKotlinPropertyType(domain.baseType)

  val builder = TypeSpec.classBuilder(className.simpleName)
    .addModifiers(KModifier.VALUE)
    .addAnnotation(JvmInline::class)
    .primaryConstructor(
      FunSpec.constructorBuilder()
        .addParameter("value", propertyType)
        .build(),
    )
    .addProperty(
      PropertySpec.builder("value", propertyType)
        .initializer("value")
        .build(),
    )

  val kdoc = buildString {
    if (domain.comment.isNotEmpty()) {
      append(domain.comment)
      append("\n\n")
    }
    append("@property value The underlying database value.")
  }
  builder.addKdoc("%L", kdoc)

  return builder.build()
}

/**
 * Builds a `ColumnAdapter` implementation [TypeSpec] for a Postgres domain type.
 *
 * Generates:
 * ```kotlin
 * class EmailAdapter : ColumnAdapter<Email, String> {
 *   override fun decode(databaseValue: String): Email = Email(databaseValue)
 *   override fun encode(value: Email): String = value.value
 * }
 * ```
 *
 * @param domainType The domain to generate an adapter for.
 * @param frameworks The DI frameworks to annotate the adapter with.
 */
internal fun buildDomainAdapterTypeSpec(domainType: GeneratedAdapterType.Domain, frameworks: Set<Framework>): TypeSpec {
  val domain = domainType.definition
  val valueClassName = domainType.className
  val adapterClass = domainType.adapterClassName
  val wireKotlinType = domainType.wireType
  val adapterSupertype = COLUMN_ADAPTER.parameterizedBy(valueClassName, wireKotlinType)

  // An array-based domain's value class wraps List<Int?> while the adapter's wire type is
  // Array<Int?> (domainKotlinPropertyType's KDoc), so decode/encode must convert between them —
  // every other domain base type wraps the same Kotlin type on both sides, and a bare
  // `Email(databaseValue)`/`value.value` suffices.
  val isArrayBaseType = domain.baseType.startsWith("_")

  val decodeFunction = FunSpec.builder("decode")
    .addModifiers(KModifier.OVERRIDE)
    .addParameter("databaseValue", wireKotlinType)
    .returns(valueClassName)
    .addStatement(
      if (isArrayBaseType) "return %T(databaseValue.asList())" else "return %T(databaseValue)",
      valueClassName,
    )

  val encodeFunction = FunSpec.builder("encode")
    .addModifiers(KModifier.OVERRIDE)
    .addParameter("value", valueClassName)
    .returns(wireKotlinType)
    .addStatement(if (isArrayBaseType) "return value.value.toTypedArray()" else "return value.value")

  val classBuilder = TypeSpec.classBuilder(adapterClass)
    .addSuperinterface(adapterSupertype)
    .addFunction(decodeFunction.build())
    .addFunction(encodeFunction.build())

  addAdapterDependencyInjectionAnnotations(classBuilder, frameworks)

  return classBuilder.build()
}

/**
 * Maps a Postgres base type name to the Kotlin type JDBC delivers it as, the type a domain's
 * `ColumnAdapter` encodes to and decodes from.
 *
 * [baseTypeName] is always a terminal, non-domain Postgres type (see [Domain.baseType]'s KDoc). An
 * array type name (`"_int4"` for `CREATE DOMAIN int_set AS int[]`) returns the wire type
 * `Array<Int?>`; [domainKotlinPropertyType] returns the `List<Int?>` the value class wraps. See
 * [resolveWireCodec] for the array and `oid[]` mappings.
 *
 * Every type [resolveDomainBaseWireCodec] resolves is usable as a domain base. The [WireCodec] carries
 * the `setObject(..., Types.OTHER)` binding that `json` and `jsonb` need.
 *
 * Fails with [error] for a type Norm does not map to Kotlin (`xml`, `interval`, `money`), an array of
 * an enum, and an array of a domain. [TypeRepository.tryResolveDomainType] reports those with a more
 * specific diagnostic first.
 */
internal fun domainKotlinWireType(baseTypeName: String): TypeName =
  resolveDomainBaseWireCodec(baseTypeName)?.kotlinType ?: error("Unsupported domain base type: $baseTypeName")

/**
 * Maps a Postgres base type name to the Kotlin type the domain's value class wraps.
 *
 * Equal to [domainKotlinWireType] for every base type except an array type (`baseTypeName` like
 * `"_int4"`, for `CREATE DOMAIN int_set AS int[]`): there, [domainKotlinWireType] returns
 * `Array<Int?>` (the adapter's wire type), but this function returns `List<Int?>` instead.
 * `kotlin.Array` has identity equality, and Norm's generated row types are `@JvmRecord data class`
 * (see `test-scenarios/domains/example/example/Users.kt`), so a value class wrapping `Array` would
 * make row `equals` silently wrong whenever a query result is compared — `List`'s structural
 * equality does not have that problem. The adapter's `decode`/`encode` convert between the two
 * (`Array<Int?>.asList()` / `List<Int?>.toTypedArray()`); see [buildDomainAdapterTypeSpec].
 */
internal fun domainKotlinPropertyType(baseTypeName: String): TypeName {
  val wireType = domainKotlinWireType(baseTypeName)
  return if (wireType is ParameterizedTypeName && wireType.rawType == ARRAY) {
    LIST.parameterizedBy(wireType.typeArguments.single())
  } else {
    wireType
  }
}
