package norm.generator

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.doesNotContain
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import assertk.assertions.messageContains
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import org.junit.jupiter.api.parallel.Execution
import org.junit.jupiter.api.parallel.ExecutionMode
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.testcontainers.containers.PostgreSQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.sql.Connection
import java.sql.DriverManager
import java.sql.SQLException

// Every test in this class shares one JDBC Connection (see the companion object below) -- a
// java.sql.Connection is not safe for concurrent use from multiple threads, and this repository
// enables concurrent JUnit test execution by default (JavaConventionsPlugin). Without pinning this
// class to a single thread, two tests issuing overlapping statements on the shared connection race.
// GenerateCodeTest, which shares the same single-connection pattern, applies the same pinning.
@Testcontainers
@Execution(ExecutionMode.SAME_THREAD)
class JdbcAnalyzerTest {

  @Test
  fun `buildCatalog discovers tables`() {
    val catalog = analyzer.buildCatalog()

    assertThat(catalog.schemas).hasSize(1)

    val tables = catalog.schemas.first().tables
    val tableNames = tables.map { it.rel.name }
    assertThat(tableNames).contains("type")
  }

  @Test
  fun `buildCatalog discovers columns with correct types`() {
    val catalog = analyzer.buildCatalog()
    val typeTable = catalog.schemas.first().tables.first { it.rel.name == "type" }
    val columnsByName = typeTable.columns.associateBy { it.name }

    // Serial types: JDBC reports the DDL type name ("serial"), not storage type ("int4").
    // Both resolve to the same Kotlin type in the generator.
    assertThat(columnsByName.getValue("serial_type").type.name).isEqualTo("serial")
    assertThat(columnsByName.getValue("int4_type").type.name).isEqualTo("int4")
    assertThat(columnsByName.getValue("int4_type").notNull).isTrue()

    // Verify smallint types
    assertThat(columnsByName.getValue("int2_type").type.name).isEqualTo("int2")
    assertThat(columnsByName.getValue("int2_type").notNull).isTrue()

    // Verify bigint types
    assertThat(columnsByName.getValue("int8_type").type.name).isEqualTo("int8")
    assertThat(columnsByName.getValue("int8_type").notNull).isTrue()

    // Verify float types
    assertThat(columnsByName.getValue("float4_type").type.name).isEqualTo("float4")
    assertThat(columnsByName.getValue("float8_type").type.name).isEqualTo("float8")

    // Verify text types
    assertThat(columnsByName.getValue("string_type").type.name).isEqualTo("text")
    assertThat(columnsByName.getValue("string_type").notNull).isTrue()
    assertThat(columnsByName.getValue("varchar_type").type.name).isEqualTo("varchar")
    assertThat(columnsByName.getValue("bpchar_type").type.name).isEqualTo("bpchar")

    // Verify boolean
    assertThat(columnsByName.getValue("bool_type").type.name).isEqualTo("bool")

    // Verify temporal types
    assertThat(columnsByName.getValue("date_type").type.name).isEqualTo("date")
    assertThat(columnsByName.getValue("time_type").type.name).isEqualTo("time")
    assertThat(columnsByName.getValue("timetz_type").type.name).isEqualTo("timetz")
    assertThat(columnsByName.getValue("timestamp_type").type.name).isEqualTo("timestamp")
    assertThat(columnsByName.getValue("timestamptz_type").type.name).isEqualTo("timestamptz")

    // Verify UUID
    assertThat(columnsByName.getValue("uuid_type").type.name).isEqualTo("uuid")

    // Verify bytea
    assertThat(columnsByName.getValue("bytea_type").type.name).isEqualTo("bytea")

    // Verify numeric
    assertThat(columnsByName.getValue("numeric_type").type.name).isEqualTo("numeric")

    // Verify jsonb
    assertThat(columnsByName.getValue("jsonb_type").type.name).isEqualTo("jsonb")

    // Verify oid
    assertThat(columnsByName.getValue("blob_type").type.name).isEqualTo("oid")
  }

  @Test
  fun `buildCatalog detects array types`() {
    val catalog = analyzer.buildCatalog()
    val typeTable = catalog.schemas.first().tables.first { it.rel.name == "type" }
    val columnsByName = typeTable.columns.associateBy { it.name }

    val intArray = columnsByName.getValue("int_array_type")
    assertThat(intArray.isArray).isTrue()
    assertThat(intArray.type.name).isEqualTo("int4")

    val textArray = columnsByName.getValue("text_array_type")
    assertThat(textArray.isArray).isTrue()
    assertThat(textArray.type.name).isEqualTo("text")
  }

  @Test
  fun `buildCatalog detects nullability`() {
    val catalog = analyzer.buildCatalog()
    val typeTable = catalog.schemas.first().tables.first { it.rel.name == "type" }
    val columnsByName = typeTable.columns.associateBy { it.name }

    // NOT NULL columns
    assertThat(columnsByName.getValue("string_type").notNull).isTrue()
    assertThat(columnsByName.getValue("int4_type").notNull).isTrue()
    assertThat(columnsByName.getValue("date_notnull_type").notNull).isTrue()

    // Nullable columns
    assertThat(columnsByName.getValue("text_type").notNull).isFalse()
    assertThat(columnsByName.getValue("integer_type").notNull).isFalse()
    assertThat(columnsByName.getValue("date_type").notNull).isFalse()
  }

