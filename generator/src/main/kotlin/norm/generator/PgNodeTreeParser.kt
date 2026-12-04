package norm.generator

/**
 * Reads query-level sections such as the target list, range table, and CTE list from a parsed PostgreSQL
 * `pg_node_tree`.
 *
 * Every method that takes a `query` expects the `QUERY` node [parseQuery] returns, or a nested `QUERY` node such as a
 * CTE body. No method throws on a node that lacks a field.
 */
internal class PgNodeTreeParser {

  /**
   * Parses [nodeTreeText], the raw `pg_rewrite.ev_action` or `pg_proc.prosqlbody` text, and returns its first node.
   *
   * @return the outermost `QUERY` node, or `null` when [nodeTreeText] is not a well-formed node tree or holds no node.
   */
  fun parseQuery(nodeTreeText: String): PgNodeValue.Node? = try {
    parsePgNodeValue(nodeTreeText).nodesTopDown().firstOrNull()
  } catch (_: IllegalArgumentException) {
    null
  }

  /**
   * Returns `true` if [query] has a `:setOperations` field.
   *
   * PostgreSQL represents `UNION ALL`, `INTERSECT`, and `EXCEPT` queries by adding a `:setOperations`
   * node at the top-level QUERY. When this field is present, the `:rtable` contains one subquery
   * RTE per branch — these are NOT derived tables and must not be traced through individually, because
   * the result nullability depends on the union of ALL branches, not just the first one.
   *
   * @return `true` if [query] is a set operation query; `false` otherwise.
   */
  fun hasSetOperations(query: PgNodeValue.Node): Boolean = query.node("setOperations") != null

  /**
   * Parses the top-level `WHERE` clause expression of [query].
   *
   * Returns the `:quals` expression of `:jointree`'s `FROMEXPR`. The `ON` clause of a `JOINEXPR` nested in
   * `:fromlist` is deliberately not returned — it does not constrain rows the way `WHERE` does.
   *
   * @return the parsed `WHERE` expression, or `null` when the query has no `WHERE` clause
   *   (`:quals <>`) or no `:jointree`.
   */
  fun parseWhereQuals(query: PgNodeValue.Node): PgNodeExpression? =
    query.node("jointree")?.node("quals")?.let(PgNodeExpressionParser::parseExpression)

  /**
   * Returns `true` if [query] has a non-empty `:groupingSets` field.
   *
   * PostgreSQL's `GROUPING SETS`, `CUBE`, and `ROLLUP` clauses populate `:groupingSets` with
   * `{GROUPINGSET ...}` nodes. When this field is present, GROUP BY columns can receive NULL values
   * for rows where the column is not part of the current grouping set — even if the underlying base
   * table column is declared NOT NULL.
   *
   * A plain `GROUP BY` (without GROUPING SETS/CUBE/ROLLUP) has `:groupingSets <>` (empty).
   *
   * @return `true` if [query] uses GROUPING SETS, CUBE, or ROLLUP; `false` otherwise.
   */
  fun hasGroupingSets(query: PgNodeValue.Node): Boolean =
    query.fields["groupingSets"]?.singleOrNull() is PgNodeValue.Sequence

  /**
   * Returns the union of `tleSortGroupRef` values that identify a `GROUP BY` grouping key: every
   * `:tleSortGroupRef` in `:groupClause`, unioned with every integer found inside `:groupingSets`.
   *
   * `:groupingSets` holds one or more `{GROUPINGSET ...}` nodes. A `GROUPINGSET` with `:kind 1`
   * (SIMPLE) stores its member `tleSortGroupRef`s directly as an integer list, e.g. `:content (i 1 2)`;
   * ROLLUP/CUBE/SETS (`:kind` 2/3/4) nest further `{GROUPINGSET ...}` nodes in `:content` instead —
   * PostgreSQL does not pre-expand ROLLUP/CUBE into their individual grouping sets at parse-analysis
   * time, that happens later in the planner. Rather than modeling that nesting, this method takes the
   * union of every `(i ...)` integer list found anywhere inside `:groupingSets`, which is exactly the
   * set of grouping-key `tleSortGroupRef`s regardless of nesting, since a `GROUPINGSET`'s only other
   * fields are the scalar `:kind` and `:location` integers, never `(i ...)`-formatted.
   *
   * Relying on `:groupClause` alone would miss a `GROUPING SETS`/`CUBE`/`ROLLUP` grouping key that a
   * target-list entry's `:ressortgroupref` still points at, and relying on `:groupingSets` alone is
   * needlessly fragile against alternate/older node-tree shapes, so both sources are unioned.
   *
   * @return the set of `tleSortGroupRef` values that are `GROUP BY` grouping keys; empty if the
   *   query has neither a `:groupClause` nor a `:groupingSets`.
   */
  fun parseGroupingSortGroupRefs(query: PgNodeValue.Node): Set<Int> {
    val fromGroupClause = query.nodes("groupClause").mapNotNull { it.int("tleSortGroupRef") }
    val fromGroupingSets = query.fields["groupingSets"].orEmpty()
      .flatMap { it.walkTopDown() }
      .filterIsInstance<PgNodeValue.Sequence>()
      .filter { (it.items.firstOrNull() as? PgNodeValue.Atom)?.text == INTEGER_LIST_TAG }
      .flatMap { list -> integerListMembers(list) }
    return (fromGroupClause + fromGroupingSets).toSet()
  }

