package norm.generator

import java.util.logging.Level
import java.util.logging.Logger

/**
 * Parses expression nodes into [PgNodeExpression] values. Never throws.
 */
internal object PgNodeExpressionParser {

  private val logger = Logger.getLogger(PgNodeExpressionParser::class.java.name)

  /** Returns the [PgNodeExpression] that [node] describes, or [PgNodeExpression.Unknown] for a node it cannot read. */
  fun parseExpression(node: PgNodeValue.Node): PgNodeExpression = try {
    when (node.name) {
      "VAR" -> parseVar(node)
      "CONST" -> parseConst(node)
      "FUNCEXPR" -> parseFuncExpr(node)
      "OPEXPR" -> parseOpExpr(node)
      "SCALARARRAYOPEXPR" -> parseScalarArrayOpExpr(node)
      "AGGREF" -> parseAggref(node)
      "WINDOWFUNC" -> parseWindowFunc(node)
      "COALESCEEXPR" -> PgNodeExpression.CoalesceExpr(arguments = parseArguments(node, "args"))
      "NULLIFEXPR" -> PgNodeExpression.NullIfExpr(arguments = parseArguments(node, "args"))
      "MINMAXEXPR" -> PgNodeExpression.MinMaxExpr(arguments = parseArguments(node, "args"))
      "SUBLINK" -> parseSubLink(node)
      "CASEEXPR" -> parseCaseExpr(node)
      "BOOLEXPR" -> parseBoolExpr(node)
      "RELABELTYPE" -> PgNodeExpression.RelabelType(argument = parseArgument(node))
      "COERCEVIAIO" -> PgNodeExpression.CoerceViaIo(argument = parseArgument(node))
      "ARRAYCOERCEEXPR" -> PgNodeExpression.ArrayCoerceExpr(argument = parseArgument(node))
      "COLLATEEXPR" -> PgNodeExpression.CollateExpr(argument = parseArgument(node))
      "COERCETODOMAIN" -> PgNodeExpression.CoerceToDomain(argument = parseArgument(node))
      "SQLVALUEFUNCTION" -> parseSqlValueFunction(node)
      "NULLTEST" -> parseNullTest(node)
      "BOOLEANTEST" -> PgNodeExpression.BooleanTest(argument = parseArgument(node))
      "NEXTVALEXPR" -> parseNextValExpr(node)
      "GROUPINGFUNC" -> PgNodeExpression.GroupingFunc(arguments = parseArguments(node, "args"))
      "DISTINCTEXPR" -> PgNodeExpression.DistinctExpr(arguments = parseArguments(node, "args"))
      "ARRAYEXPR" -> PgNodeExpression.ArrayExpr(elements = parseArguments(node, "elements"))
      "ROWEXPR" -> PgNodeExpression.RowExpr(arguments = parseArguments(node, "args"))
      "FIELDSELECT" -> parseFieldSelect(node)
      "JSONISPREDICATE" -> parseJsonIsPredicate(node)
      "JSONCONSTRUCTOREXPR" -> parseJsonConstructorExpr(node)
      "JSONVALUEEXPR" -> parseJsonValueExpr(node)
      "JSONEXPR" -> parseJsonExpr(node)
      "XMLEXPR" -> parseXmlExpr(node)
      else -> PgNodeExpression.Unknown(node.name)
    }
  } catch (cause: RuntimeException) {
    logger.log(Level.FINE, "Failed to parse node tree expression ${node.name}: ${cause.message}")
    PgNodeExpression.Unknown("PARSE_ERROR")
  }

  private fun parseVar(node: PgNodeValue.Node): PgNodeExpression.Var {
    val varno = node.int("varno") ?: error("Missing :varno in VAR node")
    val varattno = node.int("varattno") ?: error("Missing :varattno in VAR node")
    // :varreturningtype only appears on PostgreSQL 18+ (RETURNING WITH (OLD AS o, NEW AS n)) and is
    // absent on 16/17 — see PgNodeExpression.Var.returningType's KDoc for why 0 (never 1, "OLD") is
    // the correct default for a missing field.
    return PgNodeExpression.Var(
      varno = varno,
      varattno = varattno,
      nullingRelations = bitmapset(node, "varnullingrels"),
      levelsUp = node.int("varlevelsup") ?: 0,
      returningType = node.int("varreturningtype") ?: 0,
    )
  }

