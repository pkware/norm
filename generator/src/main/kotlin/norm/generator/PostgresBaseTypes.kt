package norm.generator

import com.squareup.kotlinpoet.asClassName
import com.squareup.kotlinpoet.asTypeName
import java.math.BigDecimal
import java.sql.Blob
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetTime
import java.util.UUID

/**
 * Wire codec for each Postgres base type name Norm maps to Kotlin, keyed by canonical or SQL-standard
 * spelling. Read through [resolveWireCodec].
 *
 * Includes the `serial` pseudo-types, which a plain column can report but which can never be a
 * domain's base type.
 */
internal val POSTGRES_BASE_TYPES: Map<String, WireCodec> = buildMap {
  fun register(codec: WireCodec, vararg names: String) {
    for (name in names) {
      check(put(name, codec) == null) { "duplicate base type name: $name" }
    }
  }

  register(
    PrimitiveCodec(Short::class.asTypeName(), "Short", "SMALLINT"),
    "smallserial",
    "serial2",
    "smallint",
    "int2",
  )

  register(
    PrimitiveCodec(Int::class.asTypeName(), "Int", "INTEGER"),
    "serial",
    "serial4",
    "integer",
    "int",
    "int4",
  )

  register(
    PrimitiveCodec(Long::class.asTypeName(), "Long", "BIGINT"),
    "bigserial",
    "serial8",
    "bigint",
    "int8",
  )

  register(
    PrimitiveCodec(Float::class.asTypeName(), "Float", "REAL"),
    "real",
    "float4",
  )

  register(
    PrimitiveCodec(Double::class.asTypeName(), "Double", "DOUBLE"),
    "float",
    "double precision",
    "float8",
  )

  register(
    PrimitiveCodec(Boolean::class.asTypeName(), "Boolean", "BOOLEAN"),
    "bool",
    "boolean",
  )

  register(
    ObjectGetterCodec(BigDecimal::class.asTypeName(), "getBigDecimal", "setBigDecimal", "NUMERIC"),
    "numeric",
  )

  // json and jsonb require setObject(..., Types.OTHER): Postgres JDBC rejects setString() for both
  // in prepared statements, just as it does for enum columns. ENUM_CODEC reuses this exact codec, so
  // the binding for a plain json/jsonb column and for an enum column can never drift apart.
  register(
    TypesOtherCodec(String::class.asTypeName(), "getString", "OTHER"),
    "json",
    "jsonb",
  )

  register(
    ObjectGetterCodec(String::class.asTypeName(), "getString", "setString", "VARCHAR"),
    "text",
    "varchar",
    "bpchar",
    "string",
  )

  // pgjdbc's setBlob() creates a Postgres large object and stores its oid, through the plain named
  // getBlob()/setBlob() methods. resolveWireCodec maps oid[] separately.
  register(
    ObjectGetterCodec(Blob::class.asTypeName(), "getBlob", "setBlob", "BLOB"),
    "oid",
  )

  // java.sql.ResultSet.getBytes/PreparedStatement.setBytes are plain named methods for bytea,
  // needing no class-hint.
  register(
    ObjectGetterCodec(ByteArray::class.asTypeName(), "getBytes", "setBytes", "BINARY"),
    "bytea",
  )

  // xid, xid8, tid, and cid are transaction/tuple identifiers (xmin/xmax report as xid, ctid as
  // tid), useful only for equality comparison, never arithmetic. Neither Long nor BigInteger fits:
  // xid8's range is unsigned 64-bit, so a value like 18446744073709551615 overflows getLong()
  // outright, and tid's text form ("(0,1)", a block/offset pair) is not numeric at all — getLong()
  // throws on it too. setLong() and setString() are both rejected by Postgres for these types
  // ("operator does not exist: xid = bigint" / "... = character varying"). getString() and
  // setObject(..., Types.OTHER) are the one read/write pair verified to work for all four, so this
  // reuses the same TypesOtherCodec as json/jsonb.
  register(
    TypesOtherCodec(String::class.asTypeName(), "getString", "OTHER"),
    "xid",
    "xid8",
    "tid",
    "cid",
  )

  // pgjdbc's plain getObject(int) returns java.sql.Date/Time/Timestamp for date/time/timetz/
  // timestamp columns, not the java.time type, so the read needs the class-qualified
  // getObject(int, Class) overload (ClassHintedObjectCodec). The write side needs no such
  // qualification: PgPreparedStatement.setObject(int, Object) already dispatches on the runtime
  // type of a LocalDate/LocalTime/OffsetTime/LocalDateTime/OffsetDateTime argument directly
  // (pgjdbc 42.7.13's source).
  register(
    ClassHintedObjectCodec(LocalDate::class.asClassName(), "DATE"),
    "date",
  )

  register(
    ClassHintedObjectCodec(LocalTime::class.asClassName(), "TIME"),
    "time",
  )

  register(
    ClassHintedObjectCodec(OffsetTime::class.asClassName(), "TIME_WITH_TIMEZONE"),
    "timetz",
  )

  register(
    ClassHintedObjectCodec(LocalDateTime::class.asClassName(), "TIMESTAMP"),
    "timestamp",
  )

  // InstantViaOffsetDateTimeCodec's wire representation is OffsetDateTime (read via the
  // class-qualified getObject, written via plain setObject — both checked against pgjdbc's source
  // the same way as the other java.time entries above), but the Kotlin representation is Instant,
  // via a `.toInstant()`/`OffsetDateTime.ofInstant(...)` conversion — see
  // InstantViaOffsetDateTimeCodec's KDoc.
  register(
    InstantViaOffsetDateTimeCodec,
    "timestamptz",
  )

  // java.sql.ResultSet.getObject(int) is declared to return Object, so a bare getObject(index) call
  // is statically Any in Kotlin regardless of what pgjdbc returns at runtime — PgResultSet's
  // internalGetObject does special-case the Postgres "uuid" type by name and hands back a
  // java.util.UUID instance (per pgjdbc 42.7.13's source), but that's a runtime fact, not a static
  // type, and a `ColumnAdapter<Application, UUID>.decode` call requires a statically-typed UUID
  // argument. The class-qualified getObject(int, Class) overload (ClassHintedObjectCodec) fixes the
  // static type; pgjdbc's PgResultSet#getObject(int, Class<T>) explicitly special-cases
  // `type == UUID.class` by delegating to the same runtime read and casting, so this is safe.
  register(
    ClassHintedObjectCodec(UUID::class.asClassName(), "OTHER"),
    "uuid",
  )
}

