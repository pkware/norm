package norm.generator

import org.postgresql.util.PSQLWarning
import java.sql.Connection
import java.sql.ParameterMetaData
import java.sql.SQLException
import java.sql.SQLWarning

/**
 * A `CALL` statement after PostgreSQL's parse analysis resolved the procedure.
 *
 * @property functionOid the `pg_proc.oid` of the procedure PostgreSQL resolved.
 * @property inputArguments the expressions passed for the `IN`, `INOUT` and `VARIADIC` arguments, in declaration order
 *   with omitted defaults filled in. A `VARIADIC` argument is one array expression.
 * @property outputArguments the expressions in the `OUT` and `INOUT` slots, in declaration order.
 */
internal class CallTree(
  val functionOid: Long,
  val inputArguments: List<PgNodeValue.Node>,
  val outputArguments: List<PgNodeValue.Node>,
)

/**
 * Reads the `CALLSTMT` node from the text PostgreSQL logs under `debug_print_parse`.
 *
 * PostgreSQL wraps the text at 78 bytes (`format_node_dump` in `print.c`). A break is ambiguous when the line before
 * it has no space after its first character and is at least 78 bytes long in UTF-8. PostgreSQL either dropped a
 * space there or cut a token, for example between a backslash and the character it escapes. Every combination of the
 * two joins at the ambiguous breaks is read. A reading counts when it yields a `CALLSTMT` with a `funcid`.
 *
 * @param parseTreeDetail the detail of the `parse tree:` message, as [ParseTreeCapture] returns it.
 * @return the call every counting reading yields. Readings agree when they have the same `funcid` and each argument
 *   holds the same placeholders and is, or is not, a placeholder itself.
 * @throws IllegalArgumentException if no reading counts, the counting readings disagree, or the text has more than
 *   [MAX_AMBIGUOUS_BREAKS] ambiguous breaks.
 */
@Throws(IllegalArgumentException::class)
internal fun readCallTree(parseTreeDetail: String): CallTree {
  val lines = parseTreeDetail.removeSuffix("\n").split('\n')
  val ambiguousBreaks = lines.indices.filter { it < lines.lastIndex && isAmbiguousBreak(lines[it]) }
  require(ambiguousBreaks.size <= MAX_AMBIGUOUS_BREAKS) {
    "The parse tree has ${ambiguousBreaks.size} ambiguous line breaks, more than $MAX_AMBIGUOUS_BREAKS"
  }
  val readings = (0 until (1 shl ambiguousBreaks.size)).mapNotNull { cutBreaks ->
    readingOf(joinLines(lines, ambiguousBreaks, cutBreaks))
  }
  require(readings.isNotEmpty()) { "No reading of the parse tree yields a CALLSTMT with a funcid" }
  require(readings.map { it.shape() }.distinct().size == 1) { "The readings of the parse tree disagree" }
  return readings.first()
}

/**
 * The most ambiguous line breaks [readCallTree] accepts. A tree with `n` of them is read `2^n` times, so the limit
 * bounds the work at 4,096 parses of one tree.
 */
internal const val MAX_AMBIGUOUS_BREAKS = 12

private fun isAmbiguousBreak(line: String): Boolean =
  ' ' !in line.substring(1) && line.toByteArray(Charsets.UTF_8).size >= DUMP_LINE_LENGTH

/** The `LINELEN` of `format_node_dump` in `src/backend/nodes/print.c`, the same in PostgreSQL 16 to 18. */
private const val DUMP_LINE_LENGTH = 78

/** Joins [lines], dropping nothing at the ambiguous break with ordinal `n` when bit `n` of [cutBreaks] is set. */
private fun joinLines(lines: List<String>, ambiguousBreaks: List<Int>, cutBreaks: Int): String = buildString {
  for ((index, line) in lines.withIndex()) {
    append(line)
    if (index == lines.lastIndex) break
    val ordinal = ambiguousBreaks.indexOf(index)
    if (ordinal < 0 || cutBreaks and (1 shl ordinal) == 0) append(' ')
  }
}

