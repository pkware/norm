package norm.generator

import org.intellij.lang.annotations.Language
import java.sql.Connection
import java.sql.SQLException

/**
 * Loads schema metadata from PostgreSQL's system catalogs via JDBC.
 *
 * Provides on-demand queries for enums, domains, column comments, and stored procedures. Function
 * strictness, safe-list, and column-nullability facts live on the composed [NullabilityCatalog]
 * instead, and per-query nullability analysis on the composed [ColumnNullabilityAnalyzer] — see
 * each class's own KDoc for why its concern is split out from this one.
 *
 * @property connection An open JDBC connection to a PostgreSQL database with the schema applied.
 */
internal class PgCatalogLoader(private val connection: Connection) {

  private val pgMajorVersion = connection.metaData.databaseMajorVersion

  private val nullabilityCatalog = NullabilityCatalog(connection)

  private val nullabilityAnalyzer = ColumnNullabilityAnalyzer(connection, nullabilityCatalog)

  init {
    checkPostgresVersion()
  }

  /**
   * Returns NOT NULL column information for views and materialized views in [schemaName], for
   * [JdbcAnalyzer]'s catalog construction.
   *
   * A thin name-resolution adapter over [ColumnNullabilityAnalyzer.isColumnNotNull], the single
   * relid-keyed source of truth for column nullability, base table and view alike. A view
   * column's answer comes from fully evaluating the view's own defining query. This function does no
   * computation of its own.
   *
   * Views resolve in ascending `pg_class.oid` order, and each view's columns in ascending attnum order.
   * [ColumnNullabilityAnalyzer] memoizes across calls, and its answer for a view deep enough to hit
   * [ColumnNullabilityAnalyzer.VIEW_NULLABILITY_RECURSION_DEPTH_BUDGET] can depend on which views were
   * memoized beforehand. A fixed order makes the generated Kotlin type for a very deep view chain
   * reproducible for a given schema.
   *
   * @param schemaName The schema to check.
   * @return A set of `(viewName, columnName)` pairs for view/matview columns that are non-nullable.
   */
  fun loadViewColumnNullability(schemaName: String): Set<Pair<String, String>> {
    val viewNameByRelid = linkedMapOf<Int, String>()
    connection.query(
      """
      SELECT c.oid::integer AS relid, c.relname AS view_name
      FROM pg_catalog.pg_class c
      JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = ?
        AND c.relkind IN ('v', 'm')
      ORDER BY c.oid
      """.trimIndent(),
      schemaName,
    ) { resultSet -> viewNameByRelid[resultSet.getInt("relid")] = resultSet.getString("view_name") }

    val columnsByRelid = nullabilityCatalog.columnNameByRelidAndAttnum.entries
      .filter { (key, _) -> key.first in viewNameByRelid }
      .groupBy({ (key, _) -> key.first }, { (key, columnName) -> key.second to columnName })

    return buildSet {
      for ((relid, viewName) in viewNameByRelid) {
        for ((attnum, columnName) in columnsByRelid[relid].orEmpty().sortedBy { (attnum, _) -> attnum }) {
          if (nullabilityAnalyzer.isColumnNotNull(relid to attnum)) add(viewName to columnName)
        }
      }
    }
  }

  /**
   * Returns the names of partition children in [schemaName].
   *
   * Partition children (e.g., `event_2026 PARTITION OF event`) are implementation details of partitioned
   * tables. They appear as regular `"TABLE"` entries in JDBC metadata but should be excluded from the catalog
   * because users query the parent table, not individual partitions.
   *
   * @param schemaName The schema to check for partitions.
   * @return A set of table names that are partition children and should be excluded from the catalog.
   */
  fun loadPartitionChildren(schemaName: String): Set<String> = buildSet {
    connection.query(
      """
      SELECT c.relname
      FROM pg_catalog.pg_class c
      JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = ?
        AND c.relispartition = true
      """.trimIndent(),
      schemaName,
    ) { resultSet -> add(resultSet.getString("relname")) }
  }

  /**
   * Returns comments for all table-like relations in [schemaName], keyed by relation name.
   *
   * Includes tables, partitioned tables, views, and materialized views.
   * Comments are set with `COMMENT ON TABLE|VIEW|MATERIALIZED VIEW name IS '...'` in DDL.
   *
   * @param schemaName The schema to load comments for.
   * @return A map from relation name to the comment text. Relations without comments are absent.
   */
  fun loadTableComments(schemaName: String): Map<String, String> = buildMap {
    connection.query(
      """
      SELECT c.relname AS table_name, d.description
      FROM pg_catalog.pg_description d
      JOIN pg_catalog.pg_class c ON c.oid = d.objoid
      JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = ?
        AND d.objsubid = 0
        AND c.relkind IN ('r', 'p', 'v', 'm')
      """.trimIndent(),
      schemaName,
    ) { resultSet -> put(resultSet.getString("table_name"), resultSet.getString("description")) }
  }

