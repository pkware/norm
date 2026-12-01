package norm.generator

/**
 * Catalog facts keyed by `pg_proc` OID. [NodeTreeNullabilityAnalyzer] and [GroupingSetNullExtension] use them to
 * decide whether an expression can be `null`.
 */
internal interface FunctionNullabilityFacts {
  /**
   * Returns `true` if the function or operator with the given OID is strict (returns
   * `null` when any argument is `null`). Used for [NodeTreeNullabilityAnalyzer.isNonNull] evaluation of
   * [PgNodeExpression.FuncExpr], [PgNodeExpression.OpExpr], [PgNodeExpression.ScalarArrayOpExpr], and
   * [PgNodeExpression.WindowFunc].
   */
  fun isStrict(oid: Int): Boolean

  /**
   * Returns `true` if the aggregate with the given OID has a non-null
   * initial transition value (`agginitval IS NOT NULL` in `pg_aggregate`). Used for
   * [NodeTreeNullabilityAnalyzer.isNonNull] evaluation of [PgNodeExpression.Aggref].
   */
  fun hasNonNullInitialValue(oid: Int): Boolean

  /**
   * Returns `true` for function OIDs that never return `null` for any
   * combination of argument values, including when every argument is `null` (e.g. `concat`, which
   * renders a `null` argument as an empty string) — but only for the ordinary (non-`VARIADIC`)
   * calling form. `concat(VARIADIC arr)` is `null` when `arr` itself is `null` (PostgreSQL 16-18);
   * `isNonNull`'s [PgNodeExpression.FuncExpr] branch checks [PgNodeExpression.FuncExpr.isVariadic]
   * before trusting this fact for that form.
   */
  fun isAlwaysNonNull(oid: Int): Boolean

  /**
   * Returns `true` for function/operator OIDs that are proven total
   * on non-null input — every combination of non-null arguments produces a non-null result (an
   * error is fine; only a silent `null` return disqualifies a candidate). `pg_proc.proisstrict`
   * alone cannot answer this: strict only guarantees NULL-in => NULL-out, never the converse, so
   * this must be checked alongside [isStrict], never as a substitute for it. Verified only for the
   * ordinary, element-wise calling convention: `isNonNull`'s [PgNodeExpression.FuncExpr] branch
   * never consults this fact for a `VARIADIC` call, since the array argument being non-null
   * says nothing about whether an element inside it is.
   */
  fun isNeverNullForNonNullInput(oid: Int): Boolean

  /**
   * Returns `true` for the 3-argument overloads of `lag` and `lead` window
   * functions, which return non-null when both the value and default arguments are non-null.
   */
  fun isLagLeadWithDefault(oid: Int): Boolean

  /**
   * Returns `true` for function/operator OIDs that are IMMUTABLE and not
   * set-returning (`pg_proc.provolatile = 'i' AND NOT proretset`).
   */
  fun isFoldableToConst(oid: Int): Boolean

  /**
   * Returns `true` for function OIDs that are non-null if and
   * only if their first argument is non-null, regardless of any other argument's nullability, in
   * the ordinary (non-`VARIADIC`) calling form — used for [NodeTreeNullabilityAnalyzer.isNonNull]
   * evaluation of [PgNodeExpression.FuncExpr] when [PgNodeExpression.FuncExpr.isVariadic] is `false`. Backs
   * `concat_ws`: its first argument is the separator, and `concat_ws(null, 'x', 'y')` is `null`
   * even though the later, individually-null-tolerant arguments are non-null (PostgreSQL 16-18).
   * `concat_ws(',', VARIADIC arr)` is a different case this fact's guarantee does not cover:
   * it is `null` when `arr` itself is `null` even though the literal separator is non-null (the
   * same holds on PostgreSQL 16-18).
   */
  fun isNonNullIffFirstArgumentNonNull(oid: Int): Boolean
}