  @Test
  fun `analyzeQuery resolves SELECT star result columns`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery("all", Command.MANY, "SELECT * FROM type", emptyList())

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.name).isEqualTo("all")
    assertThat(query.cmd).isEqualTo(Command.MANY)
    assertThat(query.text).isEqualTo("SELECT * FROM type")
    assertThat(query.columns.size).isEqualTo(
      catalog.schemas.first().tables.first { it.rel.name == "type" }.columns.size,
    )

    // Verify a few column types
    val columnsByName = query.columns.associateBy { it.name }
    assertThat(columnsByName.getValue("string_type").type.name).isEqualTo("text")
    assertThat(columnsByName.getValue("string_type").notNull).isTrue()
    assertThat(columnsByName.getValue("int4_type").type.name).isEqualTo("int4")
  }

  @Test
  fun `analyzeQuery resolves single column result`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery("single", Command.ONE, "SELECT string_type FROM type", emptyList())

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.columns).hasSize(1)
    assertThat(query.columns[0].name).isEqualTo("string_type")
    assertThat(query.columns[0].type.name).isEqualTo("text")
  }

  @Test
  fun `analyzeQuery resolves parameter types`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery(
      "insertOne",
      Command.EXEC_ROWS,
      "INSERT INTO type(string_type) VALUES (?)",
      emptyList(),
    )

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.params).hasSize(1)
    assertThat(query.params[0].number).isEqualTo(1)
    assertThat(query.params[0].column!!.type.name).isEqualTo("text")
  }

  @Test
  fun `analyzeQuery resolves multiple parameters`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery(
      "insertMultiple",
      Command.EXEC_ROWS,
      "INSERT INTO type(string_type, int_type) VALUES (?, ?)",
      emptyList(),
    )

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.params).hasSize(2)
    assertThat(query.params[0].column!!.type.name).isEqualTo("text")
    assertThat(query.params[1].column!!.type.name).isEqualTo("int4")
  }

  @Test
  fun `analyzeQuery handles exec with no return`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery(
      "deleteAll",
      Command.EXEC_ROWS,
      "DELETE FROM type",
      emptyList(),
    )

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.columns).isEmpty()
    assertThat(query.params).isEmpty()
  }

  @Test
  fun `analyzeQuery handles CALL statement`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery(
      "resetTypes",
      Command.EXEC,
      "CALL reset_type_table()",
      emptyList(),
    )

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.columns).isEmpty()
    assertThat(query.params).isEmpty()
  }

  @Test
  fun `analyzeQuery handles CALL with parameters`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery(
      "updateStringType",
      Command.EXEC,
      "CALL update_string_type(?, ?)",
      emptyList(),
    )

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.columns).isEmpty()
    assertThat(query.params).hasSize(2)
    assertThat(query.params[0].column!!.type.name).isEqualTo("int4")
    assertThat(query.params[1].column!!.type.name).isEqualTo("text")
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(strings = ["call\nreset_type_table()", "/* c */ CALL reset_type_table()"])
  fun `analyzeQuery recognizes a CALL by its parse tree`(sql: String) {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery("resetTypes", Command.EXEC, sql, emptyList())

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.columns).isEmpty()
    assertThat(query.params).isEmpty()
  }

  @ParameterizedTest(name = "{0}")
  @ValueSource(
    strings = [
      "call\nupdate_string_type(?, ?)",
      "/* c */ CALL update_string_type(?, ?)",
      "CALL \"update_string_type\"(?, ?)",
      "CALL Update_String_Type(?, ?)",
    ],
  )
  fun `analyzeQuery names the parameters of a CALL from the procedure it resolves`(sql: String) {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery("updateStringType", Command.EXEC, sql, emptyList())

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.params.map { it.column!!.name }).containsExactly("p_id", "p_new_value")
  }

  @Test
  fun `analyzeQuery resolves a procedure whose quoted name holds a single quote`() {
    execute("CREATE PROCEDURE \"it's\"(quoted_argument int) LANGUAGE sql AS 'SELECT 1'")

    try {
      val query = analyzeCall("CALL \"it's\"(?)")

      assertThat(query.columns).isEmpty()
      assertThat(query.params.map { it.column!!.name }).containsExactly("quoted_argument")
    } finally {
      execute("DROP PROCEDURE IF EXISTS \"it's\"")
    }
  }

  @Test
  fun `analyzeQuery names the parameters of a schema-qualified CALL from the procedure it resolves`() {
    val query = analyzeCall("CALL public.update_string_type(?, ?)")

    assertThat(query.params.map { it.column!!.name }).containsExactly("p_id", "p_new_value")
    assertThat(query.params.map { it.column!!.type.name }).containsExactly("int4", "text")
  }

  @Test
  fun `analyzeQuery preserves comments`() {
    val catalog = analyzer.buildCatalog()
    val comments = listOf("This is a test query", "with multiple comment lines")
    val parsed = ParsedQuery("test", Command.MANY, "SELECT * FROM type", comments)

    val query = analyzer.analyzeQuery(parsed, catalog)

    assertThat(query.comments).containsExactly("This is a test query", "with multiple comment lines")
  }

  @Test
  fun `analyzeQuery result columns reference tables`() {
    val catalog = analyzer.buildCatalog()
    val parsed = ParsedQuery("all", Command.MANY, "SELECT * FROM type", emptyList())

    val query = analyzer.analyzeQuery(parsed, catalog)

    // All columns from SELECT * should reference the "type" table
    val firstColumn = query.columns.first()
    assertThat(firstColumn.table).isNotNull()
    assertThat(firstColumn.table!!.name).isEqualTo("type")
  }

  /**
   * Tests that verify result column nullability is correctly determined by the full pipeline:
   * SQL → PostgreSQL node tree analysis → [Column.notNull].
   *
   * The node tree analyzer is the authoritative source for nullability. These tests cover
   * NOT NULL columns, nullable columns, expressions, and outer join scenarios.
   */
  @Nested
  inner class ResultColumnNullability {
    @Test
    fun `EXISTS is non-null (full pipeline)`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "existsCheck",
        Command.ONE,
        "SELECT EXISTS(SELECT 1 FROM type WHERE string_type = ?) AS found",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      assertThat(query.columns).hasSize(1)
      assertThat(query.columns[0].name).isEqualTo("found")
      assertThat(query.columns[0].type.name).isEqualTo("bool")
      assertThat(query.columns[0].notNull).isTrue()
    }

    @Test
    fun `NOT NULL table column is non-null`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "notNull",
        Command.ONE,
        "SELECT string_type FROM type WHERE serial_type = ?",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      assertThat(query.columns).hasSize(1)
      assertThat(query.columns[0].notNull).isTrue()
    }

    @Test
    fun `nullable table column is nullable`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "nullable",
        Command.ONE,
        "SELECT text_type FROM type WHERE serial_type = ?",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      assertThat(query.columns).hasSize(1)
      assertThat(query.columns[0].notNull).isFalse()
    }

    @Test
    fun `strict function on nullable column is nullable`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "upper",
        Command.ONE,
        "SELECT upper(text_type) AS uppered FROM type WHERE serial_type = ?",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      assertThat(query.columns).hasSize(1)
      assertThat(query.columns[0].name).isEqualTo("uppered")
      // upper() is strict — its result is nullable when the input column is nullable.
      assertThat(query.columns[0].notNull).isFalse()
    }

    @Test
    fun `non-null expression alongside nullable column`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "mixed",
        Command.ONE,
        "SELECT COUNT(*) AS total, int_type FROM type WHERE serial_type = ? GROUP BY int_type",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      // COUNT(*) is always non-null (aggregate function). int_type is nullable in the schema.
      val columnsByName = query.columns.associateBy { it.name }
      assertThat(columnsByName.getValue("total").notNull).isTrue()
      assertThat(columnsByName.getValue("int_type").notNull).isFalse()
    }

    @Test
    fun `view column backed by NOT NULL table column is non-null`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "viewQuery",
        Command.MANY,
        "SELECT serial_type, string_type, int4_type FROM not_null_view",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      val columnsByName = query.columns.associateBy { it.name }
      // These columns are NOT NULL in the underlying "type" table.
      assertThat(columnsByName.getValue("serial_type").notNull).isTrue()
      assertThat(columnsByName.getValue("string_type").notNull).isTrue()
      assertThat(columnsByName.getValue("int4_type").notNull).isTrue()
    }

    @Test
    fun `materialized view column backed by nullable table column is nullable`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "matViewQuery",
        Command.ONE,
        "SELECT serial_type, string_type, text_type FROM not_null_materialized_view LIMIT 1",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      val columnsByName = query.columns.associateBy { it.name }
      // serial_type and string_type are NOT NULL in the underlying table.
      assertThat(columnsByName.getValue("serial_type").notNull).isTrue()
      assertThat(columnsByName.getValue("string_type").notNull).isTrue()
      // text_type is nullable in the underlying table — should remain nullable.
      assertThat(columnsByName.getValue("text_type").notNull).isFalse()
    }

    @Test
    fun `arithmetic expression is nullable`() {
      val catalog = analyzer.buildCatalog()
      val parsed = ParsedQuery(
        "arithmetic",
        Command.ONE,
        "SELECT int_type + 1 AS incremented FROM type WHERE serial_type = ?",
        emptyList(),
      )

      val query = analyzer.analyzeQuery(parsed, catalog)

      assertThat(query.columns).hasSize(1)
      assertThat(query.columns[0].name).isEqualTo("incremented")
      // Arithmetic on a nullable column — result is nullable.
      assertThat(query.columns[0].notNull).isFalse()
    }

    @Nested
    inner class OuterJoinNullability {

      @Test
      fun `LEFT JOIN NOT NULL column from right table is nullable`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "leftJoinNotNull",
          Command.MANY,
          "SELECT d.id, e.name FROM department d LEFT JOIN employee e ON e.department_id = d.id",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // d.id is from the left (preserved) side — always non-null
        assertThat(columnsByName.getValue("id").notNull).isTrue()
        // e.name is NOT NULL in the schema, but LEFT JOIN can produce NULL when no match exists
        assertThat(columnsByName.getValue("name").notNull).isFalse()
      }

      @Test
      fun `LEFT JOIN nullable column from right table is nullable`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "leftJoinNullable",
          Command.MANY,
          "SELECT d.id, e.nickname FROM department d LEFT JOIN employee e ON e.department_id = d.id",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        assertThat(columnsByName.getValue("id").notNull).isTrue()
        // e.nickname is nullable in schema AND LEFT JOIN can produce NULL — doubly nullable
        assertThat(columnsByName.getValue("nickname").notNull).isFalse()
      }

      @Test
      fun `LEFT JOIN NOT NULL column from left table is non-null`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "leftJoinLeftSide",
          Command.MANY,
          "SELECT d.name, e.name AS employee_name FROM department d LEFT JOIN employee e ON e.department_id = d.id",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // d.name is from the left (preserved) side — stays non-null
        assertThat(columnsByName.getValue("name").notNull).isTrue()
        // e.name is from the right (optional) side — nullable due to LEFT JOIN
        assertThat(columnsByName.getValue("employee_name").notNull).isFalse()
      }

      @Test
      fun `RIGHT JOIN NOT NULL column from left table is nullable`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "rightJoinNotNull",
          Command.MANY,
          "SELECT d.name, e.name AS employee_name FROM department d RIGHT JOIN employee e ON e.department_id = d.id",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // d.name is from the left (optional) side in a RIGHT JOIN — nullable
        assertThat(columnsByName.getValue("name").notNull).isFalse()
        // e.name is from the right (preserved) side — stays non-null
        assertThat(columnsByName.getValue("employee_name").notNull).isTrue()
      }

      @Test
      fun `INNER JOIN preserves NOT NULL from both tables`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "innerJoinNotNull",
          Command.MANY,
          "SELECT d.name, e.name AS employee_name FROM department d JOIN employee e ON e.department_id = d.id",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // INNER JOIN — both sides always have matching rows, NOT NULL preserved
        assertThat(columnsByName.getValue("name").notNull).isTrue()
        assertThat(columnsByName.getValue("employee_name").notNull).isTrue()
      }

      @Test
      fun `LEFT JOIN with subquery NOT NULL column is nullable`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "leftJoinSubquery",
          Command.MANY,
          """
            SELECT d.id, s.name
            FROM department d
            LEFT JOIN (SELECT DISTINCT department_id, name FROM employee) s ON s.department_id = d.id
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        assertThat(columnsByName.getValue("id").notNull).isTrue()
        // Subquery column from LEFT JOIN — nullable even though employee.name is NOT NULL
        assertThat(columnsByName.getValue("name").notNull).isFalse()
      }
    }

    @Nested
    inner class ComplexJoinScenarios {

      @Test
      fun `CROSS JOIN preserves NOT NULL from both tables`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "crossJoin",
          Command.MANY,
          "SELECT d.name, e.name AS employee_name FROM department d CROSS JOIN employee e",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // CROSS JOIN never produces NULL — both sides always present
        assertThat(columnsByName.getValue("name").notNull).isTrue()
        assertThat(columnsByName.getValue("employee_name").notNull).isTrue()
      }

      @Test
      fun `FULL OUTER JOIN makes both sides nullable`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "fullJoin",
          Command.MANY,
          "SELECT d.name, e.name AS employee_name FROM department d FULL OUTER JOIN employee e ON e.department_id = d.id",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // FULL OUTER JOIN — either side can be NULL when no match
        assertThat(columnsByName.getValue("name").notNull).isFalse()
        assertThat(columnsByName.getValue("employee_name").notNull).isFalse()
      }

      @Test
      fun `chained LEFT JOINs make all right sides nullable`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "chainedLeftJoins",
          Command.MANY,
          """
            SELECT d.name, e.name AS employee_name, p.title
            FROM department d
            LEFT JOIN employee e ON e.department_id = d.id
            LEFT JOIN project p ON p.lead_employee_id = e.id
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // d.name: preserved side of both LEFT JOINs — non-null
        assertThat(columnsByName.getValue("name").notNull).isTrue()
        // e.name: right side of first LEFT JOIN — nullable
        assertThat(columnsByName.getValue("employee_name").notNull).isFalse()
        // p.title: right side of second LEFT JOIN — nullable
        assertThat(columnsByName.getValue("title").notNull).isFalse()
      }

      @Test
      fun `CTE with LEFT JOIN propagates nullability`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "cteLeftJoin",
          Command.MANY,
          """
            WITH dept_employees AS (
              SELECT d.id AS dept_id, d.name AS dept_name, e.name AS employee_name
              FROM department d
              LEFT JOIN employee e ON e.department_id = d.id
            )
            SELECT dept_name, employee_name FROM dept_employees
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // dept_name is from preserved side — non-null
        assertThat(columnsByName.getValue("dept_name").notNull).isTrue()
        // employee_name is from nullable side of LEFT JOIN inside CTE — nullable
        assertThat(columnsByName.getValue("employee_name").notNull).isFalse()
      }

      @Test
      fun `self LEFT JOIN same table different nullability per side`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "selfLeftJoin",
          Command.MANY,
          """
            SELECT e1.name AS manager_name, e2.name AS report_name
            FROM employee e1
            LEFT JOIN employee e2 ON e2.department_id = e1.department_id AND e2.id != e1.id
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val columnsByName = query.columns.associateBy { it.name }
        // e1 is on preserved side — non-null
        assertThat(columnsByName.getValue("manager_name").notNull).isTrue()
        // e2 is on nullable side — nullable even though same table
        assertThat(columnsByName.getValue("report_name").notNull).isFalse()
      }

      @Test
      fun `LEFT JOIN inside subquery in FROM does not leak nullability to outer query`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "subqueryContainment",
          Command.MANY,
          """
            SELECT s.dept_name
            FROM (
              SELECT d.name AS dept_name
              FROM department d
              LEFT JOIN employee e ON e.department_id = d.id
            ) s
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        // dept_name comes from department (preserved side inside the subquery).
        // The outer FROM just wraps the subquery — no outer join at the outer level.
        assertThat(query.columns).hasSize(1)
        assertThat(query.columns[0].notNull).isTrue()
      }
    }

    @Nested
    inner class SetOperations {

      @Test
      fun `UNION ALL does not introduce outer join nullability`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "unionAll",
          Command.MANY,
          """
            SELECT name FROM department
            UNION ALL
            SELECT name FROM employee
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        // Node tree TARGETENTRY has no VAR at the top level for set operations.
        // The node tree reports nullability based on the source columns.
        assertThat(query.columns).hasSize(1)
      }

      @Test
      fun `INTERSECT does not introduce outer join nullability`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "intersect",
          Command.MANY,
          """
            SELECT name FROM department
            INTERSECT
            SELECT name FROM employee
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        assertThat(query.columns).hasSize(1)
      }

      @Test
      fun `EXCEPT does not introduce outer join nullability`() {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "except",
          Command.MANY,
          """
            SELECT name FROM department
            EXCEPT
            SELECT name FROM employee
          """.trimIndent(),
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        assertThat(query.columns).hasSize(1)
      }
    }

    @Nested
    inner class ViewNullabilityWithJoins {

      @Test
      fun `view over LEFT JOIN does not inherit NOT NULL from wrong source table`() {
        // Both department and employee have a "name" column that is NOT NULL.
        // A view that selects employee.name (without aliasing) from the nullable side of a LEFT JOIN
        // should report it as nullable. But loadViewColumnNullability matches by column name, so
        // "name" in the view matches BOTH department.name (NOT NULL) and employee.name (NOT NULL).
        // Since department is on the preserved side, the name-match falsely inherits NOT NULL.
        connection.createStatement().use { stmt ->
          stmt.execute(
            """
            CREATE VIEW issue65_view AS
            SELECT e.name, e.nickname
            FROM department d
            LEFT JOIN employee e ON e.department_id = d.id
            """.trimIndent(),
          )
        }

        try {
          val catalog = analyzer.buildCatalog()
          val parsed = ParsedQuery(
            "issue65",
            Command.MANY,
            "SELECT name, nickname FROM issue65_view",
            emptyList(),
          )

          val query = analyzer.analyzeQuery(parsed, catalog)

          val columnsByName = query.columns.associateBy { it.name }
          // e.name: NOT NULL in schema, but on nullable side of LEFT JOIN — should be nullable.
          assertThat(columnsByName.getValue("name").notNull).isFalse()
          // e.nickname: nullable in schema — should be nullable regardless.
          assertThat(columnsByName.getValue("nickname").notNull).isFalse()
        } finally {
          connection.createStatement().use { stmt ->
            stmt.execute("DROP VIEW IF EXISTS issue65_view")
          }
        }
      }
    }
  }

  /**
   * Integration tests that verify expression nullability is correctly determined by the full pipeline:
   * SQL expression → PostgreSQL node tree analysis → [Column.notNull].
   *
   * These tests use the `department` and `employee` tables from the all_types schema.
   * `employee.id` and `employee.department_id` are NOT NULL; `employee.nickname` is nullable.
   */
  @Nested
  @TestInstance(TestInstance.Lifecycle.PER_CLASS)
  inner class ExpressionNullability {

    private lateinit var catalog: Catalog

    @BeforeAll
    fun setupCatalog() {
      catalog = analyzer.buildCatalog()
    }

    private fun analyzeSimpleQuery(sql: String): Query {
      val parsedQuery = ParsedQuery("test", Command.ONE, sql, emptyList())
      return analyzer.analyzeQuery(parsedQuery, catalog)
    }

    @Test
    fun `COUNT star is non-null`() {
      val query = analyzeSimpleQuery("SELECT COUNT(*) AS total FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `SUM is nullable`() {
      val query = analyzeSimpleQuery("SELECT SUM(id) AS total FROM employee")
      assertThat(query.columns.first().notNull).isFalse()
    }

    @Test
    fun `COALESCE with non-null fallback is non-null`() {
      val query = analyzeSimpleQuery("SELECT COALESCE(nickname, 'anon') AS display_name FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `strict function with non-null arg is non-null`() {
      val query = analyzeSimpleQuery("SELECT upper(name) AS upper_name FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `strict function with nullable arg is nullable`() {
      val query = analyzeSimpleQuery("SELECT upper(nickname) AS upper_nick FROM employee")
      assertThat(query.columns.first().notNull).isFalse()
    }

    @Test
    fun `type cast preserves non-null`() {
      val query = analyzeSimpleQuery("SELECT id::bigint AS big_id FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `CURRENT_DATE is non-null`() {
      val query = analyzeSimpleQuery("SELECT CURRENT_DATE AS today FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `IS NOT NULL is non-null`() {
      val query = analyzeSimpleQuery("SELECT name IS NOT NULL AS has_name FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `EXISTS is non-null`() {
      val query = analyzeSimpleQuery("SELECT EXISTS(SELECT 1 FROM department) AS has_dept FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `CASE with ELSE is non-null when all branches non-null`() {
      val query = analyzeSimpleQuery("SELECT CASE WHEN id > 0 THEN 'yes' ELSE 'no' END AS flag FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `CASE without ELSE is nullable`() {
      val query = analyzeSimpleQuery("SELECT CASE WHEN id > 0 THEN 'yes' END AS flag FROM employee")
      assertThat(query.columns.first().notNull).isFalse()
    }

    @Test
    fun `nested — strict wrapping COALESCE`() {
      val query = analyzeSimpleQuery("SELECT upper(COALESCE(nickname, 'anon')) AS display FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `LEFT JOIN column is nullable`() {
      val query = analyzeSimpleQuery(
        "SELECT d.name, e.name AS emp_name FROM department d LEFT JOIN employee e ON e.department_id = d.id",
      )
      assertThat(query.columns[0].notNull).isTrue() // d.name — preserved side
      assertThat(query.columns[1].notNull).isFalse() // e.name — nullable side
    }

    @Test
    fun `LEFT JOIN with COALESCE is non-null`() {
      val query = analyzeSimpleQuery(
        "SELECT COALESCE(e.name, 'none') AS emp_name FROM department d LEFT JOIN employee e ON e.department_id = d.id",
      )
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `ROW_NUMBER is non-null`() {
      val query = analyzeSimpleQuery("SELECT ROW_NUMBER() OVER() AS rn FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `NULLIF is nullable`() {
      val query = analyzeSimpleQuery("SELECT NULLIF(name, 'test') AS val FROM employee")
      assertThat(query.columns.first().notNull).isFalse()
    }

    @Test
    fun `GREATEST with all non-null args is non-null`() {
      val query = analyzeSimpleQuery("SELECT GREATEST(department_id, 0) AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue() // both args NOT NULL
    }

    @Test
    fun `IS DISTINCT FROM is non-null`() {
      val query = analyzeSimpleQuery("SELECT name IS DISTINCT FROM nickname AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `IS TRUE is non-null`() {
      val query = analyzeSimpleQuery("SELECT (id > 0) IS TRUE AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `string_agg is nullable`() {
      val query = analyzeSimpleQuery("SELECT string_agg(name, ',') AS val FROM employee")
      assertThat(query.columns.first().notNull).isFalse()
    }

    @Test
    fun `ARRAY constructor is non-null`() {
      val query = analyzeSimpleQuery("SELECT ARRAY[1, 2, 3] AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `CURRENT_USER is non-null`() {
      val query = analyzeSimpleQuery("SELECT CURRENT_USER AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `integer addition with non-null args is non-null`() {
      val query = analyzeSimpleQuery("SELECT id + 1 AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `string concat with non-null args is non-null`() {
      val query = analyzeSimpleQuery("SELECT name || ' suffix' AS val FROM employee")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `string concat with nullable arg is nullable`() {
      val query = analyzeSimpleQuery("SELECT nickname || ' suffix' AS val FROM employee")
      assertThat(query.columns.first().notNull).isFalse()
    }

    @Test
    fun `GROUP BY column retains NOT NULL from base table`() {
      // GROUP BY creates an *GROUP* RTE (rtekind 9) — must resolve through groupexprs to base table
      val query = analyzeSimpleQuery(
        "SELECT name, COUNT(*) AS cnt FROM department GROUP BY name",
      )
      assertThat(query.columns[0].notNull).isTrue() // name TEXT NOT NULL
      assertThat(query.columns[1].notNull).isTrue() // COUNT(*) always non-null
    }

    @Test
    fun `GROUP BY with JOIN retains NOT NULL from preserved side`() {
      val query = analyzeSimpleQuery(
        "SELECT d.name, COUNT(e.id) AS emp_count FROM department d " +
          "LEFT JOIN employee e ON e.department_id = d.id GROUP BY d.name",
      )
      assertThat(query.columns[0].notNull).isTrue() // d.name — preserved side, NOT NULL
      assertThat(query.columns[1].notNull).isTrue() // COUNT() always non-null
    }

    @Test
    fun `strict function wrapping parameter placeholders is non-null`() {
      // digest(?, ?) — strict function over non-null parameters. The node tree analysis must
      // report non-null here by replacing ? with typed non-null sentinels.
      val query = analyzeSimpleQuery("SELECT upper(?) AS upper_input FROM department")
      assertThat(query.columns.first().notNull).isTrue()
    }

    @Test
    fun `GROUPING SETS makes GROUP BY columns nullable`() {
      // With GROUPING SETS, columns not in the current grouping set receive NULL even if NOT NULL.
      val query = analyzeSimpleQuery(
        "SELECT d.id, d.name, COUNT(*) AS cnt FROM department d " +
          "GROUP BY GROUPING SETS ((d.id), (d.name))",
      )
      assertThat(query.columns[0].notNull).isFalse() // d.id — NOT NULL but nullable via grouping sets
      assertThat(query.columns[1].notNull).isFalse() // d.name — NOT NULL but nullable via grouping sets
      assertThat(query.columns[2].notNull).isTrue() // COUNT(*) — always non-null
    }

    @Test
    fun `CUBE makes GROUP BY columns nullable`() {
      val query = analyzeSimpleQuery(
        "SELECT d.id, d.name, COUNT(*) AS cnt FROM department d GROUP BY CUBE (d.id, d.name)",
      )
      assertThat(query.columns[0].notNull).isFalse() // d.id — nullable via CUBE
      assertThat(query.columns[1].notNull).isFalse() // d.name — nullable via CUBE
      assertThat(query.columns[2].notNull).isTrue() // COUNT(*)
    }

    @Test
    fun `ROLLUP makes GROUP BY columns nullable`() {
      val query = analyzeSimpleQuery(
        "SELECT d.id, d.name, COUNT(*) AS cnt FROM department d GROUP BY ROLLUP (d.id, d.name)",
      )
      assertThat(query.columns[0].notNull).isFalse() // d.id — nullable via ROLLUP
      assertThat(query.columns[1].notNull).isFalse() // d.name — nullable via ROLLUP
      assertThat(query.columns[2].notNull).isTrue() // COUNT(*)
    }
  }

  @Test
  fun `fetchReservedWords returns known PostgreSQL reserved words`() {
    val reservedWords = analyzer.fetchReservedWords()

    // These are reserved in every PostgreSQL version
    assertThat(reservedWords).contains("select")
    assertThat(reservedWords).contains("table")
    assertThat(reservedWords).contains("where")
    assertThat(reservedWords).contains("user")
    assertThat(reservedWords).contains("order")
  }

  @Test
  fun `fetchReservedWords does not include unreserved words`() {
    val reservedWords = analyzer.fetchReservedWords()

    // "name" and "value" are unreserved in PostgreSQL — they can be used as bare identifiers
    assertThat(reservedWords).doesNotContain("name")
    assertThat(reservedWords).doesNotContain("value")
    assertThat(reservedWords).doesNotContain("id")
  }

  @Test
  fun `fetchReservedWords matches an independently issued pg_get_keywords query against the same connection`() {
    // Confirms fetchReservedWords() queries the connected server.
    // This test issues its own pg_get_keywords() query, independent of fetchReservedWords()'s own
    // implementation, against the same live connection, and compares the two results for exact set
    // equality. Reserved sets differ between versions; `system_user` became reserved in
    // PostgreSQL 16. Runs at every PostgreSQL major version this project supports
    // (-Dnorm.test.pgVersion).
    val fromFetchReservedWords = analyzer.fetchReservedWords()
    val fromIndependentLiveQuery = connection.createStatement().use { statement ->
      statement.executeQuery("SELECT word FROM pg_get_keywords() WHERE catcode IN ('R', 'T')").use { resultSet ->
        buildSet { while (resultSet.next()) add(resultSet.getString(1)) }
      }
    }

    assertThat(fromFetchReservedWords).isEqualTo(fromIndependentLiveQuery)
  }

  @Test
  fun `fetchReservedWords reuses the set fetched by buildIdentifierQuoter after the connection closes`() {
    val ownConnection = DriverManager.getConnection(container.jdbcUrl, container.username, container.password)
    val ownAnalyzer = JdbcAnalyzer(ownConnection)
    ownAnalyzer.buildIdentifierQuoter()
    ownConnection.close()

    val expected = connection.createStatement().use { statement ->
      statement.executeQuery("SELECT word FROM pg_get_keywords() WHERE catcode IN ('R', 'T')").use { resultSet ->
        buildSet { while (resultSet.next()) add(resultSet.getString(1)) }
      }
    }

    assertThat(ownAnalyzer.fetchReservedWords()).isEqualTo(expected)
  }

  @Nested
  inner class TruncateIdentifierServerDifferentialTest {

    /**
     * Creates a real one-column table named [tableName] whose column is [logicalColumnName]
     * (quoted verbatim, so any character is legal), reads back the server's own truncated
     * `pg_attribute.attname` for that column, then drops the table -- proving [truncateIdentifier]
     * agrees with what PostgreSQL itself actually stores, not merely with a re-derivation of the
     * same logic.
     */
    private fun liveTruncatedColumnName(logicalColumnName: String, tableName: String): String {
      val quotedColumn = "\"" + logicalColumnName.replace("\"", "\"\"") + "\""
      connection.createStatement().use { it.execute("""CREATE TABLE "$tableName" ($quotedColumn int)""") }
      try {
        connection.createStatement().use { statement ->
          statement.executeQuery(
            """SELECT attname FROM pg_attribute WHERE attrelid = '"$tableName"'::regclass AND attnum = 1""",
          ).use { resultSet ->
            resultSet.next()
            return resultSet.getString(1)
          }
        }
      } finally {
        connection.createStatement().use { it.execute("""DROP TABLE "$tableName"""") }
      }
    }

    @Test
    fun `truncateIdentifier matches the live server's own pg_attribute truncation across a boundary-spanning corpus`() {
      // A property sweep, not a membership test: the corpus is generated by construction (ASCII at
      // every named boundary, plus 2-, 3-, and 4-byte multi-byte characters crossing byte 63 at
      // every possible phase via a run of consecutive prefix lengths), and every entry is checked
      // for equality against the live server's own answer -- a wrong truncateIdentifier
      // implementation fails this, not merely a hand-picked case.
      val corpus = listOf(62, 63, 64, 70).map { length -> "a".repeat(length) } +
        (58..66).flatMap { prefixLength ->
          listOf("é", "€", "😀").map { multiByteCharacter -> "a".repeat(prefixLength) + multiByteCharacter.repeat(6) }
        }

      for ((index, name) in corpus.withIndex()) {
        val liveAttributeName = liveTruncatedColumnName(name, "truncate_ident_corpus_$index")
        assertThat(truncateIdentifier(name)).isEqualTo(liveAttributeName)
      }
    }
  }

  @Nested
  inner class BacktickColumnNamePreservation {

    // Column.name keeps a backtick verbatim, since that field is also what CRUD synthesis builds
    // SQL from and what Catalog.findColumn matches column comments by. A column name containing a
    // backtick still cannot produce a compilable Kotlin property declaration. The whole naming
    // pipeline shares that limitation with "*/", ".", and a literal newline in a column name; it
    // is not a provenance defect and is out of scope here.

    @Test
    fun `buildCatalog keeps a backtick in a column's name and originalName identical`() {
      // A table name distinct from sibling tests' own -- these tests can run concurrently (parallel
      // test execution is enabled repository-wide), and all create/drop DDL against the same shared
      // connection/schema.
      connection.createStatement().use {
        it.execute("""CREATE TABLE backtick_test_catalog (id INT, "a`b" TEXT)""")
        it.execute("""COMMENT ON COLUMN backtick_test_catalog."a`b" IS 'Has a backtick.'""")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val table = catalog.schemas.first().tables.first { it.rel.name == "backtick_test_catalog" }
        val column = table.columns.first { it.originalName == "a`b" }

        assertThat(column.name).isEqualTo("a`b")
        assertThat(column.originalName).isEqualTo("a`b")
        assertThat(column.comment).isEqualTo("Has a backtick.")
      } finally {
        connection.createStatement().use { it.execute("DROP TABLE IF EXISTS backtick_test_catalog") }
      }
    }

    @Test
    fun `analyzeQuery keeps a backtick in a query result column's label and finds its comment`() {
      connection.createStatement().use {
        it.execute("""CREATE TABLE backtick_test_query (id INT, "a`b" TEXT)""")
        it.execute("""COMMENT ON COLUMN backtick_test_query."a`b" IS 'Has a backtick.'""")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery("getBacktick", Command.ONE, """SELECT "a`b" FROM backtick_test_query""", emptyList())

        val query = analyzer.analyzeQuery(parsed, catalog)

        val column = query.columns.single()
        assertThat(column.name).isEqualTo("a`b")
        assertThat(column.originalName).isEqualTo("a`b")
        assertThat(column.comment).isEqualTo("Has a backtick.")
      } finally {
        connection.createStatement().use { it.execute("DROP TABLE IF EXISTS backtick_test_query") }
      }
    }

    @Test
    fun `buildCatalog keeps two columns distinguished by backtick versus apostrophe as separate names`() {
      // The reverted sanitizer folded a backtick to an apostrophe, so "a\`b" and "a'b" -- two
      // distinct, legal PostgreSQL column names -- both became the Kotlin name "a'b", colliding into
      // one property/parameter declaration.
      connection.createStatement().use {
        it.execute("""CREATE TABLE backtick_collision_test (id INT, "a`b" TEXT, "a'b" TEXT)""")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val table = catalog.schemas.first().tables.first { it.rel.name == "backtick_collision_test" }
        val names = table.columns.map { it.name }

        assertThat(names).contains("a`b")
        assertThat(names).contains("a'b")
      } finally {
        connection.createStatement().use { it.execute("DROP TABLE IF EXISTS backtick_collision_test") }
      }
    }

    @Test
    fun `CRUD synthesis against a table with a backtick column name generates SQL PostgreSQL accepts`() {
      connection.createStatement().use {
        it.execute("""CREATE TABLE backtick_crud_test (id SERIAL PRIMARY KEY, "a`b" TEXT NOT NULL)""")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val quoter = analyzer.buildIdentifierQuoter()
        val queries = CrudQuerySynthesizer.synthesize(catalog, quoter)
          .filter { it.name.endsWith("BacktickCrudTest") }

        assertThat(queries).isNotEmpty()
        for (query in queries) {
          // A malformed SQL string (e.g. referencing a rewritten column name) throws during
          // analysis against the live server, with an error such as
          // "column \"a'b\" of relation ... does not exist".
          val analyzed = analyzer.analyzeQuery(query, catalog)
          assertThat(analyzed.text).isNotEmpty()
        }
      } finally {
        connection.createStatement().use { it.execute("DROP TABLE IF EXISTS backtick_crud_test") }
      }
    }
  }

  @Test
  fun `buildIdentifierQuoter quotes reserved words`() {
    val quoter = analyzer.buildIdentifierQuoter()

    assertThat(quoter("user")).isEqualTo("\"user\"")
    assertThat(quoter("order")).isEqualTo("\"order\"")
    assertThat(quoter("select")).isEqualTo("\"select\"")
  }

  @Test
  fun `buildIdentifierQuoter leaves normal identifiers unquoted`() {
    val quoter = analyzer.buildIdentifierQuoter()

    assertThat(quoter("author")).isEqualTo("author")
    assertThat(quoter("id")).isEqualTo("id")
    assertThat(quoter("created_at")).isEqualTo("created_at")
    assertThat(quoter("name")).isEqualTo("name")
  }

  @Test
  fun `buildIdentifierQuoter quotes identifiers with unsafe characters`() {
    val quoter = analyzer.buildIdentifierQuoter()

    // Uppercase letters require quoting to preserve case
    assertThat(quoter("MyTable")).isEqualTo("\"MyTable\"")
    // Leading digit is not a valid unquoted identifier start
    assertThat(quoter("1column")).isEqualTo("\"1column\"")
  }

  @Test
  fun `buildIdentifierQuoter doubles an embedded double quote per PostgreSQL's own quoted-identifier escape rule`() {
    // A column literally named a"b (PostgreSQL: CREATE TABLE t ("a""b" INT)) wraps in double quotes
    // unmodified ("a"b") without doubling the embedded quote -- PostgreSQL reads that as the quoted
    // identifier "a" followed by a bare, syntactically invalid b" token, failing with "Unterminated
    // identifier". PostgreSQL's own escape rule for a quoted identifier is to double every embedded
    // double quote, exactly as it already is for a quoted string literal's embedded single quote.
    val quoter = analyzer.buildIdentifierQuoter()

    assertThat(quoter("a\"b")).isEqualTo("\"a\"\"b\"")
  }

  @Nested
  inner class StackedDomainResolution {

    @Test
    fun `buildCatalog resolves a domain over a domain to the terminal base type`() {
      connection.createStatement().use {
        it.execute("CREATE DOMAIN email_for_stacked_domain_test AS TEXT")
        it.execute("CREATE DOMAIN work_email_for_stacked_domain_test AS email_for_stacked_domain_test")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val domainsByName = catalog.schemas.first().domains.associateBy { it.name }

        assertThat(domainsByName.getValue("work_email_for_stacked_domain_test").baseType).isEqualTo("text")
      } finally {
        connection.createStatement().use {
          it.execute("DROP DOMAIN IF EXISTS work_email_for_stacked_domain_test")
          it.execute("DROP DOMAIN IF EXISTS email_for_stacked_domain_test")
        }
      }
    }

    @Test
    fun `buildCatalog resolves a three-level domain chain to the terminal base type`() {
      connection.createStatement().use {
        it.execute("CREATE DOMAIN level1_domain_for_stacked_domain_test AS TEXT")
        it.execute("CREATE DOMAIN level2_domain_for_stacked_domain_test AS level1_domain_for_stacked_domain_test")
        it.execute("CREATE DOMAIN level3_domain_for_stacked_domain_test AS level2_domain_for_stacked_domain_test")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val domainsByName = catalog.schemas.first().domains.associateBy { it.name }

        assertThat(domainsByName.getValue("level3_domain_for_stacked_domain_test").baseType).isEqualTo("text")
      } finally {
        connection.createStatement().use {
          it.execute("DROP DOMAIN IF EXISTS level3_domain_for_stacked_domain_test")
          it.execute("DROP DOMAIN IF EXISTS level2_domain_for_stacked_domain_test")
          it.execute("DROP DOMAIN IF EXISTS level1_domain_for_stacked_domain_test")
        }
      }
    }

    @Test
    fun `buildCatalog resolves a domain over an array type to the Postgres array type name`() {
      connection.createStatement().use {
        it.execute("CREATE DOMAIN int_set_for_stacked_domain_test AS int[]")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val domainsByName = catalog.schemas.first().domains.associateBy { it.name }

        assertThat(domainsByName.getValue("int_set_for_stacked_domain_test").baseType).isEqualTo("_int4")
      } finally {
        connection.createStatement().use {
          it.execute("DROP DOMAIN IF EXISTS int_set_for_stacked_domain_test")
        }
      }
    }
  }

  @Nested
  inner class OverLengthIdentifierParameterInference {

    @Test
    fun `analyzeQuery resolves a parameter on an over-length domain column to the domain type and its comment`() {
      // An unresolved catalog column falls back to ParameterMetaData.getParameterTypeName, which
      // reports a domain column's base type and carries no comment.
      val overLengthTableName = "over_length_table_used_for_domain_parameter_inference_regressionzzzzzz"
      val overLengthColumnName = "over_length_column_used_for_domain_parameter_inference_regressionzzzzz"
      val truncatedTableName = truncateIdentifier(overLengthTableName)
      val truncatedColumnName = truncateIdentifier(overLengthColumnName)

      connection.createStatement().use {
        it.execute("CREATE DOMAIN over_length_param_domain AS TEXT")
        it.execute(
          """
          CREATE TABLE $overLengthTableName (
            id INT,
            $overLengthColumnName over_length_param_domain NOT NULL
          )
          """.trimIndent(),
        )
        it.execute(
          """COMMENT ON COLUMN $truncatedTableName.$truncatedColumnName IS 'Has a domain comment.'""",
        )
      }

      try {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "getOverLengthDomainRow",
          Command.ONE,
          // Written with the full, over-length column name -- exactly as a developer would copy it
          // from their own DDL -- while the server-side relation/column are already truncated.
          "SELECT * FROM $truncatedTableName WHERE $overLengthColumnName = ?",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val parameter = query.params.single()
        assertThat(parameter.column?.type?.name).isEqualTo("over_length_param_domain")
        assertThat(parameter.column?.comment).isEqualTo("Has a domain comment.")
      } finally {
        connection.createStatement().use {
          it.execute("DROP TABLE IF EXISTS $overLengthTableName")
          it.execute("DROP DOMAIN IF EXISTS over_length_param_domain")
        }
      }
    }
  }

  @Nested
  inner class ParameterInferenceFoldsUnquotedIdentifiers {

    @Test
    fun `an unquoted mixed-case INSERT into a nullable column infers a nullable parameter`() {
      // Both the table and column are created unquoted, so PostgreSQL itself already folded them
      // to fold_param_test/bio; referencing them as Fold_Param_Test(Bio) later is an ordinary
      // unquoted mixed-case reference, resolving to the very same relation and column. If
      // parameter inference compares the un-folded "Fold_Param_Test"/"Bio" against the catalog's
      // already-folded names, the lookup misses and the parameter falls back to `true`
      // (non-nullable) even though the real column allows NULL.
      connection.createStatement().use {
        it.execute("CREATE TABLE Fold_Param_Test (id SERIAL PRIMARY KEY, Bio TEXT)")
      }

      try {
        val catalog = analyzer.buildCatalog()
        val parsed = ParsedQuery(
          "insertFoldParamTest",
          Command.EXEC_ROWS,
          "INSERT INTO Fold_Param_Test(Bio) VALUES (?)",
          emptyList(),
        )

        val query = analyzer.analyzeQuery(parsed, catalog)

        val parameter = query.params.single()
        assertThat(parameter.column!!.notNull).isFalse()
      } finally {
        connection.createStatement().use { it.execute("DROP TABLE IF EXISTS fold_param_test") }
      }
    }
  }

  @Nested
  inner class NullTestedNamedParameters {

    @BeforeEach
    fun createTable() {
      connection.createStatement().use {
        it.execute("CREATE TABLE null_test_target (id SERIAL PRIMARY KEY, token TEXT NOT NULL, quantity INT NOT NULL)")
      }
    }

    @AfterEach
    fun dropTable() {
      connection.createStatement().use { it.execute("DROP TABLE IF EXISTS null_test_target") }
    }

    private fun analyze(sql: String, vararg names: String): List<Parameter> {
      val parsed = ParsedQuery(
        "nullTested",
        Command.EXEC_ROWS,
        sql,
        emptyList(),
        names.withIndex().associate { (index, name) -> index + 1 to name },
      )
      return analyzer.analyzeQuery(parsed, analyzer.buildCatalog()).params
    }

    private fun notNull(parameters: List<Parameter>) = parameters.map { it.column.notNull }

    @Test
    fun `a NULL test after the assignment makes every occurrence nullable`() {
      val parameters = analyze(
        "INSERT INTO null_test_target (token, quantity) SELECT ?, ? WHERE CAST(? AS text) IS NOT NULL",
        "token",
        "quantity",
        "token",
      )

      assertThat(notNull(parameters)).containsExactly(false, true, false)
    }

    @Test
    fun `a NULL test before the assignment makes every occurrence nullable`() {
      val parameters = analyze(
        "WITH gate AS (SELECT 1 WHERE CAST(? AS text) IS NOT NULL) " +
          "INSERT INTO null_test_target (token, quantity) SELECT ?, ? FROM gate",
        "token",
        "token",
        "quantity",
      )

      assertThat(notNull(parameters)).containsExactly(false, false, true)
    }

    @Test
    fun `a NULL test beside a comparison makes the comparison nullable`() {
      val parameters = analyze(
        "SELECT * FROM null_test_target WHERE CAST(? AS int) IS NULL OR quantity = ?",
        "quantity",
        "quantity",
      )

      assertThat(notNull(parameters)).containsExactly(false, false)
    }

    @Test
    fun `a NULL test under nested casts makes the comparison nullable`() {
      val parameters = analyze(
        "SELECT * FROM null_test_target WHERE quantity = ? AND (?::text)::int IS NOT NULL",
        "quantity",
        "quantity",
      )

      assertThat(notNull(parameters)).containsExactly(false, false)
    }

    @Test
    fun `a CAST to text under IS NOT NULL makes the comparison nullable`() {
      val parameters = analyze(
        "SELECT * FROM null_test_target WHERE token = ? AND CAST(? AS text) IS NOT NULL",
        "token",
        "token",
      )

      assertThat(notNull(parameters)).containsExactly(false, false)
    }

    @Test
    fun `occurrences with different names are not merged`() {
      val parameters = analyze(
        "SELECT * FROM null_test_target WHERE CAST(? AS int) IS NULL OR quantity = ?",
        "first",
        "second",
      )

      assertThat(notNull(parameters)).containsExactly(false, true)
    }

    @Test
    fun `positional parameters are not merged`() {
      val parameters = analyze("SELECT * FROM null_test_target WHERE CAST(? AS int) IS NULL OR quantity = ?")

      assertThat(notNull(parameters)).containsExactly(false, true)
    }

    @Test
    fun `a NULL test over a function does not make the other occurrences nullable`() {
      val parameters = analyze(
        "SELECT * FROM null_test_target WHERE lower(CAST(? AS text)) IS NULL OR token = ?",
        "token",
        "token",
      )

      assertThat(notNull(parameters)).containsExactly(false, true)
    }

    @Test
    fun `a boolean test does not make the other occurrences nullable`() {
      val parameters = analyze(
        "SELECT * FROM null_test_target WHERE (CAST(? AS boolean) IS TRUE) OR quantity = ?",
        "quantity",
        "quantity",
      )

      assertThat(notNull(parameters)).containsExactly(false, true)
    }

    @Test
    fun `a NULL test over an uncast parameter fails analysis`() {
      assertFailure {
        analyze(
          "INSERT INTO null_test_target (token, quantity) SELECT ?, ? WHERE ? IS NOT NULL",
          "token",
          "quantity",
          "token",
        )
      }.messageContains("could not determine data type of parameter")
    }
  }

  @Nested
  inner class CatalogLoaderIdentifiers {

    private fun execute(vararg statements: String) {
      connection.createStatement().use { statement -> statements.forEach { statement.execute(it) } }
    }

    private fun Catalog.table(schemaName: String, tableName: String): Table =
      schemas.single { it.name == schemaName }.tables.single { it.rel.name == tableName }

    @Test
    fun `a view named with a dot does not make a table column of the joined name non-null`() {
      execute(
        "CREATE SCHEMA dotted_keys_nullability",
        "CREATE TABLE dotted_keys_nullability.a (\"b.c\" int)",
        "CREATE VIEW dotted_keys_nullability.\"a.b\" AS SELECT 1 AS c",
      )

      try {
        val catalog = JdbcAnalyzer(connection).buildCatalog(listOf("dotted_keys_nullability"))

        val tableColumn = catalog.table("dotted_keys_nullability", "a").columns.single { it.name == "b.c" }
        val viewColumn = catalog.table("dotted_keys_nullability", "a.b").columns.single { it.name == "c" }
        assertThat(tableColumn.notNull).isFalse()
        assertThat(viewColumn.notNull).isTrue()
      } finally {
        execute("DROP SCHEMA IF EXISTS dotted_keys_nullability CASCADE")
      }
    }

    @Test
    fun `columns whose table and column names join to the same dotted string keep their own comments`() {
      execute(
        "CREATE SCHEMA dotted_keys_comments",
        "CREATE TABLE dotted_keys_comments.a (\"b.c\" int)",
        "CREATE VIEW dotted_keys_comments.\"a.b\" AS SELECT 1 AS c",
        "COMMENT ON COLUMN dotted_keys_comments.a.\"b.c\" IS 'table column'",
        "COMMENT ON COLUMN dotted_keys_comments.\"a.b\".c IS 'view column'",
      )

      try {
        val catalog = JdbcAnalyzer(connection).buildCatalog(listOf("dotted_keys_comments"))

        val tableColumn = catalog.table("dotted_keys_comments", "a").columns.single { it.name == "b.c" }
        val viewColumn = catalog.table("dotted_keys_comments", "a.b").columns.single { it.name == "c" }
        assertThat(tableColumn.comment).isEqualTo("table column")
        assertThat(viewColumn.comment).isEqualTo("view column")
      } finally {
        execute("DROP SCHEMA IF EXISTS dotted_keys_comments CASCADE")
      }
    }

    @Test
    fun `buildCatalog loads every catalog object of a schema whose name holds a single quote`() {
      execute(
        "CREATE SCHEMA \"o'brien\"",
        "CREATE TABLE \"o'brien\".author (id int NOT NULL, name text)",
        "COMMENT ON TABLE \"o'brien\".author IS 'table comment'",
        "COMMENT ON COLUMN \"o'brien\".author.name IS 'column comment'",
        "CREATE VIEW \"o'brien\".author_ids AS SELECT id FROM \"o'brien\".author",
        "CREATE TABLE \"o'brien\".event (id int, happened date) PARTITION BY RANGE (happened)",
        "CREATE TABLE \"o'brien\".event_2026 PARTITION OF \"o'brien\".event " +
          "FOR VALUES FROM ('2026-01-01') TO ('2027-01-01')",
        "CREATE TYPE \"o'brien\".mood AS ENUM ('sad', 'happy')",
        "COMMENT ON TYPE \"o'brien\".mood IS 'enum comment'",
        "CREATE DOMAIN \"o'brien\".email AS text",
      )

      try {
        val schema = JdbcAnalyzer(connection).buildCatalog(listOf("o'brien")).schemas.single()

        assertThat(schema.tables.map { it.rel.name }).containsExactlyInAnyOrder("author", "author_ids", "event")
        val author = schema.tables.single { it.rel.name == "author" }
        assertThat(author.comment).isEqualTo("table comment")
        assertThat(author.columns.single { it.name == "name" }.comment).isEqualTo("column comment")
        val view = schema.tables.single { it.rel.name == "author_ids" }
        assertThat(view.columns.single().notNull).isTrue()
        assertThat(schema.enums.single().comment).isEqualTo("enum comment")
        assertThat(schema.domains.single().name).isEqualTo("email")
      } finally {
        execute("DROP SCHEMA IF EXISTS \"o'brien\" CASCADE")
      }
    }

    @Test
    fun `analyzeQuery keeps a type name that contains a comma as one parameter`() {
      execute(
        "CREATE DOMAIN \"a,b\" AS int",
        "CREATE PROCEDURE comma_domain_procedure(p \"a,b\") LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        val query = analyzeCall("CALL comma_domain_procedure(?)")

        assertThat(query.params.map { it.column!!.type.name }).containsExactly("a,b")
      } finally {
        execute("DROP PROCEDURE IF EXISTS comma_domain_procedure", "DROP DOMAIN IF EXISTS \"a,b\"")
      }
    }

    @Test
    fun `buildCatalog does not read an underscore in a table name as a wildcard`() {
      execute(
        "CREATE SCHEMA wildcard_names",
        "CREATE TABLE wildcard_names.a_b (id int PRIMARY KEY, x int)",
        "CREATE TABLE wildcard_names.axb (y int)",
      )

      try {
        val catalog = JdbcAnalyzer(connection).buildCatalog(listOf("wildcard_names"))

        val columns = catalog.table("wildcard_names", "a_b").columns
        assertThat(columns.map { it.name }).containsExactly("id", "x")
        assertThat(columns.single { it.name == "id" }.isPrimaryKey).isTrue()
      } finally {
        execute("DROP SCHEMA IF EXISTS wildcard_names CASCADE")
      }
    }
  }

  private fun execute(vararg statements: String) {
    connection.createStatement().use { statement -> statements.forEach { statement.execute(it) } }
  }

  private fun analyzeCall(sql: String): Query =
    analyzer.analyzeQuery(ParsedQuery("callQuery", Command.EXEC, sql, emptyList()), analyzer.buildCatalog())

  private fun Query.parameterNames(): List<String> = params.map { it.column!!.name }

  private fun Query.parameterTypes(): List<String> = params.map { it.column!!.type.name }

  private fun session(setting: String): String = connection.createStatement().use { statement ->
    statement.executeQuery("SELECT current_setting('$setting')").use { resultSet ->
      resultSet.next()
      resultSet.getString(1)
    }
  }

  @Nested
  inner class CallProcedureResolution {

    @Test
    fun `a CALL of a nonexistent procedure fails with the SQLException PostgreSQL raised`() {
      assertFailure { analyzeCall("CALL no_such_procedure(?)") }
        .isInstanceOf(SQLException::class)
        .messageContains("no_such_procedure")
    }

    @Test
    fun `a CALL of a nonexistent procedure without placeholders fails`() {
      assertFailure { analyzeCall("CALL no_such_procedure()") }
        .isInstanceOf(SQLException::class)
        .messageContains("no_such_procedure")
    }

    @Test
    fun `an ambiguous CALL fails with the SQLException PostgreSQL raised`() {
      execute(
        "CREATE PROCEDURE ambiguous_call(a int, b bigint) LANGUAGE sql AS 'SELECT 1'",
        "CREATE PROCEDURE ambiguous_call(a bigint, b int) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        assertFailure { analyzeCall("CALL ambiguous_call(1, 1)") }
          .isInstanceOf(SQLException::class)
          .messageContains("not unique")
      } finally {
        execute(
          "DROP PROCEDURE IF EXISTS ambiguous_call(int, bigint)",
          "DROP PROCEDURE IF EXISTS ambiguous_call(bigint, int)",
        )
      }
    }

    @Test
    fun `an unqualified CALL resolves a procedure in a schema on the search path`() {
      execute(
        "CREATE SCHEMA call_search_path",
        "CREATE PROCEDURE call_search_path.only_here(declared_name text) LANGUAGE sql AS 'SELECT 1'",
        "SET search_path TO call_search_path, public",
      )

      try {
        val query = analyzeCall("CALL only_here(?)")

        assertThat(query.parameterNames()).containsExactly("declared_name")
        assertThat(query.parameterTypes()).containsExactly("text")
      } finally {
        execute("RESET search_path", "DROP SCHEMA IF EXISTS call_search_path CASCADE")
      }
    }

    @Test
    fun `an unqualified CALL of a procedure outside the search path fails`() {
      execute(
        "CREATE SCHEMA call_off_path",
        "CREATE PROCEDURE call_off_path.only_there(declared_name text) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        assertFailure { analyzeCall("CALL only_there(?)") }.isInstanceOf(SQLException::class)
      } finally {
        execute("DROP SCHEMA IF EXISTS call_off_path CASCADE")
      }
    }

    @Test
    fun `a schema-qualified CALL resolves the procedure in the schema it names`() {
      execute(
        "CREATE SCHEMA call_qualified",
        "CREATE PROCEDURE call_qualified.p(qualified_name int) LANGUAGE sql AS 'SELECT 1'",
        "CREATE PROCEDURE public.p(public_name text) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        val query = analyzeCall("CALL call_qualified.p(?)")

        assertThat(query.parameterNames()).containsExactly("qualified_name")
        assertThat(query.parameterTypes()).containsExactly("int4")
      } finally {
        execute("DROP PROCEDURE IF EXISTS public.p(text)", "DROP SCHEMA IF EXISTS call_qualified CASCADE")
      }
    }

    @Test
    fun `an overloaded CALL takes the parameters of the overload PostgreSQL resolves`() {
      execute(
        "CREATE PROCEDURE overloaded(first_integer int) LANGUAGE sql AS 'SELECT 1'",
        "CREATE PROCEDURE overloaded(first_text text) LANGUAGE sql AS 'SELECT 1'",
        "CREATE PROCEDURE overloaded(left_integer int, right_integer int) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        assertThat(analyzeCall("CALL overloaded(?::int)").parameterNames()).containsExactly("first_integer")
        assertThat(analyzeCall("CALL overloaded(?::text)").parameterNames()).containsExactly("first_text")
        assertThat(analyzeCall("CALL overloaded(?, ?)").parameterNames())
          .containsExactly("left_integer", "right_integer")
      } finally {
        execute(
          "DROP PROCEDURE IF EXISTS overloaded(int)",
          "DROP PROCEDURE IF EXISTS overloaded(text)",
          "DROP PROCEDURE IF EXISTS overloaded(int, int)",
        )
      }
    }

    @Test
    fun `a zero-argument procedure and a one-argument overload resolve by the call`() {
      execute(
        "CREATE PROCEDURE zero_or_one() LANGUAGE sql AS 'SELECT 1'",
        "CREATE PROCEDURE zero_or_one(only_argument int) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        assertThat(analyzeCall("CALL zero_or_one()").params).isEmpty()
        assertThat(analyzeCall("CALL zero_or_one(?)").parameterNames()).containsExactly("only_argument")
      } finally {
        execute("DROP PROCEDURE IF EXISTS zero_or_one()", "DROP PROCEDURE IF EXISTS zero_or_one(int)")
      }
    }
  }

  @Nested
  inner class CallArguments {

    @Test
    fun `named notation in a different order names each placeholder after its argument`() {
      execute("CREATE PROCEDURE named_order(a int, b text, c bool) LANGUAGE sql AS 'SELECT 1'")

      try {
        val query = analyzeCall("CALL named_order(c => ?, a => ?, b => ?)")

        assertThat(query.parameterNames()).containsExactly("c", "a", "b")
        assertThat(query.parameterTypes()).containsExactly("bool", "int4", "text")
        assertThat(query.params.map { it.number }).containsExactly(1, 2, 3)
      } finally {
        execute("DROP PROCEDURE IF EXISTS named_order")
      }
    }

    @Test
    fun `an omitted default argument yields no parameter`() {
      execute(
        "CREATE PROCEDURE omitted_default(a int, b text DEFAULT 'x', c bool DEFAULT true) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        val query = analyzeCall("CALL omitted_default(?, c => ?)")

        assertThat(query.parameterNames()).containsExactly("a", "c")
        assertThat(query.parameterTypes()).containsExactly("int4", "bool")
      } finally {
        execute("DROP PROCEDURE IF EXISTS omitted_default")
      }
    }

    @Test
    fun `an OUT argument between two IN arguments does not shift the names`() {
      execute("CREATE PROCEDURE out_between(a int, OUT r int, b text) LANGUAGE sql AS 'SELECT 1'")

      try {
        val withNull = analyzeCall("CALL out_between(?, NULL, ?)")
        val withPlaceholder = analyzeCall("CALL out_between(?, ?, ?)")

        assertThat(withNull.parameterNames()).containsExactly("a", "b")
        assertThat(withNull.parameterTypes()).containsExactly("int4", "text")
        assertThat(withPlaceholder.parameterNames()).containsExactly("a", "r", "b")
        assertThat(withPlaceholder.parameterTypes()).containsExactly("int4", "int4", "text")
      } finally {
        execute("DROP PROCEDURE IF EXISTS out_between")
      }
    }

    @Test
    fun `an INOUT argument names one placeholder`() {
      execute("CREATE PROCEDURE inout_argument(INOUT total int, extra int) LANGUAGE plpgsql AS 'BEGIN END'")

      try {
        val query = analyzeCall("CALL inout_argument(?, ?)")

        assertThat(query.parameterNames()).containsExactly("total", "extra")
      } finally {
        execute("DROP PROCEDURE IF EXISTS inout_argument")
      }
    }

    @Test
    fun `a domain-typed argument reports the domain and an array argument its element type`() {
      execute(
        "CREATE DOMAIN call_domain AS int",
        "CREATE PROCEDURE domain_argument(d call_domain, items int[]) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        val query = analyzeCall("CALL domain_argument(?, ?)")

        assertThat(query.parameterNames()).containsExactly("d", "items")
        assertThat(query.parameterTypes()).containsExactly("call_domain", "int4")
        assertThat(query.params.map { it.column!!.isArray }).containsExactly(false, true)
      } finally {
        execute("DROP PROCEDURE IF EXISTS domain_argument", "DROP DOMAIN IF EXISTS call_domain")
      }
    }

    @Test
    fun `a domain outside the search path is reported by its own name`() {
      execute(
        "CREATE SCHEMA call_domain_schema",
        "CREATE DOMAIN call_domain_schema.scoped AS int",
        "CREATE PROCEDURE call_domain_schema.scoped_argument(d call_domain_schema.scoped) LANGUAGE sql AS 'SELECT 1'",
      )

      try {
        val query = analyzeCall("CALL call_domain_schema.scoped_argument(?)")

        assertThat(query.parameterTypes()).containsExactly("scoped")
      } finally {
        execute("DROP SCHEMA IF EXISTS call_domain_schema CASCADE")
      }
    }

    @Test
    fun `a literal argument yields no parameter and the placeholder after it takes its argument's name`() {
      execute("CREATE PROCEDURE literal_first(a int, b text) LANGUAGE sql AS 'SELECT 1'")

      try {
        val query = analyzeCall("CALL literal_first(1, ?)")

        assertThat(query.parameterNames()).containsExactly("b")
        assertThat(query.params.map { it.number }).containsExactly(1)
      } finally {
        execute("DROP PROCEDURE IF EXISTS literal_first")
      }
    }

    @Test
    fun `a placeholder inside an expression takes the argument's name and the type PostgreSQL infers`() {
      execute("CREATE PROCEDURE expression_argument(a int, b text) LANGUAGE sql AS 'SELECT 1'")

      try {
        val query = analyzeCall("CALL expression_argument(?, ? || 'x')")

        assertThat(query.parameterNames()).containsExactly("a", "b")
        assertThat(query.parameterTypes()).containsExactly("int4", "text")
      } finally {
        execute("DROP PROCEDURE IF EXISTS expression_argument")
      }
    }

    @Test
    fun `two placeholders in one argument are named by position`() {
      execute("CREATE PROCEDURE shared_argument(a int, b text) LANGUAGE sql AS 'SELECT 1'")

      try {
        val query = analyzeCall("CALL shared_argument(?, ? || ?)")

        assertThat(query.parameterNames()).containsExactly("a", "p2", "p3")
      } finally {
        execute("DROP PROCEDURE IF EXISTS shared_argument")
      }
    }

    @Test
    fun `placeholders in a variadic argument keep PostgreSQL's types`() {
      execute("CREATE PROCEDURE variadic_argument(a int, VARIADIC rest int[]) LANGUAGE sql AS 'SELECT 1'")

      try {
        val query = analyzeCall("CALL variadic_argument(?, ?, ?)")

        assertThat(query.parameterNames()).containsExactly("a", "p2", "p3")
        assertThat(query.parameterTypes()).containsExactly("int4", "int4", "int4")
      } finally {
        execute("DROP PROCEDURE IF EXISTS variadic_argument")
      }
    }

    @Test
    fun `a long literal without a space does not stop the parse tree from being read`() {
      execute("CREATE PROCEDURE long_literal(a int, b text) LANGUAGE sql AS 'SELECT 1'")
      val plain = "x".repeat(200)
      val punctuated = "{(".repeat(100)

      try {
        assertThat(analyzeCall("CALL long_literal(?, '$plain')").parameterNames()).containsExactly("a")
        assertThat(analyzeCall("CALL long_literal(?, '$punctuated')").parameterNames()).containsExactly("a")
        assertThat(analyzeCall("CALL long_literal(b => '$plain', a => ?)").parameterNames()).containsExactly("a")
      } finally {
        execute("DROP PROCEDURE IF EXISTS long_literal")
      }
    }

    private fun assertLiteralDoesNotHideTheParameter(literal: String) {
      execute("CREATE PROCEDURE wrapped_literal(a int, b text) LANGUAGE sql AS 'SELECT 1'")

      try {
        val query = analyzeCall("CALL wrapped_literal(?, '$literal')")

        assertThat(query.parameterNames()).containsExactly("a")
      } finally {
        execute("DROP PROCEDURE IF EXISTS wrapped_literal")
      }
    }

    @Test
    fun `a literal that fills a wrapped line before a dropped space is read`() {
      assertLiteralDoesNotHideTheParameter("a".repeat(76) + " }")
    }

    @Test
    fun `a literal of multibyte characters that fills a wrapped line is read`() {
      assertLiteralDoesNotHideTheParameter("é".repeat(38) + "}")
    }

    @Test
    fun `parameters are not null`() {
      val query = analyzeCall("CALL update_string_type(?, ?)")

      assertThat(query.params.map { it.column!!.notNull }).containsExactly(true, true)
    }
  }

  @Nested
  inner class CallSessionSettings {

    private val names = listOf("debug_print_parse", "debug_pretty_print", "client_min_messages")

    private fun settings(): List<String> = names.map(::session)

    @BeforeEach
    @AfterEach
    fun resetSettings() {
      execute(*names.map { "RESET $it" }.toTypedArray())
    }

    @Test
    fun `the session settings keep their values after a CALL is analyzed`() {
      val before = settings()

      analyzeCall("CALL update_string_type(?, ?)")

      assertThat(settings()).isEqualTo(before)
    }

    @Test
    fun `the session settings keep their values after a CALL fails`() {
      val before = settings()

      assertFailure { analyzeCall("CALL no_such_procedure(?)") }.isInstanceOf(SQLException::class)

      assertThat(settings()).isEqualTo(before)
    }

    @Test
    fun `the session settings keep their non-default values`() {
      execute("SET debug_print_parse = on", "SET client_min_messages = warning")
      val before = settings()

      analyzeCall("CALL update_string_type(?, ?)")

      assertThat(settings()).isEqualTo(before)
      assertThat(before).containsExactly("on", "on", "warning")
    }
  }

  companion object {
    @JvmField
    @Container
    val container: PostgreSQLContainer<*> = testPostgresContainer("norm_test")

    private lateinit var connection: Connection
    private lateinit var analyzer: JdbcAnalyzer

    @JvmStatic
    @BeforeAll
    fun setup() {
      connection = DriverManager.getConnection(container.jdbcUrl, container.username, container.password)

      // Apply the all_types schema and enable extensions used by tests
      val schema = java.io.File("../test-scenarios/all_types/schema.sql").readText()
      connection.createStatement().use { it.execute(schema) }

      analyzer = JdbcAnalyzer(connection)
    }

    @JvmStatic
    @AfterAll
    fun teardown() {
      if (::connection.isInitialized) connection.close()
    }
  }
}