  /**
   * Returns column comments for all tables in [schemaName], keyed by `(tableName, columnName)`.
   *
   * Comments are set with `COMMENT ON COLUMN table.col IS '...'` in DDL.
   *
   * @param schemaName The schema to load comments for.
   * @return A map from `(table, column)` to the comment text. Columns without comments are absent.
   */
  fun loadColumnComments(schemaName: String): Map<Pair<String, String>, String> = buildMap {
    connection.query(
      """
      SELECT c.relname AS table_name, a.attname AS column_name, d.description
      FROM pg_catalog.pg_description d
      JOIN pg_catalog.pg_class c ON c.oid = d.objoid
      JOIN pg_catalog.pg_attribute a ON a.attrelid = c.oid AND a.attnum = d.objsubid
      JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
      WHERE n.nspname = ?
        AND d.objsubid > 0
      """.trimIndent(),
      schemaName,
    ) { resultSet ->
      put(resultSet.getString("table_name") to resultSet.getString("column_name"), resultSet.getString("description"))
    }
  }

  /**
   * Returns all enum types defined in [schemaName], with their labels in declaration order.
   *
   * Comments are set with `COMMENT ON TYPE enumname IS '...'` in DDL.
   *
   * @param schemaName The schema to introspect.
   * @return One [Enum] per type, with [Enum.vals] ordered by `enumsortorder` and [Enum.comment] if present.
   */
  fun introspectEnums(schemaName: String): List<Enum> {
    val enumsByName = buildMap<String, MutableList<String>> {
      connection.query(
        """
        SELECT t.typname, e.enumlabel
        FROM pg_catalog.pg_type t
        JOIN pg_catalog.pg_enum e ON t.oid = e.enumtypid
        JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
        WHERE n.nspname = ?
        ORDER BY t.typname, e.enumsortorder
        """.trimIndent(),
        schemaName,
      ) { resultSet ->
        computeIfAbsent(resultSet.getString("typname")) { mutableListOf() }.add(resultSet.getString("enumlabel"))
      }
    }

    val enumComments = buildMap<String, String> {
      connection.query(
        """
        SELECT t.typname, d.description
        FROM pg_catalog.pg_description d
        JOIN pg_catalog.pg_type t ON t.oid = d.objoid
        JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
        WHERE n.nspname = ?
          AND t.typtype = 'e'
        """.trimIndent(),
        schemaName,
      ) { resultSet -> put(resultSet.getString("typname"), resultSet.getString("description")) }
    }

    return enumsByName.map { (name, values) ->
      Enum(
        name = name,
        vals = values,
        comment = enumComments[name].orEmpty(),
      )
    }
  }

  /**
   * Returns all domain types defined in [schemaName], with their base types and optional comments.
   *
   * PostgreSQL domains (e.g., `CREATE DOMAIN email AS TEXT`) are user-defined types that wrap a
   * base type with optional constraints. Comments are set with `COMMENT ON DOMAIN name IS '...'`.
   *
   * PostgreSQL allows stacking domains (`CREATE DOMAIN work_email AS email`, itself a domain over
   * `text`), so
   * [`pg_type.typbasetype`](https://www.postgresql.org/docs/current/catalog-pg-type.html) may
   * point at another domain. The query below walks that chain with a
   * recursive CTE so [Domain.baseType] is always the terminal non-domain `typname` — `text` for
   * both `email` and `work_email` above — matching what every consumer of [Domain.baseType] already
   * assumes. The recursion only filters `nspname` on the outermost domain (the anchor); an
   * intermediate or base domain living in a different schema still resolves correctly.
   *
   * @param schemaName The schema to introspect. Only domains declared directly in this schema are
   *   returned; an intermediate or base domain in the chain may live in a different schema.
   * @return One [Domain] per domain type declared in [schemaName], with [Domain.baseType] as the
   *   terminal (non-domain) Postgres base type name and [Domain.comment] taken from the outermost
   *   domain, if present.
   */
  fun introspectDomains(schemaName: String): List<Domain> = buildList {
    connection.query(
      """
      WITH RECURSIVE domain_chain(anchor_oid, current_oid) AS (
        SELECT t.oid, t.typbasetype
        FROM pg_catalog.pg_type t
        JOIN pg_catalog.pg_namespace n ON n.oid = t.typnamespace
        WHERE n.nspname = ?
          AND t.typtype = 'd'

        UNION ALL

        SELECT dc.anchor_oid, ct.typbasetype
        FROM domain_chain dc
        JOIN pg_catalog.pg_type ct ON ct.oid = dc.current_oid
        WHERE ct.typtype = 'd'
      )
      SELECT anchor.typname AS domain_name, terminal.typname AS baseType, d.description
      FROM domain_chain dc
      JOIN pg_catalog.pg_type anchor ON anchor.oid = dc.anchor_oid
      JOIN pg_catalog.pg_type terminal ON terminal.oid = dc.current_oid
      LEFT JOIN pg_catalog.pg_description d ON d.objoid = dc.anchor_oid AND d.objsubid = 0
      WHERE terminal.typtype != 'd'
      """.trimIndent(),
      schemaName,
    ) { resultSet ->
      add(
        Domain(
          name = resultSet.getString("domain_name"),
          baseType = resultSet.getString("baseType"),
          comment = resultSet.getString("description").orEmpty(),
        ),
      )
    }
  }