private fun readingOf(text: String): CallTree? {
  val root = try {
    parsePgNodeValue(text)
  } catch (_: IllegalArgumentException) {
    return null
  }
  val callNode = root.nodesTopDown().firstOrNull { it.name == "CALLSTMT" } ?: return null
  val function = callNode.node("funcexpr") ?: return null
  val functionOid = function.atom("funcid")?.toLongOrNull() ?: return null
  return CallTree(functionOid, function.nodes("args"), callNode.nodes("outargs"))
}

private data class ArgumentShape(val placeholders: Set<Int>, val isPlaceholder: Boolean)

private fun CallTree.shape(): List<Any> = listOf(functionOid) +
  (inputArguments + outputArguments).map { ArgumentShape(it.placeholderNumbers(), it.name == "PARAM") } +
  inputArguments.size

/** Returns the numbers of the `?` placeholders ([ParamKind.EXTERNAL] parameters) used in this expression. */
internal fun PgNodeValue.Node.placeholderNumbers(): Set<Int> = nodesTopDown()
  .filter { it.name == "PARAM" && it.int("paramkind") == ParamKind.EXTERNAL }
  .mapNotNullTo(sortedSetOf()) { it.int("paramid") }

/**
 * Prepares statements while the server sends each statement's parse tree to the client as a notice.
 *
 * @property connection an open connection to PostgreSQL that is not used by another thread during a call.
 */
internal class ParseTreeCapture(private val connection: Connection) {

  /**
   * The outcome of [prepare].
   *
   * @property value what the reader of the parameter metadata returned.
   * @property parseTreeDetail the text of the logged parse tree, `null` when PostgreSQL sent none.
   */
  class Result<T>(val value: T, val parseTreeDetail: String?)

  /**
   * Prepares [sql] without executing it and returns the parse tree PostgreSQL logged for it.
   *
   * [readParameters] receives the statement's parameter metadata while the statement is open, and its result is
   * returned with the tree.
   *
   * The session settings `debug_print_parse`, `debug_pretty_print` and `client_min_messages` are changed for the
   * duration of the call. They hold their earlier values afterwards, also when preparing fails.
   *
   * @throws SQLException if PostgreSQL rejects [sql]. A failure to restore the settings is added to the exception
   *   that ended the call as suppressed.
   */
  @Throws(SQLException::class)
  fun <T> prepare(sql: String, readParameters: (ParameterMetaData) -> T): Result<T> {
    val earlierValues = readSettings()
    writeSettings(CAPTURE_VALUES)
    var rejection: SQLException? = null
    try {
      return connection.prepareStatement(sql).use { statement ->
        val value = readParameters(statement.parameterMetaData)
        Result(value, parseTreeDetailOf(statement.warnings))
      }
    } catch (failure: SQLException) {
      rejection = failure
      throw failure
    } finally {
      restoreSettings(earlierValues, rejection)
    }
  }

  private fun restoreSettings(values: List<String>, rejection: SQLException?) {
    try {
      writeSettings(values)
    } catch (restoreFailure: SQLException) {
      if (rejection == null) throw restoreFailure
      rejection.addSuppressed(restoreFailure)
    }
  }

  private fun parseTreeDetailOf(firstWarning: SQLWarning?): String? = generateSequence(firstWarning) { it.nextWarning }
    .filterIsInstance<PSQLWarning>()
    .firstOrNull { it.message == PARSE_TREE_MESSAGE }
    ?.serverErrorMessage
    ?.detail

  private fun readSettings(): List<String> {
    val values = mutableListOf<String>()
    connection.query(
      "SELECT current_setting('debug_print_parse'), current_setting('debug_pretty_print'), " +
        "current_setting('client_min_messages')",
    ) { resultSet -> repeat(CAPTURE_VALUES.size) { values += resultSet.getString(it + 1) } }
    return values
  }

  private fun writeSettings(values: List<String>) {
    connection.query(
      "SELECT set_config('debug_print_parse', ?, false), set_config('debug_pretty_print', ?, false), " +
        "set_config('client_min_messages', ?, false)",
      *values.toTypedArray(),
    ) { }
  }

  private companion object {
    /** The title of the notice that `debug_print_parse` produces. */
    const val PARSE_TREE_MESSAGE = "parse tree:"

    /** The values of `debug_print_parse`, `debug_pretty_print` and `client_min_messages`, in that order. */
    val CAPTURE_VALUES = listOf("on", "off", "log")
  }
}