  /**
   * Reads a bitmapset, written `(b)` when empty or `(b 1 3)`, into its members. The `b` marks the list as a
   * bitmapset and is not a member.
   */
  private fun bitmapset(node: PgNodeValue.Node, field: String): Set<Int> =
    (node.fields[field]?.singleOrNull() as? PgNodeValue.Sequence)?.items.orEmpty()
      .mapNotNull { (it as? PgNodeValue.Atom)?.text?.toIntOrNull() }
      .toSet()

  // Default to `true` (nullable) when `:constisnull` cannot be read, never `false`: a future
  // Postgres version renaming or reordering the field must degrade toward nullable, not toward a
  // confidently wrong NOT NULL.
  private fun parseConst(node: PgNodeValue.Node): PgNodeExpression.Const =
    PgNodeExpression.Const(isNull = node.boolean("constisnull") ?: true)

  /**
   * Reads `:funcvariadic` as `true` (variadic) when it is absent. [NodeTreeNullabilityAnalyzer.isNonNull]'s
   * `FuncExpr` branch treats variadic calls more conservatively, so an unreadable flag fails toward nullable.
   */
  private fun parseFuncExpr(node: PgNodeValue.Node): PgNodeExpression.FuncExpr {
    val functionOid = node.int("funcid") ?: error("Missing :funcid in FUNCEXPR node")
    return PgNodeExpression.FuncExpr(
      functionOid = functionOid,
      arguments = parseArguments(node, "args"),
      isVariadic = node.boolean("funcvariadic") ?: true,
    )
  }

  private fun parseOpExpr(node: PgNodeValue.Node): PgNodeExpression.OpExpr {
    val operatorFunctionOid = node.int("opfuncid") ?: error("Missing :opfuncid in OPEXPR node")
    return PgNodeExpression.OpExpr(operatorFunctionOid = operatorFunctionOid, arguments = parseArguments(node, "args"))
  }

  private fun parseScalarArrayOpExpr(node: PgNodeValue.Node): PgNodeExpression.ScalarArrayOpExpr {
    val operatorFunctionOid = node.int("opfuncid") ?: error("Missing :opfuncid in SCALARARRAYOPEXPR node")
    // Unknown defaults to the more restrictive ALL handling.
    return PgNodeExpression.ScalarArrayOpExpr(
      operatorFunctionOid = operatorFunctionOid,
      arguments = parseArguments(node, "args"),
      useOr = node.boolean("useOr") ?: false,
    )
  }

  private fun parseAggref(node: PgNodeValue.Node): PgNodeExpression.Aggref {
    val aggregateFunctionOid = node.int("aggfnoid") ?: error("Missing :aggfnoid in AGGREF node")
    return PgNodeExpression.Aggref(
      aggregateFunctionOid = aggregateFunctionOid,
      arguments = parseTargetEntryExpressions(node, "args"),
    )
  }

  private fun parseWindowFunc(node: PgNodeValue.Node): PgNodeExpression.WindowFunc {
    val windowFunctionOid = node.int("winfnoid") ?: error("Missing :winfnoid in WINDOWFUNC node")
    return PgNodeExpression.WindowFunc(windowFunctionOid = windowFunctionOid, arguments = parseArguments(node, "args"))
  }