  /**
   * Determines which result columns of [parsedSql] can be `NULL`.
   *
   * Routes every statement — a plain `SELECT` exactly the same as a data-modifying statement or
   * CTE — through [ColumnNullabilityAnalyzer.queryColumnNullabilityViaProsqlbody]. `prosqlbody`
   * holds the identical post-parse-analysis `{QUERY ...}` shape `CREATE VIEW`'s `pg_rewrite.ev_action`
   * does (see that method's KDoc), so a plain `SELECT` needs no separate route of its own: on
   * PostgreSQL 16-18, every shape `CREATE VIEW` accepts but a SQL-standard function body might
   * plausibly reject or reinterpret — `UNION`/`INTERSECT`/`EXCEPT`, `WITH RECURSIVE`,
   * `ORDER BY`/`LIMIT`/`OFFSET`, `FOR UPDATE`/`FOR SHARE`, `DISTINCT ON`, a `VALUES` list, a
   * set-returning function in the target list, `LATERAL`, `TABLESAMPLE`, `WITH ORDINALITY`, and a
   * query selecting from another view — agrees between the two routes (see [QueryAnalysisTest]'s
   * `SELECT DISTINCT ON` and `TABLESAMPLE` cases, the two shapes the corpus had no other coverage
   * for; every other shape is exercised elsewhere in [QueryAnalysisTest] and in the
   * `test-scenarios` golden-file corpus, which pins the exact generated Kotlin type derived from
   * this function's answer).
   *
   * @return one [ColumnAnalysis] per result column. If
   *   [ColumnNullabilityAnalyzer.queryColumnNullabilityViaProsqlbody] cannot produce an answer at
   *   all — a probe failure, or [parsedSql] is a `MERGE` whose `USING` clause has more than one source
   *   relation of its own (see [mergeAbsentVarnos]'s own KDoc) — every real
   *   result column (via `PreparedStatement.getMetaData()`, the only source of a column count this
   *   deep into a fallback) is reported nullable with no provenance: the safe direction, and
   *   consistent with every other fallback in this file. A statement with no result columns at all
   *   (`INSERT`/`UPDATE`/`DELETE`/`MERGE` with no `RETURNING`) naturally reports an empty list here,
   *   since its real column count is `0` — there is nothing for a caller to treat as nullable or
   *   not.
   */
  fun queryColumnNullability(parsedSql: ParsedSql): List<ColumnAnalysis> =
    nullabilityAnalyzer.queryColumnNullabilityViaProsqlbody(parsedSql)
      ?: List(realColumnCount(parsedSql.sql)) { ColumnAnalysis(nullable = true, provenanceExpression = null) }

  /**
   * The real number of result columns [sql] produces, via `PreparedStatement.getMetaData()` — used
   * only by [queryColumnNullability]'s final, otherwise-blind fallback to size its all-nullable
   * default correctly (in particular, `0` for a `RETURNING`-less `INSERT`/`UPDATE`/`DELETE`/
   * `MERGE`, which must report an empty list, not a list of one `true` per some guessed count).
   */
  private fun realColumnCount(@Language("PostgreSQL") sql: String): Int = try {
    connection.prepareStatement(sql).use { it.metaData?.columnCount ?: 0 }
  } catch (_: SQLException) {
    0
  }

  /**
   * Checks that the connected PostgreSQL server is version 16 or later.
   *
   * Norm requires PostgreSQL 16+ for `varnullingrels` support in query tree nodes,
   * used for accurate outer join nullability detection.
   *
   * @throws IllegalStateException if the server version is below 16.
   */
  fun checkPostgresVersion() {
    check(pgMajorVersion >= 16) {
      "Norm requires PostgreSQL 16 or later (connected to version $pgMajorVersion). " +
        "PostgreSQL 16 added varnullingrels to query tree nodes, which Norm uses " +
        "for accurate outer join nullability detection."
    }
  }

