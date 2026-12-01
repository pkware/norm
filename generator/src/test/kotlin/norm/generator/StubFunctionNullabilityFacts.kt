package norm.generator

/**
 * [FunctionNullabilityFacts] that answers `false` for every OID unless the matching constructor
 * lambda says otherwise.
 */
internal class StubFunctionNullabilityFacts(
  private val strict: (Int) -> Boolean = { false },
  private val nonNullInitialValue: (Int) -> Boolean = { false },
  private val alwaysNonNull: (Int) -> Boolean = { false },
  private val neverNullForNonNullInput: (Int) -> Boolean = { false },
  private val lagLeadWithDefault: (Int) -> Boolean = { false },
  private val foldableToConst: (Int) -> Boolean = { false },
  private val nonNullIffFirstArgumentNonNull: (Int) -> Boolean = { false },
) : FunctionNullabilityFacts {
  override fun isStrict(oid: Int): Boolean = strict(oid)

  override fun hasNonNullInitialValue(oid: Int): Boolean = nonNullInitialValue(oid)

  override fun isAlwaysNonNull(oid: Int): Boolean = alwaysNonNull(oid)

  override fun isNeverNullForNonNullInput(oid: Int): Boolean = neverNullForNonNullInput(oid)

  override fun isLagLeadWithDefault(oid: Int): Boolean = lagLeadWithDefault(oid)

  override fun isFoldableToConst(oid: Int): Boolean = foldableToConst(oid)

  override fun isNonNullIffFirstArgumentNonNull(oid: Int): Boolean = nonNullIffFirstArgumentNonNull(oid)
}