  /** Returns the members of an `(i 1 2)` list, or none when any member is not an integer. */
  private fun integerListMembers(list: PgNodeValue.Sequence): List<Int> {
    val members = list.items.drop(1).map { (it as? PgNodeValue.Atom)?.text?.toIntOrNull() }
    return if (members.all { it != null }) members.filterNotNull() else emptyList()
  }

  /**
   * Parses the CTE definitions from [query]'s own `:cteList`.
   *
   * CTEs are returned in declaration order so callers can process cascading CTEs where later
   * definitions reference earlier ones.
   *
   * @return the list of CTE definitions in declaration order, or an empty list if [query]
   *   has no `:cteList`.
   */
  fun parseCteList(query: PgNodeValue.Node): List<NodeTreeCteDefinition> =
    query.nodes("cteList").mapNotNull { definition ->
      if (definition.name != "COMMONTABLEEXPR") return@mapNotNull null
      NodeTreeCteDefinition(
        name = definition.atom("ctename") ?: return@mapNotNull null,
        queryBlock = definition.node("ctequery") ?: return@mapNotNull null,
        recursive = definition.boolean("cterecursive") ?: false,
      )
    }

  /**
   * Parses every range-table entry from [query]'s own `:rtable`, regardless of `rtekind`,
   * into a [RangeTableEntry] — see that type's KDoc for why a resolver needs visibility into every
   * kind, not just the ones [baseRelations], [subqueryBlocks], and [cteReferences] each derive
   * individually.
   *
   * @return a map from 1-based varno to [RangeTableEntry], or an empty map if [query] contains no `:rtable`.
   */
  fun parseRangeTableEntries(query: PgNodeValue.Node): Map<Int, RangeTableEntry> = buildMap {
    query.nodes("rtable").forEachIndexed { index, rangeTableEntry ->
      val rtekind = rangeTableEntry.int("rtekind") ?: return@forEachIndexed
      val entry: RangeTableEntry = when (rtekind) {
        0 -> RangeTableEntry.Relation(rangeTableEntry.int("relid") ?: return@forEachIndexed)
        1 -> RangeTableEntry.Subquery(rangeTableEntry.node("subquery") ?: return@forEachIndexed)
        2 -> RangeTableEntry.Join(
          joinAliasVars = rangeTableEntry.nodes("joinaliasvars").map(PgNodeExpressionParser::parseExpression),
        )
        6 -> RangeTableEntry.Cte(
          NodeTreeCteReference(
            name = rangeTableEntry.atom("ctename") ?: return@forEachIndexed,
            ctelevelsup = rangeTableEntry.int("ctelevelsup") ?: 0,
            selfReference = rangeTableEntry.boolean("self_reference") ?: false,
          ),
        )
        9 ->
          if (rangeTableEntry.fields["groupexprs"]?.singleOrNull() is PgNodeValue.Sequence) {
            RangeTableEntry.Group(rangeTableEntry.nodes("groupexprs"))
          } else {
            RangeTableEntry.Other(rtekind)
          }
        else -> RangeTableEntry.Other(rtekind)
      }
      put(index + 1, entry) // varno is 1-based
    }
  }

  /**
   * Parses the [TargetEntry] items of [query]'s `:targetList`.
   *
   * The returned list includes **all** entries, including junk entries (where [TargetEntry.isJunk]
   * is `true`). Junk entries are internal planner bookkeeping (e.g. sort keys) and typically should
   * not be exposed as result columns. Callers that only want visible columns must filter on
   * `!isJunk`.
   *
   * @return the list of target entries (including junk entries), in the order they appear in the
   *   node tree, or an empty list if [query] contains no `:targetList`.
   */
  fun parseTargetList(query: PgNodeValue.Node): List<TargetEntry> = parseTargetEntries(query, "targetList")