  /**
   * Reads the arguments of the procedure with the given `pg_proc` OID.
   *
   * @param functionOid the `pg_proc.oid` of a procedure PostgreSQL resolved for a `CALL`.
   * @return the procedure's arguments by role, each in declaration order. An argument without a name in `pg_proc` has
   *   a `null` name.
   * @throws IllegalStateException if `pg_proc` has no row with [functionOid].
   */
  @Throws(IllegalStateException::class)
  fun loadProcedureSignature(functionOid: Long): ProcedureSignature {
    var signature: ProcedureSignature? = null
    connection.query(
      """
      SELECT p.proargnames AS argument_names,
             p.proargmodes::text[] AS argument_modes,
             ARRAY(
               SELECT t.typname::text
               FROM unnest(coalesce(p.proallargtypes, p.proargtypes::oid[])) WITH ORDINALITY AS u(type_oid, position)
               JOIN pg_catalog.pg_type t ON t.oid = u.type_oid
               ORDER BY u.position
             ) AS type_names
      FROM pg_catalog.pg_proc p
      WHERE p.oid::bigint = ?
      """.trimIndent(),
      functionOid,
    ) { resultSet ->
      val names = readTextArray(resultSet.getArray("argument_names"))
      val typeNames = readTextArray(resultSet.getArray("type_names"))
      val modes = resultSet.getArray("argument_modes")?.let(::readTextArray) ?: List(typeNames.size) { "i" }
      val arguments = typeNames.mapIndexed { index, typeName ->
        ProcedureArgument(names.getOrNull(index)?.takeIf { it.isNotEmpty() }, typeName)
      }
      signature = ProcedureSignature(
        inputs = arguments.filterIndexed { index, _ -> modes[index] in INPUT_ARGUMENT_MODES },
        outputs = arguments.filterIndexed { index, _ -> modes[index] in OUTPUT_ARGUMENT_MODES },
      )
    }
    return checkNotNull(signature) { "pg_proc has no row with oid $functionOid" }
  }
}

/** Holds the `pg_proc.proargmodes` values of arguments the caller passes: `IN`, `INOUT`, and `VARIADIC`. */
private val INPUT_ARGUMENT_MODES = setOf("i", "b", "v")

/** Holds the `pg_proc.proargmodes` values of arguments a procedure returns: `OUT` and `INOUT`. */
private val OUTPUT_ARGUMENT_MODES = setOf("o", "b")

/**
 * The arguments of a stored procedure.
 *
 * @property inputs the `IN`, `INOUT` and `VARIADIC` arguments, in declaration order.
 * @property outputs the `OUT` and `INOUT` arguments, in declaration order.
 */
internal class ProcedureSignature(val inputs: List<ProcedureArgument>, val outputs: List<ProcedureArgument>)

/**
 * One argument of a stored procedure.
 *
 * @property name the declared name, `null` when the argument has none.
 * @property typeName the `pg_type.typname` of the declared type. Array types start with `_`.
 */
internal class ProcedureArgument(val name: String?, val typeName: String)

/**
 * One `pg_catalog` function signature safe-listed as TOTAL on non-null input — see
 * [NeverNullSafeLists.NEVER_NULL_FUNCTION_SIGNATURES] for the audited list and the reasoning
 * behind each entry.
 *
 * @property name The unqualified `pg_proc.proname`.
 * @property argumentTypeNames The exact, ordered list of `pg_type.typname` values for this
 *   overload's declared argument types — e.g. `listOf("text", "text")` for the two-argument `text`
 *   overload of a name. Empty for a zero-argument function (e.g. `now()`).
 */
internal data class SafeFunctionSignature(val name: String, val argumentTypeNames: List<String>)

/**
 * One `pg_catalog` cast signature safe-listed as TOTAL on non-null input — see
 * [NeverNullSafeLists.NEVER_NULL_CAST_SIGNATURES] for the audited list and the reasoning behind each
 * entry.
 *
 * @property sourceTypeName The `pg_type.typname` of `pg_cast.castsource`.
 * @property targetTypeName The `pg_type.typname` of `pg_cast.casttarget`.
 */
internal data class SafeCastSignature(val sourceTypeName: String, val targetTypeName: String)

/**
 * One `pg_catalog` operator signature safe-listed as TOTAL on non-null input — see
 * [NeverNullSafeLists.NEVER_NULL_OPERATOR_SIGNATURES] for the audited list and the reasoning behind
 * each entry.
 *
 * @property symbol The `pg_operator.oprname`.
 * @property leftTypeName The `pg_type.typname` of `pg_operator.oprleft`, or `null` if the operator
 *   has no left operand (a right-unary / prefix operator, `pg_operator.oprleft = 0`).
 * @property rightTypeName The `pg_type.typname` of `pg_operator.oprright`, or `null` if the
 *   operator has no right operand (a left-unary / postfix operator, `pg_operator.oprright = 0`).
 */
internal data class SafeOperatorSignature(val symbol: String, val leftTypeName: String?, val rightTypeName: String?)