  private fun parseSubLink(node: PgNodeValue.Node): PgNodeExpression.SubLink {
    val subLinkType = node.int("subLinkType") ?: error("Missing :subLinkType in SUBLINK node")
    // :testexpr is read unconditionally, not just for ANY/ALL: outerOperand also feeds
    // GroupingSetNullExtension.safetyWalkChildren, containsVarOutsideRelation, and
    // GroupRteSubstitution's Var walk. Every other sublink type either emits no :testexpr or emits a
    // ROWCOMPAREEXPR with no readable :args, so any SubLinkType carrying a real testexpr is
    // visible automatically. isNonNull's ANY/ALL proof stays gated, so this alone cannot make any
    // sublink provably non-null.
    val testExpression = node.node("testexpr")
    return PgNodeExpression.SubLink(
      subLinkType = subLinkType,
      outerOperand = testExpression?.nodes("args")?.firstOrNull()?.let(::parseExpression),
      subselectBlock = node.node("subselect"),
      testExpressionOperatorOid = (testExpression?.let(::parseExpression) as? PgNodeExpression.OpExpr)
        ?.operatorFunctionOid,
    )
  }

  private fun parseCaseExpr(node: PgNodeValue.Node): PgNodeExpression.CaseExpr {
    // The `CASE testexpr WHEN ...` test expression (`:arg`) holds a real Var for the shorthand
    // form, e.g. `CASE a WHEN 'x' THEN 1 ELSE 2 END` — see PgNodeExpression.CaseExpr's KDoc.
    val whenClauses = node.nodes("args").filter { it.name == "CASEWHEN" }
    // Each WHEN's own condition (`:expr`) holds the real Var for the explicit form, e.g.
    // `CASE WHEN a = 'x' THEN 1 ELSE 2 END` — see PgNodeExpression.CaseExpr's KDoc.
    return PgNodeExpression.CaseExpr(
      resultExpressions = whenClauses.mapNotNull { it.node("result") }.map(::parseExpression),
      defaultResult = node.node("defresult")?.let(::parseExpression),
      testExpression = node.node("arg")?.let(::parseExpression),
      whenConditions = whenClauses.mapNotNull { it.node("expr") }.map(::parseExpression),
    )
  }

  private fun parseBoolExpr(node: PgNodeValue.Node): PgNodeExpression.BoolExpr = PgNodeExpression.BoolExpr(
    arguments = parseArguments(node, "args"),
    boolOperator = node.atom("boolop") ?: "",
  )

  private fun parseSqlValueFunction(node: PgNodeValue.Node): PgNodeExpression.SqlValueFunction {
    val operation = node.int("op") ?: error("Missing :op in SQLVALUEFUNCTION node")
    return PgNodeExpression.SqlValueFunction(operation = operation)
  }

  private fun parseNullTest(node: PgNodeValue.Node): PgNodeExpression.NullTest {
    val argument = parseArgument(node)
    // Unknown defaults to the form that proves nothing.
    val nullTestType = node.int("nulltesttype") ?: PgNodeExpression.NULL_TEST_IS_NULL
    return PgNodeExpression.NullTest(argument = argument, nullTestType = nullTestType)
  }

  private fun parseNextValExpr(node: PgNodeValue.Node): PgNodeExpression.NextValExpr {
    val sequenceOid = node.int("seqid") ?: error("Missing :seqid in NEXTVALEXPR node")
    return PgNodeExpression.NextValExpr(sequenceOid = sequenceOid)
  }

  private fun parseFieldSelect(node: PgNodeValue.Node): PgNodeExpression.FieldSelect {
    val argument = parseArgument(node)
    val fieldNumber = node.int("fieldnum") ?: error("Missing :fieldnum in FIELDSELECT node")
    return PgNodeExpression.FieldSelect(argument = argument, fieldNumber = fieldNumber)
  }

  private fun parseJsonIsPredicate(node: PgNodeValue.Node): PgNodeExpression.JsonIsPredicate {
    val argument = node.node("expr") ?: error("Missing :expr in JSONISPREDICATE node")
    return PgNodeExpression.JsonIsPredicate(argument = parseExpression(argument))
  }

  private fun parseJsonConstructorExpr(node: PgNodeValue.Node): PgNodeExpression.JsonConstructorExpr {
    val type = node.int("type") ?: error("Missing :type in JSONCONSTRUCTOREXPR node")
    return PgNodeExpression.JsonConstructorExpr(
      type = type,
      arguments = parseArguments(node, "args"),
      function = node.node("func")?.let(::parseExpression),
    )
  }

