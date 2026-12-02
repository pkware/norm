package norm.generator

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isIn
import assertk.assertions.isTrue
import com.squareup.kotlinpoet.ANY
import com.squareup.kotlinpoet.ARRAY
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.INT
import com.squareup.kotlinpoet.LONG
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.asTypeName
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.Arguments
import org.junit.jupiter.params.provider.MethodSource
import java.sql.Blob
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetTime
import java.util.UUID

/**
 * Tests for PostgreSQL to Kotlin type mapping logic in TypeRepository.resolveMappableType().
 */
class ColumnTypeMappingTest {

  private val typeRepository = TypeRepository("test", Catalog())

  @Nested
  inner class IntegerTypes {
    @Test
    fun `nullable int column`() {
      val statement = createStatement(
        "SELECT age FROM person;",
        columns = listOf(column("age", type = "int4", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(Int::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null int column`() {
      val statement = createStatement(
        "SELECT id FROM person;",
        columns = listOf(column("id", type = "int4", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(INT)
    }

    @Test
    fun `various postgres integer types map correctly`() {
      val intTypes = listOf("smallint", "int2", "integer", "int4", "bigint", "int8")

      for (type in intTypes) {
        val statement = createStatement(
          "SELECT val FROM t;",
          columns = listOf(column("val", type = type)),
        )
        assertThat(statement.mappedRow.rowType.toString())
          .isIn("kotlin.Short", "kotlin.Int", "kotlin.Long")
      }
    }

    @Test
    fun `pg_catalog integer maps to Int`() {
      // resolveWireCodec accepts pg_catalog.bool/varchar/bpchar, so pg_catalog.integer must resolve
      // as the bare "integer" spelling does.
      val statement = createStatement(
        "SELECT val FROM t;",
        columns = listOf(column("val", type = "pg_catalog.integer")),
      )
      assertThat(statement.mappedRow.rowType).isEqualTo(Int::class.asTypeName())
    }
  }

  @Nested
  inner class FloatTypes {
    @Test
    fun `various postgres float types map correctly`() {
      val floatTypes = listOf("real", "float4", "double precision", "float8")

      for (type in floatTypes) {
        val statement = createStatement(
          "SELECT val FROM t;",
          columns = listOf(column("val", type = type)),
        )
        assertThat(statement.mappedRow.rowType.toString())
          .isIn("kotlin.Float", "kotlin.Double")
      }
    }
  }

  @Nested
  inner class TextTypes {
    @Test
    fun `various postgres text types map correctly`() {
      val textTypes = listOf("text", "varchar", "bpchar")

      for (type in textTypes) {
        val statement = createStatement(
          "SELECT val FROM t;",
          columns = listOf(column("val", type = type)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(String::class.asTypeName())
      }
    }

    @Test
    fun `pg_catalog text maps to String`() {
      // pg_catalog.text resolves to String just as pg_catalog.varchar/bpchar do.
      val statement = createStatement(
        "SELECT val FROM t;",
        columns = listOf(column("val", type = "pg_catalog.text")),
      )
      assertThat(statement.mappedRow.rowType).isEqualTo(String::class.asTypeName())
    }
  }

  @Nested
  inner class BooleanTypes {
    @Test
    fun `boolean type maps correctly`() {
      val statement = createStatement(
        "SELECT active FROM user;",
        columns = listOf(column("active", type = "bool")),
      )
      assertThat(statement.mappedRow.rowType).isEqualTo(Boolean::class.asTypeName())
    }

    @Test
    fun `pg_catalog boolean maps to Boolean`() {
      // pg_catalog.boolean resolves like pg_catalog.bool.
      val statement = createStatement(
        "SELECT active FROM user;",
        columns = listOf(column("active", type = "pg_catalog.boolean")),
      )
      assertThat(statement.mappedRow.rowType).isEqualTo(Boolean::class.asTypeName())
    }
  }

  @Nested
  inner class DateTypes {
    @Test
    fun `date maps to LocalDate`() {
      val statement = createStatement(
        "SELECT birth_date FROM person;",
        columns = listOf(column("birth_date", type = "date")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(LocalDate::class.asTypeName())
    }

    @Test
    fun `pg_catalog date maps to LocalDate`() {
      val statement = createStatement(
        "SELECT birth_date FROM person;",
        columns = listOf(column("birth_date", type = "pg_catalog.date")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(LocalDate::class.asTypeName())
    }

    @Test
    fun `nullable date column`() {
      val statement = createStatement(
        "SELECT birth_date FROM person;",
        columns = listOf(column("birth_date", type = "date", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(LocalDate::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null date column`() {
      val statement = createStatement(
        "SELECT birth_date FROM person;",
        columns = listOf(column("birth_date", type = "date", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(LocalDate::class.asTypeName())
    }
  }

  @Nested
  inner class TimeWithoutTimezoneTypes {
    @Test
    fun `time maps to LocalTime`() {
      val statement = createStatement(
        "SELECT start_time FROM schedule;",
        columns = listOf(column("start_time", type = "time")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(LocalTime::class.asTypeName())
    }

    @Test
    fun `pg_catalog time maps to LocalTime`() {
      val statement = createStatement(
        "SELECT start_time FROM schedule;",
        columns = listOf(column("start_time", type = "pg_catalog.time")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(LocalTime::class.asTypeName())
    }

    @Test
    fun `nullable time column`() {
      val statement = createStatement(
        "SELECT start_time FROM schedule;",
        columns = listOf(column("start_time", type = "time", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(LocalTime::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null time column`() {
      val statement = createStatement(
        "SELECT start_time FROM schedule;",
        columns = listOf(column("start_time", type = "time", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(LocalTime::class.asTypeName())
    }
  }

  @Nested
  inner class TimeWithTimezoneTypes {
    @Test
    fun `timetz maps to OffsetTime`() {
      val statement = createStatement(
        "SELECT meeting_time FROM events;",
        columns = listOf(column("meeting_time", type = "timetz")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(OffsetTime::class.asTypeName())
    }

    @Test
    fun `pg_catalog timetz maps to OffsetTime`() {
      val statement = createStatement(
        "SELECT meeting_time FROM events;",
        columns = listOf(column("meeting_time", type = "pg_catalog.timetz")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(OffsetTime::class.asTypeName())
    }

    @Test
    fun `nullable timetz column`() {
      val statement = createStatement(
        "SELECT meeting_time FROM events;",
        columns = listOf(column("meeting_time", type = "timetz", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(OffsetTime::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null timetz column`() {
      val statement = createStatement(
        "SELECT meeting_time FROM events;",
        columns = listOf(column("meeting_time", type = "timetz", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(OffsetTime::class.asTypeName())
    }
  }

  @Nested
  inner class TimestampWithoutTimezoneTypes {
    @Test
    fun `timestamp maps to LocalDateTime`() {
      val statement = createStatement(
        "SELECT created_at FROM records;",
        columns = listOf(column("created_at", type = "timestamp")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(LocalDateTime::class.asTypeName())
    }

    @Test
    fun `pg_catalog timestamp maps to LocalDateTime`() {
      val statement = createStatement(
        "SELECT created_at FROM records;",
        columns = listOf(column("created_at", type = "pg_catalog.timestamp")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(LocalDateTime::class.asTypeName())
    }

    @Test
    fun `nullable timestamp column`() {
      val statement = createStatement(
        "SELECT created_at FROM records;",
        columns = listOf(column("created_at", type = "timestamp", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(LocalDateTime::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null timestamp column`() {
      val statement = createStatement(
        "SELECT created_at FROM records;",
        columns = listOf(column("created_at", type = "timestamp", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(LocalDateTime::class.asTypeName())
    }
  }

  @Nested
  inner class TimestampWithTimezoneTypes {
    @Test
    fun `timestamptz maps to Instant`() {
      val statement = createStatement(
        "SELECT updated_at FROM records;",
        columns = listOf(column("updated_at", type = "timestamptz")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(Instant::class.asTypeName())
    }

    @Test
    fun `pg_catalog timestamptz maps to Instant`() {
      val statement = createStatement(
        "SELECT updated_at FROM records;",
        columns = listOf(column("updated_at", type = "pg_catalog.timestamptz")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(Instant::class.asTypeName())
    }

    @Test
    fun `nullable timestamptz column`() {
      val statement = createStatement(
        "SELECT updated_at FROM records;",
        columns = listOf(column("updated_at", type = "timestamptz", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(Instant::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null timestamptz column`() {
      val statement = createStatement(
        "SELECT updated_at FROM records;",
        columns = listOf(column("updated_at", type = "timestamptz", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(Instant::class.asTypeName())
    }
  }

  @Nested
  inner class UuidTypes {
    @Test
    fun `uuid maps to UUID`() {
      val statement = createStatement(
        "SELECT id FROM users;",
        columns = listOf(column("id", type = "uuid")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(UUID::class.asTypeName())
    }

    @Test
    fun `pg_catalog uuid maps to UUID`() {
      val statement = createStatement(
        "SELECT id FROM users;",
        columns = listOf(column("id", type = "pg_catalog.uuid")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(UUID::class.asTypeName())
    }

    @Test
    fun `nullable uuid column`() {
      val statement = createStatement(
        "SELECT id FROM users;",
        columns = listOf(column("id", type = "uuid", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(UUID::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null uuid column`() {
      val statement = createStatement(
        "SELECT id FROM users;",
        columns = listOf(column("id", type = "uuid", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(UUID::class.asTypeName())
    }
  }

  @Nested
  inner class ByteaTypes {
    @Test
    fun `bytea maps to ByteArray`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "bytea")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(ByteArray::class.asTypeName())
    }

    @Test
    fun `pg_catalog bytea maps to ByteArray`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "pg_catalog.bytea")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(ByteArray::class.asTypeName())
    }

    @Test
    fun `nullable bytea column`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "bytea", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(ByteArray::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null bytea column`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "bytea", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(ByteArray::class.asTypeName())
    }
  }

  @Nested
  inner class BlobTypes {
    @Test
    fun `oid maps to Blob`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "oid")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(Blob::class.asTypeName())
    }

    @Test
    fun `pg_catalog oid maps to Blob`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "pg_catalog.oid")),
      )
      assertThat(statement.mappedRow.rowType)
        .isEqualTo(Blob::class.asTypeName())
    }

    @Test
    fun `nullable oid column`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "oid", notNull = false)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(Blob::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `non-null oid column`() {
      val statement = createStatement(
        "SELECT data FROM files;",
        columns = listOf(column("data", type = "oid", notNull = true)),
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(Blob::class.asTypeName())
    }
  }

  @Nested
  inner class ArrayTypes {

    @Nested
    inner class NumericArrays {
      @Test
      fun `boolean array maps to Array of Boolean`() {
        val statement = createStatement(
          "SELECT flags FROM settings;",
          columns = listOf(column("flags", type = "bool", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Boolean::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `smallint array maps to Array of Short`() {
        val statement = createStatement(
          "SELECT values FROM data;",
          columns = listOf(column("values", type = "int2", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Short::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `int array maps to Array of Int`() {
        val statement = createStatement(
          "SELECT tags FROM post;",
          columns = listOf(column("tags", type = "int4", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Int::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `bigint array maps to Array of Long`() {
        val statement = createStatement(
          "SELECT ids FROM batch;",
          columns = listOf(column("ids", type = "int8", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Long::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `float array maps to Array of Float`() {
        val statement = createStatement(
          "SELECT measurements FROM sensor;",
          columns = listOf(column("measurements", type = "float4", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Float::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `double array maps to Array of Double`() {
        val statement = createStatement(
          "SELECT coordinates FROM location;",
          columns = listOf(column("coordinates", type = "float8", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Double::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `oid array maps to Array of Long`() {
        val statement = createStatement(
          "SELECT owner_ids FROM object;",
          columns = listOf(column("owner_ids", type = "oid", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Long::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `pg_catalog oid array maps to Array of Long`() {
        val statement = createStatement(
          "SELECT owner_ids FROM object;",
          columns = listOf(column("owner_ids", type = "pg_catalog.oid", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Long::class.asTypeName().copy(nullable = true)))
      }
    }

    @Nested
    inner class GenericArrays {
      @Test
      fun `text array maps to Array of String`() {
        val statement = createStatement(
          "SELECT tags FROM post;",
          columns = listOf(column("tags", type = "text", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `varchar array maps to Array of String`() {
        val statement = createStatement(
          "SELECT labels FROM item;",
          columns = listOf(column("labels", type = "varchar", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `uuid array maps to Array of UUID`() {
        val statement = createStatement(
          "SELECT user_ids FROM group;",
          columns = listOf(column("user_ids", type = "uuid", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(UUID::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `date array maps to Array of LocalDate`() {
        val statement = createStatement(
          "SELECT holidays FROM calendar;",
          columns = listOf(column("holidays", type = "date", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(LocalDate::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `time array maps to Array of LocalTime`() {
        val statement = createStatement(
          "SELECT meeting_times FROM schedule;",
          columns = listOf(column("meeting_times", type = "time", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(LocalTime::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `timetz array maps to Array of OffsetTime`() {
        val statement = createStatement(
          "SELECT event_times FROM schedule;",
          columns = listOf(column("event_times", type = "timetz", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(OffsetTime::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `timestamp array maps to Array of LocalDateTime`() {
        val statement = createStatement(
          "SELECT created_dates FROM audit;",
          columns = listOf(column("created_dates", type = "timestamp", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(LocalDateTime::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `timestamptz array maps to Array of Instant`() {
        val statement = createStatement(
          "SELECT updated_dates FROM audit;",
          columns = listOf(column("updated_dates", type = "timestamptz", isArray = true)),
        )
        assertThat(statement.mappedRow.rowType)
          .isEqualTo(ARRAY.parameterizedBy(Instant::class.asTypeName().copy(nullable = true)))
      }
    }

    @Nested
    inner class NullableArrays {
      @Test
      fun `nullable int array`() {
        val statement = createStatement(
          "SELECT tags FROM post;",
          columns = listOf(column("tags", type = "int4", notNull = false, isArray = true)),
        )
        val kotlinType = statement.mappedRow.rowType
        assertThat(kotlinType.isNullable).isTrue()
        assertThat(kotlinType)
          .isEqualTo(ARRAY.parameterizedBy(Int::class.asTypeName().copy(nullable = true)).copy(nullable = true))
      }

      @Test
      fun `non-null int array`() {
        val statement = createStatement(
          "SELECT tags FROM post;",
          columns = listOf(column("tags", type = "int4", notNull = true, isArray = true)),
        )
        val kotlinType = statement.mappedRow.rowType
        assertThat(kotlinType.isNullable).isFalse()
        assertThat(kotlinType).isEqualTo(ARRAY.parameterizedBy(Int::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `nullable text array`() {
        val statement = createStatement(
          "SELECT labels FROM item;",
          columns = listOf(column("labels", type = "text", notNull = false, isArray = true)),
        )
        val kotlinType = statement.mappedRow.rowType
        assertThat(kotlinType.isNullable).isTrue()
        assertThat(kotlinType)
          .isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)).copy(nullable = true))
      }

      @Test
      fun `non-null text array`() {
        val statement = createStatement(
          "SELECT labels FROM item;",
          columns = listOf(column("labels", type = "text", notNull = true, isArray = true)),
        )
        val kotlinType = statement.mappedRow.rowType
        assertThat(kotlinType.isNullable).isFalse()
        assertThat(kotlinType).isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)))
      }

      @Test
      fun `nullable oid array`() {
        val statement = createStatement(
          "SELECT owner_ids FROM object;",
          columns = listOf(column("owner_ids", type = "oid", notNull = false, isArray = true)),
        )
        val kotlinType = statement.mappedRow.rowType
        assertThat(kotlinType.isNullable).isTrue()
        assertThat(kotlinType)
          .isEqualTo(ARRAY.parameterizedBy(Long::class.asTypeName().copy(nullable = true)).copy(nullable = true))
      }

      @Test
      fun `non-null oid array`() {
        val statement = createStatement(
          "SELECT owner_ids FROM object;",
          columns = listOf(column("owner_ids", type = "oid", notNull = true, isArray = true)),
        )
        val kotlinType = statement.mappedRow.rowType
        assertThat(kotlinType.isNullable).isFalse()
        assertThat(kotlinType).isEqualTo(ARRAY.parameterizedBy(Long::class.asTypeName().copy(nullable = true)))
      }
    }
  }

  @Nested
  inner class ArrayResultSetAccessors {

    @Test
    fun `non-null int array reads element-wise with a wasNull check`() {
      val col = column("tags", type = "int4", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      val accessorString = accessor.toString()

      assertThat(accessorString).contains("getArray(1).")
      assertThat(accessorString).contains("norm.mapElements { getInt(2).takeUnless { wasNull() } }")
    }

    @Test
    fun `nullable int array uses a safe call before mapElements`() {
      val col = column("tags", type = "int4", isArray = true, notNull = false)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      val accessorString = accessor.toString()

      assertThat(accessorString).contains("getArray(1)?.")
      assertThat(accessorString).contains("norm.mapElements { getInt(2).takeUnless { wasNull() } }")
    }

    @Test
    fun `text array reads elements with getString`() {
      val col = column("labels", type = "text", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).contains("norm.mapElements { getString(2) }")
    }

    @Test
    fun `UUID array reads elements with getObject`() {
      val col = column("user_ids", type = "uuid", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .contains("norm.mapElements { getObject(2, java.util.UUID::class.java) }")
    }

    @Test
    fun `jsonb array reads elements with getString`() {
      val col = column("tags", type = "jsonb", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).contains("norm.mapElements { getString(2) }")
    }

    @Test
    fun `json array reads elements with getString`() {
      val col = column("payloads", type = "json", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).contains("norm.mapElements { getString(2) }")
    }

    @Test
    fun `date array reads elements as LocalDate`() {
      val col = column("holidays", type = "date", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .contains("norm.mapElements { getObject(2, java.time.LocalDate::class.java) }")
    }

    @Test
    fun `timetz array reads elements as OffsetTime, preserving the offset`() {
      val col = column("event_times", type = "timetz", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .contains("norm.mapElements { getObject(2, java.time.OffsetTime::class.java) }")
    }

    @Test
    fun `bytea array reads elements with getBytes`() {
      val col = column("blobs", type = "bytea", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).contains("norm.mapElements { getBytes(2) }")
    }

    @Test
    fun `non-null timestamptz array element read is null-safe`() {
      // A NOT NULL timestamptz[] column can still contain NULL elements, so the element read must
      // use the nullable InstantViaOffsetDateTimeCodec form. The non-null form would NPE on a NULL
      // element.
      val col = column("moments", type = "timestamptz", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .contains("norm.mapElements { getObject(2, java.time.OffsetDateTime::class.java)?.toInstant() }")
    }

    @Test
    fun `non-null int array element read uses a wasNull check`() {
      // Same reason as the timestamptz case: getInt on a NULL element returns 0, not `null`.
      val col = column("tags", type = "int4", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).contains("getInt(2).takeUnless { wasNull() }")
    }

    @Test
    fun `array reads emit no unchecked cast`() {
      val col = column("tags", type = "int4", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).doesNotContain("UNCHECKED_CAST")
    }

    @Test
    fun `oid array reads elements with getLong and a wasNull check`() {
      // oid is an unsigned 32-bit integer; getInt throws on values above Int.MAX_VALUE, so the
      // element read must go through getLong, unlike the scalar oid column's Blob mapping.
      val col = column("owner_ids", type = "oid", isArray = true, notNull = true)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).contains("norm.mapElements { getLong(2).takeUnless { wasNull() } }")
    }
  }

  @Nested
  inner class PlainArrayStatementActions {

    @Test
    fun `non-null jsonb array writes via setArray and toSqlArray`() {
      val col = column("tags", type = "jsonb", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("tags"))
      val setterString = setter.toString()

      assertThat(setterString).contains("setArray(1, ")
      assertThat(setterString).contains("""norm.toSqlArray(connection, "jsonb")""")
    }

    @Test
    fun `nullable jsonb array writes via setArray with setNull fallback`() {
      val col = column("tags", type = "jsonb", isArray = true, notNull = false)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("tags"))
      val setterString = setter.toString()

      assertThat(setterString).contains("tags?.let { setArray(1, it.")
      assertThat(setterString).contains("""norm.toSqlArray(connection, "jsonb")""")
      assertThat(setterString).contains("?: setNull(1, java.sql.Types.ARRAY)")
    }

    @Test
    fun `json array writes with the json element type name`() {
      // A bare setObject would send character varying[], which Postgres rejects for json[].
      val col = column("payloads", type = "json", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("payloads"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "json")""")
    }

    @Test
    fun `date array writes with the date element type name`() {
      val col = column("holidays", type = "date", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("holidays"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "date")""")
    }

    @Test
    fun `timestamptz array writes with the timestamptz element type name`() {
      val col = column("moments", type = "timestamptz", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("moments"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "timestamptz")""")
    }

    @Test
    fun `int array writes with the canonical int4 element type name`() {
      val col = column("counts", type = "integer", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("counts"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "int4")""")
    }

    @Test
    fun `pg_catalog prefixed element type is canonicalized`() {
      val col = column("counts", type = "pg_catalog.int4", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("counts"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "int4")""")
    }

    @Test
    fun `bytea array writes with the bytea element type name`() {
      val col = column("blobs", type = "bytea", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("blobs"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "bytea")""")
    }

    @Test
    fun `oid array writes with the oid element type name`() {
      val col = column("owner_ids", type = "oid", isArray = true, notNull = true)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("owner_ids"))
      assertThat(setter.toString()).contains("""norm.toSqlArray(connection, "oid")""")
    }
  }

  @Nested
  inner class PlainArrayExactExpressions {

    @Test
    fun `non-null int4 array resolves to Array of nullable Int with exact read and write expressions`() {
      val col = column("counts", type = "int4", isArray = true, notNull = true)
      val mappable = typeRepository.resolveMappableType(col)

      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(INT.copy(nullable = true)))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("getArray(1).norm.mapElements { getInt(2).takeUnless { wasNull() } }")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("counts")).toString())
        .isEqualTo("setArray(1, counts.norm.toSqlArray(connection, \"int4\"))")
    }

    @Test
    fun `nullable int4 array resolves to nullable Array of nullable Int with exact read and write expressions`() {
      val col = column("counts", type = "int4", isArray = true, notNull = false)
      val mappable = typeRepository.resolveMappableType(col)

      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(INT.copy(nullable = true)).copy(nullable = true))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("getArray(1)?.norm.mapElements { getInt(2).takeUnless { wasNull() } }")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("counts")).toString())
        .isEqualTo(
          "counts?.let { setArray(1, it.norm.toSqlArray(connection, \"int4\")) } ?: setNull(1, java.sql.Types.ARRAY)",
        )
    }

    @Test
    fun `non-null timestamptz array resolves to Array of nullable Instant with exact expressions`() {
      val col = column("moments", type = "timestamptz", isArray = true, notNull = true)
      val mappable = typeRepository.resolveMappableType(col)

      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(Instant::class.asTypeName().copy(nullable = true)))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("getArray(1).norm.mapElements { getObject(2, java.time.OffsetDateTime::class.java)?.toInstant() }")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("moments")).toString())
        .isEqualTo("setArray(1, moments.norm.toSqlArray(connection, \"timestamptz\"))")
    }

    @Test
    fun `nullable timestamptz array resolves to nullable Array of nullable Instant with exact expressions`() {
      val col = column("moments", type = "timestamptz", isArray = true, notNull = false)
      val mappable = typeRepository.resolveMappableType(col)

      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(Instant::class.asTypeName().copy(nullable = true)).copy(nullable = true))
      assertThat(mappable.resultSetAction(1).toString()).isEqualTo(
        "getArray(1)?.norm.mapElements { getObject(2, java.time.OffsetDateTime::class.java)?.toInstant() }",
      )
      assertThat(mappable.statementAction(index(1), CodeBlock.of("moments")).toString()).isEqualTo(
        "moments?.let { setArray(1, it.norm.toSqlArray(connection, \"timestamptz\")) } ?: " +
          "setNull(1, java.sql.Types.ARRAY)",
      )
    }

    @Test
    fun `non-null oid array resolves to Array of nullable Long with exact read and write expressions`() {
      val col = column("owner_ids", type = "oid", isArray = true, notNull = true)
      val mappable = typeRepository.resolveMappableType(col)

      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(LONG.copy(nullable = true)))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("getArray(1).norm.mapElements { getLong(2).takeUnless { wasNull() } }")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("owner_ids")).toString())
        .isEqualTo("setArray(1, owner_ids.norm.toSqlArray(connection, \"oid\"))")
    }

    @Test
    fun `nullable oid array resolves to nullable Array of nullable Long with exact read and write expressions`() {
      val col = column("owner_ids", type = "oid", isArray = true, notNull = false)
      val mappable = typeRepository.resolveMappableType(col)

      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(LONG.copy(nullable = true)).copy(nullable = true))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("getArray(1)?.norm.mapElements { getLong(2).takeUnless { wasNull() } }")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("owner_ids")).toString()).isEqualTo(
        "owner_ids?.let { setArray(1, it.norm.toSqlArray(connection, \"oid\")) } ?: setNull(1, java.sql.Types.ARRAY)",
      )
    }
  }

  @Nested
  inner class ArrayWireCodecWriteNullable {

    @Test
    fun `writeNullable renders a safe call with setNull fallback`() {
      val codec = ArrayWireCodec(PrimitiveCodec(INT, "Int", "INTEGER"), "int4")

      val written = codec.writeNullable(index(1), CodeBlock.of("value"))

      assertThat(written.toString()).isEqualTo(
        "value?.let { setArray(1, it.norm.toSqlArray(connection, \"int4\")) } ?: setNull(1, java.sql.Types.ARRAY)",
      )
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  inner class PostgresArrayElementTypeNames {

    @ParameterizedTest(name = "{0} folds to {1}")
    @MethodSource("foldCases")
    fun `folds a SQL-spelling alias, or a pg_catalog-prefixed name, to its canonical pg_type name`(
      sqlSpelling: String,
      canonicalName: String,
    ) {
      assertThat(postgresArrayElementTypeName(sqlSpelling)).isEqualTo(canonicalName)
    }

    fun foldCases(): List<Arguments> = listOf(
      // A pg_catalog-qualified name is stripped to its bare type name, whether or not that bare
      // name itself also needs folding (see "pg_catalog.int4" below).
      Arguments.of("pg_catalog.timestamptz", "timestamptz"),
      Arguments.of("integer", "int4"),
      Arguments.of("int", "int4"),
      Arguments.of("pg_catalog.int4", "int4"),
      Arguments.of("smallint", "int2"),
      Arguments.of("bigint", "int8"),
      Arguments.of("real", "float4"),
      Arguments.of("double precision", "float8"),
      Arguments.of("float", "float8"),
      Arguments.of("boolean", "bool"),
      Arguments.of("string", "text"),
      // Already-canonical names must pass through unchanged.
      Arguments.of("json", "json"),
      Arguments.of("jsonb", "jsonb"),
      Arguments.of("timetz", "timetz"),
      Arguments.of("uuid", "uuid"),
      Arguments.of("bytea", "bytea"),
      Arguments.of("numeric", "numeric"),
      Arguments.of("text", "text"),
      Arguments.of("varchar", "varchar"),
    )

    /**
     * Anti-drift sweep for [postgresArrayElementTypeName], pinned against a hardcoded,
     * independently-verified classification. A [POSTGRES_BASE_TYPES] membership check cannot
     * detect a broken fold. Unfolded keys pass through unchanged (`postgresArrayElementTypeName`'s
     * `else` branch), and every SQL-spelling alias is itself a [POSTGRES_BASE_TYPES] key.
     *
     * [expectedCanonicalNameByAlias] and [alreadyCanonicalNames] below come from a PostgreSQL 17
     * server via `SELECT typname FROM pg_type WHERE oid = to_regtype(?)` — see
     * [postgresArrayElementTypeName]'s KDoc — and never derived from [POSTGRES_BASE_TYPES] or
     * [postgresArrayElementTypeName] themselves. The set-equality assertion catches a new
     * [POSTGRES_BASE_TYPES] key added without being classified into either bucket; the per-alias
     * assertions catch a fold branch that is deleted, or wrong, by checking the actual fold result
     * against this table's fixed expectation.
     *
     * Serial variants (`serial`, `bigserial`, ...) are excluded: [postgresArrayElementTypeName]'s
     * own KDoc documents that a serial column can never reach the array path, so they need no fold
     * and are outside this sweep's scope.
     */
    @Test
    fun `every SQL-spelling alias folds to its verified canonical pg_type name`() {
      val serialVariants = setOf("smallserial", "serial2", "serial", "serial4", "bigserial", "serial8")
      val expectedCanonicalNameByAlias = mapOf(
        "smallint" to "int2",
        "integer" to "int4",
        "int" to "int4",
        "bigint" to "int8",
        "real" to "float4",
        "double precision" to "float8",
        "float" to "float8",
        "boolean" to "bool",
        "string" to "text",
      )
      val alreadyCanonicalNames = setOf(
        "int2", "int4", "int8", "float4", "float8", "numeric", "bool",
        "json", "jsonb", "oid", "bytea", "date", "time", "timetz", "timestamp", "timestamptz",
        "text", "varchar", "bpchar", "uuid", "xid", "xid8", "tid", "cid",
      )

      assertThat(POSTGRES_BASE_TYPES.keys - serialVariants)
        .isEqualTo(expectedCanonicalNameByAlias.keys + alreadyCanonicalNames)

      expectedCanonicalNameByAlias.forEach { (alias, expectedCanonical) ->
        assertThat(postgresArrayElementTypeName(alias)).isEqualTo(expectedCanonical)
      }
      alreadyCanonicalNames.forEach { canonicalName ->
        assertThat(postgresArrayElementTypeName(canonicalName)).isEqualTo(canonicalName)
      }
    }
  }

  @Nested
  inner class TimestamptzAccessors {

    @Test
    fun `non-null timestamptz reads via OffsetDateTime and converts to Instant`() {
      val col = column("updated_at", type = "timestamptz")
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getObject(1, java.time.OffsetDateTime::class.java).toInstant()")
    }

    @Test
    fun `nullable timestamptz reads via OffsetDateTime with safe call`() {
      val col = column("updated_at", type = "timestamptz", notNull = false)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getObject(1, java.time.OffsetDateTime::class.java)?.toInstant()")
    }

    @Test
    fun `non-null timestamptz writes via OffsetDateTime ofInstant`() {
      val col = column("updated_at", type = "timestamptz")
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("updated_at"))
      assertThat(setter.toString())
        .isEqualTo("setObject(1, java.time.OffsetDateTime.ofInstant(updated_at, java.time.ZoneOffset.UTC))")
    }

    @Test
    fun `nullable timestamptz writes via OffsetDateTime with setNull fallback`() {
      val col = column("updated_at", type = "timestamptz", notNull = false)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("updated_at"))
      val setterString = setter.toString()
      assertThat(setterString).contains("OffsetDateTime.ofInstant(it, java.time.ZoneOffset.UTC)")
      assertThat(setterString).contains("setNull(1,")
    }
  }

  @Nested
  inner class JsonAccessors {

    @Test
    fun `non-null jsonb writes via setObject with Types OTHER`() {
      val col = column("metadata", type = "jsonb")
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("metadata"))
      assertThat(setter.toString()).isEqualTo("setObject(1, metadata, java.sql.Types.OTHER)")
    }

    @Test
    fun `nullable jsonb writes via setObject with Types OTHER`() {
      // pgjdbc's `setObject(index, null, targetSqlType)` delegates to `setNull(index, targetSqlType)`,
      // so the nullable case needs no separate branch.
      val col = column("metadata", type = "jsonb", notNull = false)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(2), CodeBlock.of("metadata"))
      assertThat(setter.toString()).isEqualTo("setObject(2, metadata, java.sql.Types.OTHER)")
    }

    @Test
    fun `jsonb reads via getString`() {
      val col = column("metadata", type = "jsonb", notNull = false)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)")
    }

    @Test
    fun `non-null jsonb column resolves to String`() {
      val col = column("metadata", type = "jsonb")
      assertThat(typeRepository.resolveColumnType(col)).isEqualTo(String::class.asTypeName())
    }

    @Test
    fun `pg_catalog jsonb column resolves to String`() {
      // The json/jsonb branch includes pg_catalog.-qualified literals, so pg_catalog.jsonb
      // resolves to String.
      val col = column("metadata", type = "pg_catalog.jsonb")
      assertThat(typeRepository.resolveColumnType(col)).isEqualTo(String::class.asTypeName())
    }

    @Test
    fun `pg_catalog json column resolves to String`() {
      val col = column("payload", type = "pg_catalog.json")
      assertThat(typeRepository.resolveColumnType(col)).isEqualTo(String::class.asTypeName())
    }

    @Test
    fun `nullable jsonb column resolves to nullable String`() {
      val col = column("metadata", type = "jsonb", notNull = false)
      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(String::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `jsonb array column still resolves to Array of nullable String`() {
      val col = column("tags", type = "jsonb", notNull = false, isArray = true)
      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)).copy(nullable = true))
    }

    @Test
    fun `non-null json writes via setObject with Types OTHER`() {
      // Postgres rejects setString() for json exactly as it does for jsonb: the parameter arrives as
      // character varying and there is no implicit cast to json.
      val col = column("payload", type = "json")
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("payload"))
      assertThat(setter.toString()).isEqualTo("setObject(1, payload, java.sql.Types.OTHER)")
    }

    @Test
    fun `nullable json writes via setObject with Types OTHER`() {
      val col = column("payload", type = "json", notNull = false)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(2), CodeBlock.of("payload"))
      assertThat(setter.toString()).isEqualTo("setObject(2, payload, java.sql.Types.OTHER)")
    }

    @Test
    fun `json reads via getString`() {
      val col = column("payload", type = "json", notNull = false)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)")
    }

    @Test
    fun `non-null json column resolves to String`() {
      val col = column("payload", type = "json")
      assertThat(typeRepository.resolveColumnType(col)).isEqualTo(String::class.asTypeName())
    }

    @Test
    fun `nullable json column resolves to nullable String`() {
      val col = column("payload", type = "json", notNull = false)
      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(String::class.asTypeName().copy(nullable = true))
    }

    @Test
    fun `json array column resolves to Array of nullable String`() {
      val col = column("payloads", type = "json", notNull = false, isArray = true)
      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)).copy(nullable = true))
    }
  }

  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  inner class TransactionIdentifierAccessors {

    fun transactionIdentifierTypes(): List<Arguments> = listOf(
      Arguments.of("xid"),
      Arguments.of("xid8"),
      Arguments.of("tid"),
      Arguments.of("cid"),
    )

    @ParameterizedTest(name = "{0} column resolves to String")
    @MethodSource("transactionIdentifierTypes")
    fun `non-null column resolves to String`(typeName: String) {
      val col = column("value", type = typeName)
      assertThat(typeRepository.resolveColumnType(col)).isEqualTo(String::class.asTypeName())
    }

    @ParameterizedTest(name = "{0} nullable column resolves to nullable String")
    @MethodSource("transactionIdentifierTypes")
    fun `nullable column resolves to nullable String`(typeName: String) {
      val col = column("value", type = typeName, notNull = false)
      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(String::class.asTypeName().copy(nullable = true))
    }

    @ParameterizedTest(name = "{0} array column resolves to Array of nullable String")
    @MethodSource("transactionIdentifierTypes")
    fun `array column resolves to Array of nullable String`(typeName: String) {
      val col = column("values", type = typeName, notNull = false, isArray = true)
      assertThat(typeRepository.resolveColumnType(col))
        .isEqualTo(ARRAY.parameterizedBy(String::class.asTypeName().copy(nullable = true)).copy(nullable = true))
    }

    @ParameterizedTest(name = "{0} reads via getString")
    @MethodSource("transactionIdentifierTypes")
    fun `reads via getString`(typeName: String) {
      val col = column("value", type = typeName)
      val accessor = typeRepository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)")
    }

    @ParameterizedTest(name = "{0} writes via setObject with Types OTHER")
    @MethodSource("transactionIdentifierTypes")
    fun `writes via setObject with Types OTHER`(typeName: String) {
      val col = column("value", type = typeName)
      val setter = typeRepository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("value"))
      assertThat(setter.toString()).isEqualTo("setObject(1, value, java.sql.Types.OTHER)")
    }
  }

  @Nested
  inner class EnumTypes {

    private val moodEnum = Enum(name = "mood", vals = listOf("happy", "sad", "angry"))
    private val enumCatalog = Catalog(schemas = listOf(Schema(name = "public", enums = listOf(moodEnum))))

    @Test
    fun `non-null enum column resolves to generated enum type`() {
      val statement = createStatement(
        "SELECT current_mood FROM person;",
        columns = listOf(column("current_mood", type = "mood")),
        catalog = enumCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(ClassName("test", "Mood"))
    }

    @Test
    fun `nullable enum column resolves to nullable generated enum type`() {
      val statement = createStatement(
        "SELECT previous_mood FROM person;",
        columns = listOf(column("previous_mood", type = "mood", notNull = false)),
        catalog = enumCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(ClassName("test", "Mood").copy(nullable = true))
    }

    @Test
    fun `nullable enum array column resolves to nullable Array of nullable enum type`() {
      val statement = createStatement(
        "SELECT moods FROM person;",
        columns = listOf(column("moods", type = "mood", isArray = true, notNull = false)),
        catalog = enumCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      // Column is nullable, so the array itself is nullable. Elements are always nullable.
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType.toString()).isEqualTo("kotlin.Array<test.Mood?>?")
    }

    @Test
    fun `non-null enum array column resolves to non-null Array of nullable enum type`() {
      val statement = createStatement(
        "SELECT moods FROM person;",
        columns = listOf(column("moods", type = "mood", isArray = true, notNull = true)),
        catalog = enumCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType.toString()).isEqualTo("kotlin.Array<test.Mood?>")
    }

    @Test
    fun `non-null enum array reads each element through mapElements and the adapter`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("moods", type = "mood", isArray = true)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getArray(1).norm.mapElements { getString(2)?.let { moodAdapter.decode(it) } }")
    }

    @Test
    fun `nullable enum array uses safe call before mapElements`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("moods", type = "mood", isArray = true, notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getArray(1)?.norm.mapElements { getString(2)?.let { moodAdapter.decode(it) } }")
    }

    @Test
    fun `enum array statementAction delegates to encodeToSqlArray runtime helper`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("moods", type = "mood", isArray = true)
      val setter = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("moods"))
      assertThat(setter.toString()).contains("norm.encodeToSqlArray(connection, \"mood\", moodAdapter)")
    }

    @Test
    fun `non-null enum resultSetAction uses adapter decode`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("current_mood", type = "mood")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("moodAdapter.decode(getString(1))")
    }

    @Test
    fun `nullable enum resultSetAction uses safe call with adapter`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("previous_mood", type = "mood", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)?.let { moodAdapter.decode(it) }")
    }

    @Test
    fun `non-null enum statementAction uses setObject with Types OTHER for Postgres enum coercion`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("current_mood", type = "mood")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("current_mood"))
      // setObject(..., Types.OTHER) is required for Postgres enum columns — setString() is rejected
      // because the JDBC driver cannot implicitly coerce VARCHAR to a custom enum type.
      assertThat(action.toString()).isEqualTo("setObject(1, moodAdapter.encode(current_mood), java.sql.Types.OTHER)")
    }

    @Test
    fun `nullable enum statementAction uses setNull with Types OTHER fallback`() {
      val repository = TypeRepository("test", enumCatalog)
      val col = column("previous_mood", type = "mood", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("previous_mood"))
      assertThat(action.toString()).contains("moodAdapter.encode(")
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.OTHER)")
    }

    @Test
    fun `enum with comment captures comment from catalog`() {
      val moodWithComment = Enum(
        name = "mood",
        vals = listOf("happy", "sad", "angry"),
        comment = "Represents emotional state of a person.",
      )
      val catalogWithComment =
        Catalog(schemas = listOf(Schema(name = "public", enums = listOf(moodWithComment))))

      // Create a statement that uses the enum column to trigger enum discovery
      createStatement(
        "SELECT current_mood FROM person;",
        columns = listOf(column("current_mood", type = "mood")),
        catalog = catalogWithComment,
      )

      val repository = TypeRepository("test", catalogWithComment)
      // Resolve the column to trigger enum discovery
      repository.resolveMappableType(column("current_mood", type = "mood"))

      val referencedEnums = repository.referencedAdapterTypes.filterIsInstance<GeneratedAdapterType.Enum>()
      assertThat(referencedEnums).contains(GeneratedAdapterType.Enum(moodWithComment, "test"))

      val referencedMood = referencedEnums.first { it.postgresName == "mood" }
      assertThat(referencedMood.definition.comment).isEqualTo("Represents emotional state of a person.")
    }
  }

  @Nested
  inner class DomainTypes {

    private val emailDomain = Domain(name = "email", baseType = "text")
    private val positiveIntDomain = Domain(name = "positive_integer", baseType = "int4")
    private val domainCatalog = Catalog(
      schemas = listOf(Schema(name = "public", domains = listOf(emailDomain, positiveIntDomain))),
    )

    @Test
    fun `non-null TEXT domain column resolves to generated value class type`() {
      val statement = createStatement(
        "SELECT email FROM users;",
        columns = listOf(column("email", type = "email")),
        catalog = domainCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(ClassName("test", "Email"))
    }

    @Test
    fun `non-null INTEGER domain column resolves to generated value class type`() {
      val statement = createStatement(
        "SELECT age FROM users;",
        columns = listOf(column("age", type = "positive_integer")),
        catalog = domainCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType).isEqualTo(ClassName("test", "PositiveInteger"))
    }

    @Test
    fun `nullable domain column resolves to nullable value class type`() {
      val statement = createStatement(
        "SELECT age FROM users;",
        columns = listOf(column("age", type = "positive_integer", notNull = false)),
        catalog = domainCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType).isEqualTo(ClassName("test", "PositiveInteger").copy(nullable = true))
    }

    @Test
    fun `nullable domain array column resolves to nullable Array of nullable value class type`() {
      val statement = createStatement(
        "SELECT emails FROM users;",
        columns = listOf(column("emails", type = "email", isArray = true, notNull = false)),
        catalog = domainCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isTrue()
      assertThat(kotlinType.toString()).isEqualTo("kotlin.Array<test.Email?>?")
    }

    @Test
    fun `non-null domain array column resolves to non-null Array of nullable value class type`() {
      val statement = createStatement(
        "SELECT emails FROM users;",
        columns = listOf(column("emails", type = "email", isArray = true, notNull = true)),
        catalog = domainCatalog,
      )
      val kotlinType = statement.mappedRow.rowType
      assertThat(kotlinType.isNullable).isFalse()
      assertThat(kotlinType.toString()).isEqualTo("kotlin.Array<test.Email?>")
    }

    @Test
    fun `text domain array re-types its elements to text before mapElements`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("emails", type = "email", isArray = true)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1).norm.withElementType(this.statement.connection, \"text\")" +
          ".norm.mapElements { getString(2)?.let { emailAdapter.decode(it) } }",
      )
    }

    @Test
    fun `integer domain array re-types its elements to int4 before mapElements`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("scores", type = "positive_integer", isArray = true)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1).norm.withElementType(this.statement.connection, \"int4\")" +
          ".norm.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } }",
      )
    }

    @Test
    fun `nullable domain array uses safe calls through withElementType and mapElements`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("emails", type = "email", isArray = true, notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1)?.norm.withElementType(this.statement.connection, \"text\")" +
          "?.norm.mapElements { getString(2)?.let { emailAdapter.decode(it) } }",
      )
    }

    @Test
    fun `resolving a domain column records the domain as a referenced adapter type`() {
      val repository = TypeRepository("test", domainCatalog)
      repository.resolveMappableType(column("email", type = "email"))

      assertThat(repository.referencedAdapterTypes).contains(GeneratedAdapterType.Domain(emailDomain, "test"))
    }

    @Test
    fun `domain with unsupported base type throws error with helpful message`() {
      val xmlDomain = Domain(name = "xml_doc", baseType = "xml")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(xmlDomain))))
      val repository = TypeRepository("test", catalog)

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(column("doc", type = "xml_doc"))
      }
      assertThat(exception.message!!).contains("unsupported base type")
      assertThat(exception.message!!).contains("xml")
    }

    @Test
    fun `non-null domain over int array resolves to value class and array read-write expressions`() {
      val intSetDomain = Domain(name = "int_set", baseType = "_int4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(intSetDomain))))
      val repository = TypeRepository("test", catalog)
      val col = column("tag_ids", type = "int_set")
      val mappable = repository.resolveMappableType(col)

      assertThat(repository.resolveColumnType(col).isNullable).isFalse()
      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "IntSet"))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("intSetAdapter.decode(getArray(1).norm.mapElements { getInt(2).takeUnless { wasNull() } })")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("tag_ids")).toString())
        .isEqualTo("setArray(1, intSetAdapter.encode(tag_ids).norm.toSqlArray(connection, \"int4\"))")
    }

    @Test
    fun `nullable domain over int array resolves to nullable value class and safe-call read-write expressions`() {
      val intSetDomain = Domain(name = "int_set", baseType = "_int4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(intSetDomain))))
      val repository = TypeRepository("test", catalog)
      val col = column("tag_ids", type = "int_set", notNull = false)
      val mappable = repository.resolveMappableType(col)

      assertThat(repository.resolveColumnType(col).isNullable).isTrue()
      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "IntSet").copy(nullable = true))
      assertThat(mappable.resultSetAction(1).toString()).isEqualTo(
        "getArray(1)?.norm.mapElements { getInt(2).takeUnless { wasNull() } }?.let { intSetAdapter.decode(it) }",
      )
      assertThat(mappable.statementAction(index(1), CodeBlock.of("tag_ids")).toString()).isEqualTo(
        "tag_ids?.let { setArray(1, intSetAdapter.encode(it).norm.toSqlArray(connection, \"int4\")) } " +
          "?: setNull(1, java.sql.Types.ARRAY)",
      )
    }

    @Test
    fun `domain over oid array resolves to value class and Long array read-write expressions`() {
      val idSetDomain = Domain(name = "id_set", baseType = "_oid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(idSetDomain))))
      val repository = TypeRepository("test", catalog)
      val col = column("ids", type = "id_set")
      val mappable = repository.resolveMappableType(col)

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "IdSet"))
      assertThat(mappable.resultSetAction(1).toString())
        .isEqualTo("idSetAdapter.decode(getArray(1).norm.mapElements { getLong(2).takeUnless { wasNull() } })")
      assertThat(mappable.statementAction(index(1), CodeBlock.of("ids")).toString())
        .isEqualTo("setArray(1, idSetAdapter.encode(ids).norm.toSqlArray(connection, \"oid\"))")
    }

    @Test
    fun `domain over an array of an enum throws error naming the domain, base type, and reason`() {
      val moodEnum = Enum(name = "mood", vals = listOf("happy", "sad", "angry"))
      val moodsDomain = Domain(name = "moods", baseType = "_mood")
      val catalog = Catalog(
        schemas = listOf(Schema(name = "public", enums = listOf(moodEnum), domains = listOf(moodsDomain))),
      )
      val repository = TypeRepository("test", catalog)

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(column("possible_moods", type = "moods"))
      }
      assertThat(exception.message!!).contains("moods")
      assertThat(exception.message!!).contains("_mood")
      assertThat(exception.message!!).contains("enum")
    }

    @Test
    fun `domain over an array of a domain throws error naming the domain, base type, and reason`() {
      val emailDomainForArray = Domain(name = "email", baseType = "text")
      val emailsDomain = Domain(name = "emails", baseType = "_email")
      val catalog = Catalog(
        schemas = listOf(Schema(name = "public", domains = listOf(emailDomainForArray, emailsDomain))),
      )
      val repository = TypeRepository("test", catalog)

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(column("contact_emails", type = "emails"))
      }
      assertThat(exception.message!!).contains("emails")
      assertThat(exception.message!!).contains("_email")
      assertThat(exception.message!!).contains("domain")
    }

    @Test
    fun `array column of an array-based domain throws error naming the domain, base type, and reason`() {
      val intSetDomain = Domain(name = "int_set", baseType = "_int4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(intSetDomain))))
      val repository = TypeRepository("test", catalog)

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(column("tag_id_sets", type = "int_set", isArray = true))
      }
      assertThat(exception.message!!).contains("int_set")
      assertThat(exception.message!!).contains("_int4")
      assertThat(exception.message!!).contains("array")
    }

    @Test
    fun `non-null TEXT domain resultSetAction uses adapter decode with getString`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("email", type = "email")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("emailAdapter.decode(getString(1))")
    }

    @Test
    fun `nullable TEXT domain resultSetAction uses safe call with adapter`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("email", type = "email", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)?.let { emailAdapter.decode(it) }")
    }

    @Test
    fun `non-null INTEGER domain resultSetAction uses adapter decode with getInt`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("age", type = "positive_integer")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("positiveIntegerAdapter.decode(getInt(1))")
    }

    @Test
    fun `nullable INTEGER domain resultSetAction uses wasNull check`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("age", type = "positive_integer", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getInt(1).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) }")
    }

    @Test
    fun `non-null TEXT domain statementAction uses adapter encode with setString`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("email", type = "email")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("email"))
      assertThat(action.toString()).isEqualTo("setString(1, emailAdapter.encode(email))")
    }

    @Test
    fun `nullable TEXT domain statementAction uses setNull fallback`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("email", type = "email", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("email"))
      assertThat(action.toString()).contains("emailAdapter.encode(")
      assertThat(action.toString()).contains("setNull(1,")
    }

    @Test
    fun `non-null INTEGER domain statementAction uses adapter encode with setInt`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("age", type = "positive_integer")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("age"))
      assertThat(action.toString()).isEqualTo("setInt(1, positiveIntegerAdapter.encode(age))")
    }

    @Test
    fun `nullable INTEGER domain statementAction uses setNull fallback`() {
      val repository = TypeRepository("test", domainCatalog)
      val col = column("age", type = "positive_integer", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("age"))
      assertThat(action.toString()).contains("positiveIntegerAdapter.encode(")
      assertThat(action.toString()).contains("setNull(1,")
    }
  }

  /**
   * Tests for domain base types beyond TEXT and INTEGER.
   *
   * Each base type exercises both [resolveWireCodec] (JDBC method metadata) and
   * [domainKotlinWireType] (Kotlin type mapping). These two functions must stay in sync —
   * a type supported in one but not the other is a bug.
   */
  @Nested
  inner class DomainBaseTypes {

    @Test
    fun `SMALLINT domain resolves to Short value class`() {
      val domain = Domain(name = "small_count", baseType = "int2")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("count", type = "small_count")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "SmallCount"))
    }

    @Test
    fun `nullable SMALLINT domain resultSetAction uses wasNull check`() {
      val domain = Domain(name = "small_count", baseType = "int2")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("count", type = "small_count", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getShort(1).takeUnless { wasNull() }?.let { smallCountAdapter.decode(it) }")
    }

    @Test
    fun `non-null SMALLINT domain statementAction uses setShort`() {
      val domain = Domain(name = "small_count", baseType = "int2")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("count", type = "small_count")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("count"))
      assertThat(action.toString()).isEqualTo("setShort(1, smallCountAdapter.encode(count))")
    }

    @Test
    fun `json domain resolves to a value class bound with Types OTHER`() {
      val domain = Domain(name = "json_doc", baseType = "json")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("payload", type = "json_doc")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "JsonDoc"))
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("payload"))
      assertThat(action.toString())
        .isEqualTo("setObject(1, jsonDocAdapter.encode(payload), java.sql.Types.OTHER)")
    }

    @Test
    fun `nullable json domain reads through getString`() {
      val domain = Domain(name = "json_doc", baseType = "json")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("payload", type = "json_doc", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)?.let { jsonDocAdapter.decode(it) }")
    }

    @Test
    fun `BIGINT domain resolves to Long value class`() {
      val domain = Domain(name = "big_count", baseType = "int8")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("count", type = "big_count")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "BigCount"))
    }

    @Test
    fun `nullable BIGINT domain resultSetAction uses wasNull check`() {
      val domain = Domain(name = "big_count", baseType = "int8")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("count", type = "big_count", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getLong(1).takeUnless { wasNull() }?.let { bigCountAdapter.decode(it) }")
    }

    @Test
    fun `non-null BIGINT domain statementAction uses setLong`() {
      val domain = Domain(name = "big_count", baseType = "int8")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("count", type = "big_count")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("count"))
      assertThat(action.toString()).isEqualTo("setLong(1, bigCountAdapter.encode(count))")
    }

    @Test
    fun `FLOAT domain resolves to Float value class`() {
      val domain = Domain(name = "latitude", baseType = "float4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("lat", type = "latitude")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "Latitude"))
    }

    @Test
    fun `nullable FLOAT domain resultSetAction uses wasNull check`() {
      val domain = Domain(name = "latitude", baseType = "float4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("lat", type = "latitude", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getFloat(1).takeUnless { wasNull() }?.let { latitudeAdapter.decode(it) }")
    }

    @Test
    fun `nullable FLOAT domain statementAction uses setNull with REAL`() {
      val domain = Domain(name = "latitude", baseType = "float4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("lat", type = "latitude", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("lat"))
      assertThat(action.toString()).contains("setFloat(")
      assertThat(action.toString()).contains("Types.REAL")
    }

    @Test
    fun `DOUBLE domain resolves to Double value class`() {
      val domain = Domain(name = "longitude", baseType = "float8")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("lng", type = "longitude")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "Longitude"))
    }

    @Test
    fun `nullable DOUBLE domain resultSetAction uses wasNull check`() {
      val domain = Domain(name = "longitude", baseType = "float8")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("lng", type = "longitude", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getDouble(1).takeUnless { wasNull() }?.let { longitudeAdapter.decode(it) }")
    }

    @Test
    fun `nullable DOUBLE domain statementAction uses setNull with DOUBLE`() {
      val domain = Domain(name = "longitude", baseType = "float8")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("lng", type = "longitude", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("lng"))
      assertThat(action.toString()).contains("setDouble(")
      assertThat(action.toString()).contains("Types.DOUBLE")
    }

    @Test
    fun `BOOLEAN domain resolves to Boolean value class`() {
      val domain = Domain(name = "active_flag", baseType = "bool")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("active", type = "active_flag")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "ActiveFlag"))
    }

    @Test
    fun `nullable BOOLEAN domain resultSetAction uses wasNull check`() {
      val domain = Domain(name = "active_flag", baseType = "bool")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("active", type = "active_flag", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getBoolean(1).takeUnless { wasNull() }?.let { activeFlagAdapter.decode(it) }")
    }

    @Test
    fun `nullable BOOLEAN domain statementAction uses setNull with BOOLEAN`() {
      val domain = Domain(name = "active_flag", baseType = "bool")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("active", type = "active_flag", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("active"))
      assertThat(action.toString()).contains("setBoolean(")
      assertThat(action.toString()).contains("Types.BOOLEAN")
    }

    @Test
    fun `NUMERIC domain resolves to BigDecimal-backed value class`() {
      val domain = Domain(name = "currency_amount", baseType = "numeric")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("amount", type = "currency_amount")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "CurrencyAmount"))
    }

    @Test
    fun `nullable NUMERIC domain resultSetAction uses safe call without wasNull`() {
      val domain = Domain(name = "currency_amount", baseType = "numeric")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("amount", type = "currency_amount", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      // numeric is non-primitive, so it uses ?.let
      assertThat(accessor.toString())
        .isEqualTo("getBigDecimal(1)?.let { currencyAmountAdapter.decode(it) }")
    }

    @Test
    fun `nullable NUMERIC domain statementAction uses setNull with NUMERIC`() {
      val domain = Domain(name = "currency_amount", baseType = "numeric")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("amount", type = "currency_amount", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("amount"))
      assertThat(action.toString()).contains("setBigDecimal(")
      assertThat(action.toString()).contains("Types.NUMERIC")
    }

    @Test
    fun `VARCHAR domain resolves same as TEXT domain`() {
      val domain = Domain(name = "username", baseType = "varchar")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("name", type = "username")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("usernameAdapter.decode(getString(1))")
    }

    @Test
    fun `BPCHAR domain resolves same as TEXT domain`() {
      val domain = Domain(name = "country_code", baseType = "bpchar")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("code", type = "country_code")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("countryCodeAdapter.decode(getString(1))")
    }
  }

  /**
   * Pins that `CREATE DOMAIN d AS timestamptz` (or `uuid`, `date`, `time`, `timetz`, `bytea`,
   * `oid`) generates code. [POSTGRES_BASE_TYPES] has an entry for each of these types, so each is
   * also supported as a plain column type. Each read assertion below was checked against pgjdbc
   * 42.7.13's `PgResultSet`/`PgPreparedStatement` source. The row comments in [POSTGRES_BASE_TYPES]
   * name the methods.
   */
  @Nested
  inner class DomainOverJavaTimeAndOtherNonPrimitiveBaseTypes {

    @Test
    fun `DATE domain resolves to LocalDate value class`() {
      val domain = Domain(name = "preferred_date", baseType = "date")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("day", type = "preferred_date")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "PreferredDate"))
    }

    @Test
    fun `non-null DATE domain resultSetAction uses the class-qualified getObject overload`() {
      val domain = Domain(name = "preferred_date", baseType = "date")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("day", type = "preferred_date")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("preferredDateAdapter.decode(getObject(1, java.time.LocalDate::class.java))")
    }

    @Test
    fun `nullable DATE domain resultSetAction uses a safe call, not a wasNull check`() {
      val domain = Domain(name = "preferred_date", baseType = "date")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("day", type = "preferred_date", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getObject(1, java.time.LocalDate::class.java)?.let { preferredDateAdapter.decode(it) }")
    }

    @Test
    fun `non-null DATE domain statementAction uses plain setObject`() {
      val domain = Domain(name = "preferred_date", baseType = "date")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("day", type = "preferred_date")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("day"))
      assertThat(action.toString()).isEqualTo("setObject(1, preferredDateAdapter.encode(day))")
    }

    @Test
    fun `nullable DATE domain statementAction uses setNull with DATE`() {
      val domain = Domain(name = "preferred_date", baseType = "date")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("day", type = "preferred_date", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("day"))
      assertThat(action.toString()).contains("setObject(1, preferredDateAdapter.encode(it))")
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.DATE)")
    }

    @Test
    fun `TIME domain resultSetAction uses the class-qualified getObject overload`() {
      val domain = Domain(name = "opening_time", baseType = "time")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("start", type = "opening_time")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("openingTimeAdapter.decode(getObject(1, java.time.LocalTime::class.java))")
    }

    @Test
    fun `TIMETZ domain resultSetAction uses the class-qualified getObject overload`() {
      val domain = Domain(name = "meeting_time_tz", baseType = "timetz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("start", type = "meeting_time_tz")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("meetingTimeTzAdapter.decode(getObject(1, java.time.OffsetTime::class.java))")
    }

    @Test
    fun `nullable TIMETZ domain statementAction uses setNull with TIME_WITH_TIMEZONE`() {
      val domain = Domain(name = "meeting_time_tz", baseType = "timetz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("start", type = "meeting_time_tz", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("start"))
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.TIME_WITH_TIMEZONE)")
    }

    @Test
    fun `TIMESTAMP domain resultSetAction uses the class-qualified getObject overload`() {
      val domain = Domain(name = "created_at_local", baseType = "timestamp")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("created", type = "created_at_local")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("createdAtLocalAdapter.decode(getObject(1, java.time.LocalDateTime::class.java))")
    }

    @Test
    fun `TIMESTAMPTZ domain resolves to Instant value class`() {
      val domain = Domain(name = "occurred_at", baseType = "timestamptz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("moment", type = "occurred_at")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "OccurredAt"))
    }

    @Test
    fun `non-null TIMESTAMPTZ domain resultSetAction reads OffsetDateTime and converts to Instant`() {
      val domain = Domain(name = "occurred_at", baseType = "timestamptz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("moment", type = "occurred_at")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("occurredAtAdapter.decode(getObject(1, java.time.OffsetDateTime::class.java).toInstant())")
    }

    @Test
    fun `nullable TIMESTAMPTZ domain resultSetAction chains safe calls through toInstant`() {
      val domain = Domain(name = "occurred_at", baseType = "timestamptz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("moment", type = "occurred_at", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getObject(1, java.time.OffsetDateTime::class.java)?.toInstant()?.let { occurredAtAdapter.decode(it) }",
      )
    }

    @Test
    fun `non-null TIMESTAMPTZ domain statementAction converts the encoded Instant back to OffsetDateTime`() {
      val domain = Domain(name = "occurred_at", baseType = "timestamptz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("moment", type = "occurred_at")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("moment"))
      assertThat(action.toString()).isEqualTo(
        "setObject(1, java.time.OffsetDateTime.ofInstant(occurredAtAdapter.encode(moment), java.time.ZoneOffset.UTC))",
      )
    }

    @Test
    fun `nullable TIMESTAMPTZ domain statementAction uses setNull with TIMESTAMP_WITH_TIMEZONE`() {
      val domain = Domain(name = "occurred_at", baseType = "timestamptz")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("moment", type = "occurred_at", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("moment"))
      assertThat(action.toString())
        .contains("java.time.OffsetDateTime.ofInstant(occurredAtAdapter.encode(it), java.time.ZoneOffset.UTC)")
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)")
    }

    @Test
    fun `UUID domain resolves to UUID value class`() {
      val domain = Domain(name = "external_id", baseType = "uuid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("id", type = "external_id")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "ExternalId"))
    }

    @Test
    fun `non-null UUID domain resultSetAction uses the class-qualified getObject overload`() {
      // java.sql.ResultSet.getObject(int) is declared to return Object, so a bare getObject(index)
      // call is statically Any in Kotlin — it will not compile as an argument to
      // ColumnAdapter<ExternalId, UUID>.decode, even though pgjdbc's plain getObject(int) does
      // return a java.util.UUID instance at runtime for a uuid column (verified against pgjdbc's
      // PgResultSet.internalGetObject). The class-qualified overload fixes the static type.
      val domain = Domain(name = "external_id", baseType = "uuid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("id", type = "external_id")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("externalIdAdapter.decode(getObject(1, java.util.UUID::class.java))")
    }

    @Test
    fun `nullable UUID domain resultSetAction uses a safe call through the class-qualified getObject`() {
      val domain = Domain(name = "external_id", baseType = "uuid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("id", type = "external_id", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString())
        .isEqualTo("getObject(1, java.util.UUID::class.java)?.let { externalIdAdapter.decode(it) }")
    }

    @Test
    fun `non-null UUID domain statementAction uses plain setObject`() {
      // pgjdbc's setObject(int, Object) dispatches on UUID directly (verified against pgjdbc's
      // PgPreparedStatement.setObject), so no Types hint is needed for the non-null case.
      val domain = Domain(name = "external_id", baseType = "uuid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("id", type = "external_id")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("id"))
      assertThat(action.toString()).isEqualTo("setObject(1, externalIdAdapter.encode(id))")
    }

    @Test
    fun `nullable UUID domain statementAction uses setNull with OTHER`() {
      val domain = Domain(name = "external_id", baseType = "uuid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("id", type = "external_id", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("id"))
      assertThat(action.toString()).contains("setObject(1, externalIdAdapter.encode(it))")
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.OTHER)")
    }

    @Test
    fun `BYTEA domain resolves to ByteArray value class`() {
      val domain = Domain(name = "thumbnail", baseType = "bytea")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("data", type = "thumbnail")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "Thumbnail"))
    }

    @Test
    fun `non-null BYTEA domain resultSetAction uses getBytes`() {
      val domain = Domain(name = "thumbnail", baseType = "bytea")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("data", type = "thumbnail")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("thumbnailAdapter.decode(getBytes(1))")
    }

    @Test
    fun `non-null BYTEA domain statementAction uses setBytes`() {
      val domain = Domain(name = "thumbnail", baseType = "bytea")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("data", type = "thumbnail")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("data"))
      assertThat(action.toString()).isEqualTo("setBytes(1, thumbnailAdapter.encode(data))")
    }

    @Test
    fun `nullable BYTEA domain statementAction uses setNull with BINARY`() {
      val domain = Domain(name = "thumbnail", baseType = "bytea")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("data", type = "thumbnail", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("data"))
      assertThat(action.toString()).contains("setBytes(1, thumbnailAdapter.encode(it))")
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.BINARY)")
    }

    @Test
    fun `OID domain resolves to Blob value class`() {
      val domain = Domain(name = "large_object_ref", baseType = "oid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("ref", type = "large_object_ref")

      assertThat(repository.resolveColumnType(col)).isEqualTo(ClassName("test", "LargeObjectRef"))
    }

    @Test
    fun `non-null OID domain resultSetAction uses getBlob`() {
      val domain = Domain(name = "large_object_ref", baseType = "oid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("ref", type = "large_object_ref")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("largeObjectRefAdapter.decode(getBlob(1))")
    }

    @Test
    fun `non-null OID domain statementAction uses setBlob`() {
      val domain = Domain(name = "large_object_ref", baseType = "oid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("ref", type = "large_object_ref")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("ref"))
      assertThat(action.toString()).isEqualTo("setBlob(1, largeObjectRefAdapter.encode(ref))")
    }

    @Test
    fun `nullable OID domain statementAction uses setNull with BLOB`() {
      val domain = Domain(name = "large_object_ref", baseType = "oid")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(domain))))
      val repository = TypeRepository("test", catalog)
      val col = column("ref", type = "large_object_ref", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("ref"))
      assertThat(action.toString()).contains("setBlob(1, largeObjectRefAdapter.encode(it))")
      assertThat(action.toString()).contains("setNull(1, java.sql.Types.BLOB)")
    }
  }

  /**
   * Direct tests for [resolveWireCodec], verifying the rendered JDBC read/write shape for each
   * supported Postgres base type.
   *
   * These tests ensure that the getter/setter calls and `Types` constants are correct for each
   * base type. A mistake here would generate code that compiles but uses the wrong JDBC method at
   * runtime.
   */
  @Nested
  inner class DomainBaseTypeResolution {

    @Test
    fun `text resolves to getString and setString`() {
      val codec = resolveWireCodec("text", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getString(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getString(1)")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setString(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("setString(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.VARCHAR)")
    }

    @Test
    fun `varchar resolves same as text`() {
      val codec = resolveWireCodec("varchar", false)!!
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setString(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.VARCHAR)")
    }

    @Test
    fun `bpchar resolves same as text`() {
      val codec = resolveWireCodec("bpchar", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getString(1)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.VARCHAR)")
    }

    @Test
    fun `int2 resolves to getShort and setShort`() {
      val codec = resolveWireCodec("int2", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getShort(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getShort(1).takeUnless { wasNull() }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setShort(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("norm.setShort(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.SMALLINT)")
    }

    @Test
    fun `int4 resolves to getInt and setInt`() {
      val codec = resolveWireCodec("int4", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getInt(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getInt(1).takeUnless { wasNull() }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setInt(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("norm.setInt(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.INTEGER)")
    }

    @Test
    fun `int8 resolves to getLong and setLong`() {
      val codec = resolveWireCodec("int8", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getLong(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getLong(1).takeUnless { wasNull() }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setLong(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("norm.setLong(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.BIGINT)")
    }

    @Test
    fun `float4 resolves to getFloat and setFloat`() {
      val codec = resolveWireCodec("float4", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getFloat(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getFloat(1).takeUnless { wasNull() }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setFloat(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("norm.setFloat(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.REAL)")
    }

    @Test
    fun `float8 resolves to getDouble and setDouble`() {
      val codec = resolveWireCodec("float8", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getDouble(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getDouble(1).takeUnless { wasNull() }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setDouble(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("norm.setDouble(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.DOUBLE)")
    }

    @Test
    fun `bool resolves to getBoolean and setBoolean`() {
      val codec = resolveWireCodec("bool", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getBoolean(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getBoolean(1).takeUnless { wasNull() }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setBoolean(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("norm.setBoolean(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.BOOLEAN)")
    }

    @Test
    fun `numeric resolves to getBigDecimal and setBigDecimal`() {
      val codec = resolveWireCodec("numeric", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getBigDecimal(1)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getBigDecimal(1)")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setBigDecimal(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("setBigDecimal(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.NUMERIC)")
    }

    @Test
    fun `jsonb resolves to getString and setObject with Types OTHER`() {
      val codec = resolveWireCodec("jsonb", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getString(1)")
      // setObject(..., Types.OTHER) is required — Postgres JDBC rejects setString() for jsonb columns
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setObject(1, value, java.sql.Types.OTHER)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setObject(1, value, java.sql.Types.OTHER)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.OTHER)")
    }

    @Test
    fun `json resolves to getString and setObject with Types OTHER`() {
      val codec = resolveWireCodec("json", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getString(1)")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setObject(1, value, java.sql.Types.OTHER)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.OTHER)")
    }

    @Test
    fun `uuid resolves to getObject and setObject with a UUID class hint`() {
      val codec = resolveWireCodec("uuid", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getObject(1, java.util.UUID::class.java)")
      assertThat(codec.read(1, true).toString()).isEqualTo("getObject(1, java.util.UUID::class.java)")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setObject(1, value)")
      assertThat(codec.writeNullable(index(1), CodeBlock.of("value")).toString()).isEqualTo("setObject(1, value)")
      assertThat(codec.writeNull(index(1)).toString()).isEqualTo("setNull(1, java.sql.Types.OTHER)")
    }

    @Test
    fun `pg_catalog qualified scalar resolves to the same codec as the unqualified name`() {
      val codec = resolveWireCodec("pg_catalog.int4", false)!!
      assertThat(codec.read(1, false).toString()).isEqualTo("getInt(1)")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString()).isEqualTo("setInt(1, value)")
    }

    @Test
    fun `array resolves to an array of the element codec`() {
      val codec = resolveWireCodec("int4", true)!!
      assertThat(codec.kotlinType.toString()).isEqualTo("kotlin.Array<kotlin.Int?>")
      assertThat(codec.read(1, true).toString())
        .isEqualTo("getArray(1)?.norm.mapElements { getInt(2).takeUnless { wasNull() } }")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setArray(1, value.norm.toSqlArray(connection, \"int4\"))")
    }

    @Test
    fun `pg_catalog qualified array element is stripped and canonicalized`() {
      val codec = resolveWireCodec("pg_catalog.int4", true)!!
      assertThat(codec.kotlinType.toString()).isEqualTo("kotlin.Array<kotlin.Int?>")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setArray(1, value.norm.toSqlArray(connection, \"int4\"))")
    }

    @Test
    fun `SQL spelling array element is canonicalized for createArrayOf`() {
      val codec = resolveWireCodec("integer", true)!!
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setArray(1, value.norm.toSqlArray(connection, \"int4\"))")
    }

    @Test
    fun `oid scalar resolves to Blob`() {
      val codec = resolveWireCodec("oid", false)!!
      assertThat(codec.kotlinType.toString()).isEqualTo("java.sql.Blob")
      assertThat(codec.read(1, false).toString()).isEqualTo("getBlob(1)")
    }

    @Test
    fun `oid array resolves to an array of nullable Long`() {
      for (typeName in listOf("oid", "pg_catalog.oid")) {
        val codec = resolveWireCodec(typeName, true)!!
        assertThat(codec.kotlinType.toString()).isEqualTo("kotlin.Array<kotlin.Long?>")
        assertThat(codec.read(1, false).toString())
          .isEqualTo("getArray(1).norm.mapElements { getLong(2).takeUnless { wasNull() } }")
        assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
          .isEqualTo("setArray(1, value.norm.toSqlArray(connection, \"oid\"))")
      }
    }

    @Test
    fun `array of a name that is not a base type returns null`() {
      assertThat(resolveWireCodec("mood", true)).isEqualTo(null)
    }

    @Test
    fun `domain base type translates an array name to an array and any other name to a scalar`() {
      assertThat(resolveDomainBaseWireCodec("_int4")!!.kotlinType.toString()).isEqualTo("kotlin.Array<kotlin.Int?>")
      assertThat(resolveDomainBaseWireCodec("int4")!!.kotlinType.toString()).isEqualTo("kotlin.Int")
      assertThat(resolveDomainBaseWireCodec("_mood")).isEqualTo(null)
    }

    @Test
    fun `domain base type over oid array resolves to an array of nullable Long`() {
      val codec = resolveDomainBaseWireCodec("_oid")!!
      assertThat(codec.kotlinType.toString()).isEqualTo("kotlin.Array<kotlin.Long?>")
      assertThat(codec.write(index(1), CodeBlock.of("value")).toString())
        .isEqualTo("setArray(1, value.norm.toSqlArray(connection, \"oid\"))")
    }

    @Test
    fun `unsupported type returns null`() {
      // xml has no entry anywhere -- Norm does not map it to a Kotlin type, as a plain column
      // type or a domain base. bytea is supported (see POSTGRES_BASE_TYPES), so CREATE DOMAIN d AS
      // bytea does not abort code generation.
      assertThat(resolveWireCodec("xml", false)).isEqualTo(null)
    }
  }

  /**
   * Pins that no [resolveWireCodec] entry generates a bare `getObject(index)` read.
   * `java.sql.ResultSet.getObject(int)` is declared to return `Object`, so that read is statically
   * `Any` in Kotlin no matter what concrete type pgjdbc's `PgResultSet` returns at runtime — it does
   * not compile as an argument to `ColumnAdapter<Application, Wire>.decode`. Entries such as `uuid`
   * read through the class-hinted `getObject(index, Class)` overload. This sweeps every entry
   * [resolveWireCodec] can produce, for both a `NOT NULL` and a nullable read, so a type added
   * without a class hint fails immediately, before any generated scenario is compiled.
   */
  @Nested
  inner class GetObjectReadsRequireAClassHint {

    @Test
    fun `every resolveWireCodec entry's read avoids a bare getObject`() {
      val bareGetObjectReads = POSTGRES_BASE_TYPES.keys
        .flatMap { key ->
          val codec = resolveWireCodec(key, false)!!
          listOf(codec.read(1, false).toString(), codec.read(1, true).toString())
        }
        .filter { Regex("""\bgetObject\(1\)""").containsMatchIn(it) }

      assertThat(bareGetObjectReads).isEmpty()
    }
  }

  /**
   * Pins the exact shape [ScalarSqlMappable.statementAction] renders for a nullable plain column
   * of each of the five [WireCodec] kinds. Golden-file invariance alone would not catch a regression here — a
   * scenario compiling successfully says nothing about which exact `wasNull()`/`setNull` fallback
   * ran, only that some shape did.
   */
  @Nested
  inner class NullablePlainColumnWriteShapes {

    @Test
    fun `PrimitiveCodec nullable write uses the norm set extension`() {
      val codec = resolveWireCodec("int4", false)!!
      val action = ScalarSqlMappable(codec, notNull = false).statementAction(index(1), CodeBlock.of("value"))
      assertThat(action.toString()).isEqualTo("norm.setInt(1, value)")
    }

    @Test
    fun `ObjectGetterCodec nullable write uses the plain setter`() {
      val codec = resolveWireCodec("text", false)!!
      val action = ScalarSqlMappable(codec, notNull = false).statementAction(index(1), CodeBlock.of("value"))
      assertThat(action.toString()).isEqualTo("setString(1, value)")
    }

    @Test
    fun `ClassHintedObjectCodec nullable write uses the plain setObject`() {
      val codec = resolveWireCodec("uuid", false)!!
      val action = ScalarSqlMappable(codec, notNull = false).statementAction(index(1), CodeBlock.of("value"))
      assertThat(action.toString()).isEqualTo("setObject(1, value)")
    }

    @Test
    fun `TypesOtherCodec nullable write uses setObject with Types OTHER`() {
      val codec = resolveWireCodec("jsonb", false)!!
      val action = ScalarSqlMappable(codec, notNull = false).statementAction(index(1), CodeBlock.of("value"))
      assertThat(action.toString()).isEqualTo("setObject(1, value, java.sql.Types.OTHER)")
    }

    @Test
    fun `InstantViaOffsetDateTimeCodec nullable write uses the safe-call setNull fallback`() {
      val codec = resolveWireCodec("timestamptz", false)!!
      val action = ScalarSqlMappable(codec, notNull = false).statementAction(index(1), CodeBlock.of("value"))
      assertThat(action.toString()).isEqualTo(
        "value?.let { setObject(1, java.time.OffsetDateTime.ofInstant(it, java.time.ZoneOffset.UTC)) } " +
          "?: setNull(1, java.sql.Types.TIMESTAMP_WITH_TIMEZONE)",
      )
    }
  }

  @Nested
  inner class UserTypeMappings {

    private val moodEnum = Enum(name = "mood", vals = listOf("happy", "sad", "angry"))
    private val emailDomain = Domain(name = "email", baseType = "text")
    private val positiveIntDomain = Domain(name = "positive_integer", baseType = "int4")

    @Test
    fun `type-level override on enum type`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", enums = listOf(moodEnum))))
      val mappings = listOf(
        TypeMapping.ByType("mood", "com.example.CustomMood", "com.example.CustomMoodAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)
      val col = column("current_mood", type = "mood")
      val kotlinType = repository.resolveColumnType(col)
      assertThat(kotlinType).isEqualTo(ClassName("com.example", "CustomMood"))
    }

    @Test
    fun `type-level override on domain type`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(emailDomain))))
      val mappings = listOf(
        TypeMapping.ByType("email", "com.example.CustomEmail", "com.example.CustomEmailAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)
      val col = column("email", type = "email")
      val kotlinType = repository.resolveColumnType(col)
      assertThat(kotlinType).isEqualTo(ClassName("com.example", "CustomEmail"))
    }

    @Test
    fun `type-level override on standard type`() {
      val mappings = listOf(
        TypeMapping.ByType("jsonb", "com.example.JsonData", "com.example.JsonDataAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb")
      val kotlinType = repository.resolveColumnType(col)
      assertThat(kotlinType).isEqualTo(ClassName("com.example", "JsonData"))
    }

    @Test
    fun `column-level override`() {
      val mappings = listOf(
        TypeMapping.ByColumn("users", "metadata", "com.example.Metadata", "com.example.MetadataAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb", table = Identifier(name = "users"))
      val kotlinType = repository.resolveColumnType(col)
      assertThat(kotlinType).isEqualTo(ClassName("com.example", "Metadata"))
    }

    @Test
    fun `column override takes precedence over type override`() {
      val mappings = listOf(
        TypeMapping.ByType("jsonb", "com.example.JsonData", "com.example.JsonDataAdapter"),
        TypeMapping.ByColumn("users", "preferences", "com.example.UserPrefs", "com.example.UserPrefsAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)

      // Column override wins for users.preferences
      val prefsCol = column("preferences", type = "jsonb", table = Identifier(name = "users"))
      assertThat(repository.resolveColumnType(prefsCol)).isEqualTo(ClassName("com.example", "UserPrefs"))

      // Type override applies to other jsonb columns
      val settingsCol = column("settings", type = "jsonb", table = Identifier(name = "users"))
      assertThat(repository.resolveColumnType(settingsCol)).isEqualTo(ClassName("com.example", "JsonData"))
    }

    @Test
    fun `type override suppresses auto-generated enum`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", enums = listOf(moodEnum))))
      val mappings = listOf(
        TypeMapping.ByType("mood", "com.example.CustomMood", "com.example.CustomMoodAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)
      repository.resolveMappableType(column("current_mood", type = "mood"))

      val col = column("current_mood", type = "mood")
      val resolved = repository.resolveMappableType(col)
      assertThat(resolved.typeName).isEqualTo(ClassName("com.example", "CustomMood"))
      assertThat(repository.referencedAdapterTypes).isEmpty()
    }

    @Test
    fun `type override suppresses auto-generated domain`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(emailDomain))))
      val mappings = listOf(
        TypeMapping.ByType("email", "com.example.CustomEmail", "com.example.CustomEmailAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)
      val col = column("email", type = "email")
      val resolved = repository.resolveMappableType(col)
      assertThat(resolved.typeName).isEqualTo(ClassName("com.example", "CustomEmail"))
      assertThat(repository.referencedAdapterTypes).isEmpty()
    }

    @Test
    fun `column override does NOT suppress auto-generated enum`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", enums = listOf(moodEnum))))
      val mappings = listOf(
        TypeMapping.ByColumn("users", "current_mood", "com.example.CustomMood", "com.example.CustomMoodAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)

      // Column override applies to users.current_mood
      val overriddenCol = column("current_mood", type = "mood", table = Identifier(name = "users"))
      assertThat(repository.resolveColumnType(overriddenCol))
        .isEqualTo(ClassName("com.example", "CustomMood"))

      // Another mood column still resolves to auto-generated enum
      val otherCol = column("previous_mood", type = "mood")
      assertThat(repository.resolveColumnType(otherCol))
        .isEqualTo(ClassName("test", "Mood"))

      // The enum is referenced by the non-overridden column.
      assertThat(repository.referencedAdapterTypes).contains(GeneratedAdapterType.Enum(moodEnum, "test"))
    }

    @Test
    fun `column override does NOT suppress auto-generated domain`() {
      val catalog = Catalog(
        schemas = listOf(Schema(name = "public", domains = listOf(emailDomain, positiveIntDomain))),
      )
      val mappings = listOf(
        TypeMapping.ByColumn("users", "email", "com.example.CustomEmail", "com.example.CustomEmailAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)

      // Column override applies to users.email
      val overriddenCol = column("email", type = "email", table = Identifier(name = "users"))
      assertThat(repository.resolveColumnType(overriddenCol))
        .isEqualTo(ClassName("com.example", "CustomEmail"))

      // Another email column still resolves to auto-generated value class
      val otherCol = column("contact_email", type = "email")
      assertThat(repository.resolveColumnType(otherCol))
        .isEqualTo(ClassName("test", "Email"))

      // The domain is referenced by the non-overridden column.
      assertThat(repository.referencedAdapterTypes).contains(GeneratedAdapterType.Domain(emailDomain, "test"))
    }

    @Test
    fun `column override matches the real source column, not a CTE's own output alias`() {
      // JdbcAnalyzer.buildResultColumns populates originalName from the node tree's own
      // :resorigtbl/:resorigcol -- the real source column, resolved through a CTE even when the
      // outer select item is a plain reference to the CTE's own (possibly renamed) output alias.
      // tryResolveColumnOverride keys columnLevelOverrides off that same originalName, so a
      // columnMapping("parent", "id") must match a column whose outer name is "parentId" as long as
      // its originalName is "id".
      val mappings = listOf(
        TypeMapping.ByColumn("parent", "id", "com.example.ParentId", "com.example.ParentIdAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)

      val cteRenamedPassthroughColumn = column(
        name = "parentId",
        type = "int4",
        table = Identifier(name = "parent"),
        originalName = "id",
      )

      assertThat(repository.resolveColumnType(cteRenamedPassthroughColumn))
        .isEqualTo(ClassName("com.example", "ParentId"))
    }

    @Test
    fun `unsupported postgres type in type mapping produces error`() {
      val mappings = listOf(
        TypeMapping.ByType("xml", "com.example.XmlDoc", "com.example.XmlDocAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("doc", type = "xml")

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(col)
      }
      assertThat(exception.message!!).contains("xml")
      assertThat(exception.message!!).contains("cannot be used with a custom adapter")
    }

    @Test
    fun `non-null type override uses adapter decode in resultSetAction`() {
      val mappings = listOf(
        TypeMapping.ByType("jsonb", "com.example.JsonData", "com.example.JsonDataAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("jsonbAdapter.decode(getString(1))")
    }

    @Test
    fun `nullable type override uses safe call in resultSetAction`() {
      val mappings = listOf(
        TypeMapping.ByType("jsonb", "com.example.JsonData", "com.example.JsonDataAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb", notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo("getString(1)?.let { jsonbAdapter.decode(it) }")
    }

    @Test
    fun `non-null type override uses setObject with Types OTHER in statementAction`() {
      val mappings = listOf(
        TypeMapping.ByType("jsonb", "com.example.JsonData", "com.example.JsonDataAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb")
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("metadata"))
      assertThat(action.toString()).isEqualTo("setObject(1, jsonbAdapter.encode(metadata), java.sql.Types.OTHER)")
    }

    @Test
    fun `nullable type override uses setNull fallback in statementAction`() {
      val mappings = listOf(
        TypeMapping.ByType("jsonb", "com.example.JsonData", "com.example.JsonDataAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb", notNull = false)
      val action = repository.resolveMappableType(col).statementAction(index(1), CodeBlock.of("metadata"))
      assertThat(action.toString()).contains("jsonbAdapter.encode(")
      assertThat(action.toString()).contains("setNull(1,")
    }

    @Test
    fun `type override on enum resolves JDBC type through enum`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", enums = listOf(moodEnum))))
      val mappings = listOf(
        TypeMapping.ByType("mood", "com.example.CustomMood", "com.example.CustomMoodAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)
      val col = column("current_mood", type = "mood")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      // Enums use getString/setString — the override should use the same wire type
      assertThat(accessor.toString()).isEqualTo("moodAdapter.decode(getString(1))")
    }

    @Test
    fun `type override on domain resolves JDBC type through domain base`() {
      val catalog = Catalog(
        schemas = listOf(Schema(name = "public", domains = listOf(positiveIntDomain))),
      )
      val mappings = listOf(
        TypeMapping.ByType(
          "positive_integer",
          "com.example.Age",
          "com.example.AgeAdapter",
        ),
      )
      val repository = TypeRepository("test", catalog, mappings)
      val col = column("age", type = "positive_integer")
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      // Domain base type is int4 → getInt
      assertThat(accessor.toString()).isEqualTo("positiveIntegerAdapter.decode(getInt(1))")
    }

    @Test
    fun `date array with a type override reads elements through the date codec`() {
      val mappings = listOf(
        TypeMapping.ByType("date", "com.example.CalendarDate", "com.example.CalendarDateAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("holidays", type = "date", isArray = true)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1).norm.mapElements { getObject(2, java.time.LocalDate::class.java)" +
          "?.let { dateAdapter.decode(it) } }",
      )
    }

    @Test
    fun `timestamptz array with a type override converts elements to Instant before the adapter`() {
      val mappings = listOf(
        TypeMapping.ByType("timestamptz", "com.example.Moment", "com.example.MomentAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("moments", type = "timestamptz", isArray = true, notNull = false)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1)?.norm.mapElements { getObject(2, java.time.OffsetDateTime::class.java)?.toInstant()" +
          "?.let { timestamptzAdapter.decode(it) } }",
      )
    }

    @Test
    fun `column-level override on a date array reads elements through the date codec`() {
      val mappings = listOf(
        TypeMapping.ByColumn("events", "days", "com.example.CalendarDate", "com.example.CalendarDateAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("days", type = "date", isArray = true, table = Identifier(name = "events"))
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1).norm.mapElements { getObject(2, java.time.LocalDate::class.java)" +
          "?.let { eventsDaysAdapter.decode(it) } }",
      )
    }

    @Test
    fun `type override on an integer domain array re-types its elements to the domain base type`() {
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(positiveIntDomain))))
      val mappings = listOf(
        TypeMapping.ByType("positive_integer", "com.example.Age", "com.example.AgeAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)
      val col = column("ages", type = "positive_integer", isArray = true)
      val accessor = repository.resolveMappableType(col).resultSetAction(1)
      assertThat(accessor.toString()).isEqualTo(
        "getArray(1).norm.withElementType(this.statement.connection, \"int4\")" +
          ".norm.mapElements { getInt(2).takeUnless { wasNull() }?.let { positiveIntegerAdapter.decode(it) } }",
      )
    }

    @Test
    fun `type-level override on an array column of an array-based domain throws naming the domain and base type`() {
      val intSetDomain = Domain(name = "int_set", baseType = "_int4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(intSetDomain))))
      val mappings = listOf(
        TypeMapping.ByType("int_set", "com.example.TagIds", "com.example.TagIdsAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(column("tag_id_sets", type = "int_set", isArray = true))
      }
      assertThat(exception.message!!).contains("int_set")
      assertThat(exception.message!!).contains("_int4")
      assertThat(exception.message!!).contains("array")
    }

    @Test
    fun `column-level override on an array column of an array-based domain throws naming the domain and base type`() {
      val intSetDomain = Domain(name = "int_set", baseType = "_int4")
      val catalog = Catalog(schemas = listOf(Schema(name = "public", domains = listOf(intSetDomain))))
      val mappings = listOf(
        TypeMapping.ByColumn("tags", "tag_id_sets", "com.example.TagIds", "com.example.TagIdsAdapter"),
      )
      val repository = TypeRepository("test", catalog, mappings)

      val exception = assertThrows<IllegalStateException> {
        repository.resolveMappableType(
          column("tag_id_sets", type = "int_set", isArray = true, table = Identifier(name = "tags")),
        )
      }
      assertThat(exception.message!!).contains("int_set")
      assertThat(exception.message!!).contains("_int4")
      assertThat(exception.message!!).contains("array")
    }

    @Test
    fun `type-level override with generic Kotlin type`() {
      val mappings = listOf(
        TypeMapping.ByType(
          "jsonb",
          "kotlin.collections.Map<kotlin.String, kotlin.Any?>",
          "com.example.JsonAdapter",
        ),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("metadata", type = "jsonb")
      val kotlinType = repository.resolveColumnType(col)
      val expectedType = Map::class.asTypeName().parameterizedBy(
        String::class.asTypeName(),
        ANY.copy(nullable = true),
      )
      assertThat(kotlinType).isEqualTo(expectedType)
    }

    @Test
    fun `column-level override with generic Kotlin type`() {
      val mappings = listOf(
        TypeMapping.ByColumn(
          "events",
          "payload",
          "kotlin.collections.Map<kotlin.String, kotlin.Any?>",
          "com.example.PayloadAdapter",
        ),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val col = column("payload", type = "jsonb", table = Identifier(name = "events"))
      val kotlinType = repository.resolveColumnType(col)
      val expectedType = Map::class.asTypeName().parameterizedBy(
        String::class.asTypeName(),
        ANY.copy(nullable = true),
      )
      assertThat(kotlinType).isEqualTo(expectedType)
    }

    @Test
    fun `adapter constructor parameter and column binding agree when two schemas declare the same domain name`() {
      val catalog = Catalog(
        schemas = listOf(
          Schema(name = "first", domains = listOf(Domain(name = "code", baseType = "text"))),
          Schema(name = "second", domains = listOf(Domain(name = "code", baseType = "int4"))),
        ),
      )
      val mappings = listOf(
        TypeMapping.ByType("code", "com.example.Code", "com.example.CodeAdapter"),
      )
      val query = Query(
        name = "listCodes",
        cmd = Command.MANY,
        text = "SELECT code FROM item",
        columns = listOf(Column(name = "code", notNull = true, type = Identifier(name = "code"))),
      )

      val files = generateCode(catalog, listOf(query), "test.example", emptySet(), emptySet(), mappings)

      val contents = files.first { it.name.endsWith("PostgresQueries.kt") }.contents
      assertThat(contents).contains("ColumnAdapter<Code, Int>")
      assertThat(contents).contains("codeAdapter.decode(getInt(")
    }

    @Test
    fun `type mapping on an unsupported type fails even when no query uses it`() {
      val mappings = listOf(
        TypeMapping.ByType("xml", "com.example.XmlDoc", "com.example.XmlDocAdapter"),
      )

      val exception = assertThrows<IllegalStateException> {
        generateCode(Catalog(), emptyList(), "test.example", emptySet(), emptySet(), mappings)
      }

      assertThat(exception.message!!).contains("xml")
      assertThat(exception.message!!).contains("cannot be used with a custom adapter")
    }
  }

  @Nested
  inner class OverLengthIdentifierColumnOverride {

    // Exactly 70 ASCII characters -- what a user would write into typeMapping.column.<table>.<column>
    // configuration, taken straight from their own DDL.
    private val overLengthTableName =
      "table_column_override_truncation_test_over_length_identifier_namezzzzz"

    private val overLengthColumnName =
      "column_override_truncation_test_case_over_length_identifier_namezzzzzz"

    @Test
    fun `column override configured with the full over-length name matches the server-truncated catalog column`() {
      // The catalog only ever holds the truncated name, so an override keyed by the full name the
      // user wrote would never match.
      val mappings = listOf(
        TypeMapping.ByColumn(
          overLengthTableName,
          overLengthColumnName,
          "com.example.CustomType",
          "com.example.CustomTypeAdapter",
        ),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val serverTruncatedColumn = column(
        name = "value",
        type = "jsonb",
        table = Identifier(name = truncateIdentifier(overLengthTableName)),
        originalName = truncateIdentifier(overLengthColumnName),
      )

      assertThat(repository.resolveColumnType(serverTruncatedColumn))
        .isEqualTo(ClassName("com.example", "CustomType"))
    }

    @Test
    fun `column override with a name already within the byte budget still resolves`() {
      // Companion to the over-length case above: an override whose names are already <= 63 bytes must
      // keep matching exactly, catching an over-eager truncation that would corrupt a short name too.
      val mappings = listOf(
        TypeMapping.ByColumn("short_table", "short_column", "com.example.CustomType", "com.example.CustomTypeAdapter"),
      )
      val repository = TypeRepository("test", Catalog(), mappings)
      val shortNamedColumn = column(
        name = "value",
        type = "jsonb",
        table = Identifier(name = "short_table"),
        originalName = "short_column",
      )

      assertThat(repository.resolveColumnType(shortNamedColumn)).isEqualTo(ClassName("com.example", "CustomType"))
    }
  }

  /** A fixed JDBC bind position rendered as a [CodeBlock], for [SqlMappable.statementAction] and [WireCodec.write]. */
  private fun index(position: Int): CodeBlock = CodeBlock.of("%L", position)
}