  /**
   * Parses the `:returningList` of a DML [query] into [TargetEntry] items.
   *
   * DML statements (INSERT/UPDATE/DELETE) with a RETURNING clause store their output columns in
   * `:returningList`; a `SELECT` uses `:targetList`. This method reads those entries the same way as
   * [parseTargetList].
   *
   * @return the list of returning entries (including junk entries), or an empty list if [query]
   *   contains no `:returningList`.
   */
  fun parseReturningList(query: PgNodeValue.Node): List<TargetEntry> = parseTargetEntries(query, "returningList")

  /**
   * The result-column list a caller should read for [query]: [parseReturningList] when it
   * is non-empty, else [parseTargetList], with junk entries removed and the remainder sorted by
   * [TargetEntry.resultNumber].
   *
   * `:returningList` is checked first, not used only as a fallback for an empty `:targetList`: an
   * `INSERT`/`UPDATE`'s own `:targetList` holds the value expressions being written to each
   * assigned column — a different, typically shorter list than its `RETURNING` projection — so it
   * is often non-empty even when `:returningList` is the one a caller needs. `INSERT INTO
   * t(name) VALUES ('test') RETURNING *` against `t(id, name)` has a one-entry `:targetList` for
   * `name` alone, but a two-entry `:returningList` for `id, name`.
   *
   * @return a [ResultProjection] whose [ResultProjection.entries] is empty when [query] has neither list, or every
   *   entry in the chosen list is junk.
   */
  fun resultProjection(query: PgNodeValue.Node): ResultProjection {
    val returningEntries = parseReturningList(query)
    val entries = returningEntries.ifEmpty { parseTargetList(query) }
    return ResultProjection(
      fromReturningList = returningEntries.isNotEmpty(),
      entries = entries.filter { !it.isJunk }.sortedBy { it.resultNumber },
    )
  }

  /**
   * Parses [query]'s `:resultRelation` field: the 1-based `rtable` index of the
   * table an `INSERT`/`UPDATE`/`DELETE`/`MERGE` writes to, or `0` for a plain `SELECT` (`0` is
   * never a valid `rtable` index, so it is a safe "no target relation" sentinel for callers).
   *
   * @return the 1-based `rtable` index of the target relation, or `0` if absent.
   */
  fun parseResultRelation(query: PgNodeValue.Node): Int = query.int("resultRelation") ?: 0

  /**
   * Parses [query]'s `:commandType` field (`CmdType` in `nodes/parsenodes.h`):
   * `1` = `SELECT`, `2` = `UPDATE`, `3` = `INSERT`, `4` = `DELETE`, `5` = `MERGE`.
   *
   * @return the statement's command type, or `0` (`CMD_UNKNOWN`, never a real command
   *   type PostgreSQL emits) if absent.
   */
  fun parseCommandType(query: PgNodeValue.Node): Int = query.int("commandType") ?: 0

  /**
   * `true` when [query] is a `MERGE` that declares at least one `WHEN ... THEN
   * DELETE` action — i.e. at least one `{MERGEACTION ...}` node in `:mergeActionList` whose own
   * `:commandType` is `4` (`DELETE`, same enum as [parseCommandType]'s top-level use, but scoped
   * here to each individual action).
   *
   * A `MERGE` with no `DELETE` action anywhere — only `UPDATE`/`INSERT` actions — always leaves a
   * written or freshly-inserted row behind for `RETURNING` to see, so its `NEW` reference is exactly
   * as trustworthy as an ordinary column; only the presence of a `DELETE` action makes `NEW`
   * unconditionally forced nullable (see [ColumnNullabilityAnalyzer.forcesNewNullable]'s caller).
   *
   * @return `false` for a non-`MERGE` statement (`:mergeActionList` is absent), or for a `MERGE`
   *   with no `DELETE` action.
   */
  fun hasDeleteMergeAction(query: PgNodeValue.Node): Boolean =
    query.nodes("mergeActionList").any { it.int("commandType") == CommandType.DELETE }

  private fun parseTargetEntries(query: PgNodeValue.Node, field: String): List<TargetEntry> =
    query.nodes(field).filter { it.name == "TARGETENTRY" }.mapNotNull(::parseTargetEntry)

  private fun parseTargetEntry(entry: PgNodeValue.Node): TargetEntry? {
    val expression = entry.node("expr")?.let(PgNodeExpressionParser::parseExpression) ?: return null
    return TargetEntry(
      expression = expression,
      resultName = entry.atom("resname"),
      resultNumber = entry.int("resno") ?: return null,
      isJunk = entry.boolean("resjunk") == true,
      sortGroupRef = entry.int("ressortgroupref") ?: 0,
      originalTableOid = entry.int("resorigtbl") ?: 0,
      originalColumnNumber = entry.int("resorigcol") ?: 0,
    )
  }

  private companion object {
    /** The tag PostgreSQL writes first in a list of integers. */
    const val INTEGER_LIST_TAG = "i"
  }
}