  /**
   * Parses a `JSONVALUEEXPR` — Postgres's wrapper around a JSON-constructor argument needing `FORMAT`-aware
   * coercion — by transparently unwrapping to its `:formatted_expr` child.
   *
   * Without this case a `JSONVALUEEXPR` parses to [PgNodeExpression.Unknown], which
   * [NodeTreeNullabilityAnalyzer.isNonNull] always treats as nullable, so
   * `JSON(a_not_null_column)`/`JSON_SERIALIZE(a_not_null_column)` would be reported nullable
   * regardless of the source column's constraint. `JSON()`'s single argument always wraps;
   * `JSON_SERIALIZE`'s wraps only when its argument is not already `jsonb`; `JSON_SCALAR`'s never does.
   *
   * `:formatted_expr`, not `:raw_expr`, is the value this node contributes to the enclosing
   * expression; Postgres coerces `:raw_expr` through it, typically via a [PgNodeExpression.CoerceViaIo]
   * whose existing strict-propagation rule carries nullability through unchanged.
   *
   * @return [PgNodeExpression.Unknown]`("PARSE_ERROR")` if `:formatted_expr` is absent, so the wrapper is
   *   treated as nullable.
   */
  private fun parseJsonValueExpr(node: PgNodeValue.Node): PgNodeExpression {
    val formattedExpression = node.node("formatted_expr") ?: return PgNodeExpression.Unknown("PARSE_ERROR")
    return parseExpression(formattedExpression)
  }

  private fun parseJsonExpr(node: PgNodeValue.Node): PgNodeExpression.JsonExpr {
    val op = node.int("op") ?: error("Missing :op in JSONEXPR node")
    val argument = node.node("formatted_expr") ?: error("Missing :formatted_expr in JSONEXPR node")
    val onEmpty = node.node("on_empty")
    val onError = node.node("on_error")
    return PgNodeExpression.JsonExpr(
      op = op,
      argument = parseExpression(argument),
      onEmpty = onEmpty?.int("btype") ?: PgNodeExpression.JSON_BEHAVIOR_NULL,
      onEmptyDefault = onEmpty?.node("expr")?.let(::parseExpression),
      onError = onError?.int("btype") ?: PgNodeExpression.JSON_BEHAVIOR_NULL,
      onErrorDefault = onError?.node("expr")?.let(::parseExpression),
    )
  }

  private fun parseXmlExpr(node: PgNodeValue.Node): PgNodeExpression.XmlExpr {
    val op = node.int("op") ?: error("Missing :op in XMLEXPR node")
    return PgNodeExpression.XmlExpr(
      op = op,
      arguments =
      parseArguments(node, "named_args") + parseArguments(node, "args"),
    )
  }

  private fun parseArgument(node: PgNodeValue.Node): PgNodeExpression {
    val argument = node.node("arg") ?: error("Missing :arg in ${node.name} node")
    return parseExpression(argument)
  }

  /** Parses the nodes of the list in [field]; `<>` and a missing field give an empty list. */
  private fun parseArguments(node: PgNodeValue.Node, field: String): List<PgNodeExpression> =
    node.nodes(field).map(::parseExpression)

  /**
   * Parses the expressions in the list in [field], unwrapping a `TARGETENTRY` to its `:expr`.
   *
   * `AGGREF` stores its arguments as `TARGETENTRY` wrappers. A `TARGETENTRY` without `:expr` becomes
   * [PgNodeExpression.Unknown].
   */
  private fun parseTargetEntryExpressions(node: PgNodeValue.Node, field: String): List<PgNodeExpression> =
    node.nodes(field).map { item ->
      if (item.name == "TARGETENTRY") {
        item.node("expr")?.let(::parseExpression) ?: PgNodeExpression.Unknown("TARGETENTRY")
      } else {
        parseExpression(item)
      }
    }
}