/**
 * Canonicalizes a Postgres type name for use as the element type of
 * [java.sql.Connection.createArrayOf].
 *
 * The driver appends `[]` to this name and looks the result up in `pg_type`, so it must be a
 * canonical `pg_type` name. [resolveWireCodec] accepts SQL spellings (`integer`, `boolean`,
 * `double precision`) and `pg_catalog.`-qualified names. `pg_type` has no row named `integer`, so
 * passing that spelling through makes `createArrayOf` fail with
 * `Unable to find server array type for provided name {0}`.
 *
 * Every branch below was checked against a live PostgreSQL 17 server via
 * `SELECT typname FROM pg_type WHERE oid = to_regtype(?)`: every alias here resolves to the
 * canonical name on its right-hand side, and every `pg_catalog.`-qualified spelling of an
 * already-canonical name (e.g. `pg_catalog.uuid`, `pg_catalog.timestamptz`) resolves to itself —
 * confirming the universal `removePrefix` below is sufficient for those without a dedicated
 * branch. `pg_catalog.boolean` and `pg_catalog.integer` do not resolve on a live server (`boolean`
 * and `integer` are SQL-standard keyword aliases recognized only unqualified, not as schema-
 * qualified `pg_catalog` names) — but that combination can never actually reach this function:
 * JDBC's `TYPE_NAME`/`getColumnTypeName` always report the canonical, unqualified name.
 *
 * `serial` and its variants need no entry: Postgres has no serial array type, so a serial column
 * can never reach the array path.
 */
internal fun postgresArrayElementTypeName(typeName: String): String =
  when (val canonical = typeName.removePrefix("pg_catalog.")) {
    "smallint" -> "int2"
    "integer", "int" -> "int4"
    "bigint" -> "int8"
    "real" -> "float4"
    "double precision", "float" -> "float8"
    "boolean" -> "bool"
    "string" -> "text"
    else -> canonical
  }

/**
 * Maps a Postgres type name to its [WireCodec], or returns `null` if Norm does not map it.
 *
 * An array result is an [ArrayWireCodec] over the element codec, with the element type named
 * through [postgresArrayElementTypeName]. An enum or domain element has no
 * [POSTGRES_BASE_TYPES] key and returns `null`.
 *
 * Scalar `oid` maps to [Blob] because pgjdbc's `setBlob` creates a large object. `oid[]`
 * maps to `Array<Long?>` because an array of large-object handles has no coherent JDBC semantics,
 * and real-world `oid[]` columns hold catalog identifiers. `oid` is an unsigned 32-bit integer, so
 * `Long` is needed for values above `Int.MAX_VALUE`.
 *
 * `Long` is wider than `oid`'s range of `0..4294967295`. The driver wraps a negative value to its
 * unsigned equivalent on write (`-1L` is read back as `4294967295`), and Postgres rejects a larger
 * value with "value out of range". Callers keep bound values within range; the mapping does not
 * validate it.
 *
 * @param typeName Postgres type name, optionally qualified with `pg_catalog.`. For an array, the
 *   name of the element type.
 * @param isArray whether the type is an array of [typeName].
 */
internal fun resolveWireCodec(typeName: String, isArray: Boolean): WireCodec? {
  val canonicalName = typeName.removePrefix("pg_catalog.")
  if (!isArray) return POSTGRES_BASE_TYPES[canonicalName]
  val elementCodec = POSTGRES_BASE_TYPES[if (canonicalName == "oid") "int8" else canonicalName] ?: return null
  return ArrayWireCodec(elementCodec, postgresArrayElementTypeName(typeName))
}

/**
 * Resolves the [WireCodec] for a [Domain.baseType].
 *
 * A name with a leading `_` is a Postgres array type whose element type is the rest of the name
 * (`"_int4"` for `CREATE DOMAIN int_set AS int[]`). Any other name is scalar. Returns `null` when
 * [resolveWireCodec] does, as for `xml`, an array of an enum, or an array of a domain.
 */
internal fun resolveDomainBaseWireCodec(baseTypeName: String): WireCodec? = if (baseTypeName.startsWith("_")) {
  resolveWireCodec(baseTypeName.removePrefix("_"), isArray = true)
} else {
  resolveWireCodec(baseTypeName, isArray = false)
}
