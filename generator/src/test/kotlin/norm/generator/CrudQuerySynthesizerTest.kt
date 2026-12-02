package norm.generator

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.extracting
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isNotEmpty
import assertk.assertions.isNull
import assertk.assertions.none
import org.junit.jupiter.api.Test

class CrudQuerySynthesizerTest {

  @Test
  fun `generates all CRUD methods for table with serial PK`() {
    val table = table(
      "author",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
      column("bio", "text"),
      column("created_at", "timestamptz", notNull = true, hasDefault = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    assertThat(queries).extracting(ParsedQuery::name).containsExactly(
      "insertAuthor",
      "findAuthorById",
      "existsAuthorById",
      "deleteAuthorById",
      "findAllAuthor",
      "countAuthor",
      "deleteAllAuthor",
    )
  }

  @Test
  fun `insert excludes auto-increment and generated columns`() {
    val table = table(
      "product",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
      column("price", "numeric", notNull = true),
      column("total", "numeric", isGenerated = true),
    )
    val catalog = catalog(table)

    val insert = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "insertProduct" }

    assertThat(insert.sql).isEqualTo("INSERT INTO product (name, price) VALUES (?, ?) RETURNING id, total")
    assertThat(insert.command).isEqualTo(Command.ONE)
    assertThat(insert.synthesizedInsert?.overridableDefaultParameterPositions).isEqualTo(emptySet<Int>())
  }

  @Test
  fun `insert includes overridable-default columns in VALUES after required columns and records their positions`() {
    val table = table(
      "author",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
      column("bio", "text"),
      column("created_at", "timestamptz", notNull = true, hasDefault = true),
    )
    val catalog = catalog(table)

    val insert = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "insertAuthor" }

    assertThat(insert.sql)
      .isEqualTo("INSERT INTO author (name, bio, created_at) VALUES (?, ?, ?) RETURNING id, created_at")
    assertThat(insert.command).isEqualTo(Command.ONE)
    assertThat(insert.synthesizedInsert?.overridableDefaultParameterPositions).isEqualTo(setOf(3))
  }

  @Test
  fun `only the insert carries synthesizedInsert, with the pre-RETURNING text as its batchSql`() {
    val table = table(
      "author",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
      column("bio", "text"),
      column("created_at", "timestamptz", notNull = true, hasDefault = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)
    val byName = queries.associateBy { it.name }

    assertThat(byName.getValue("insertAuthor").synthesizedInsert?.batchSql)
      .isEqualTo("INSERT INTO author (name, bio, created_at) VALUES (?, ?, ?)")
    assertThat(byName.getValue("findAuthorById").synthesizedInsert).isNull()
    assertThat(byName.getValue("existsAuthorById").synthesizedInsert).isNull()
    assertThat(byName.getValue("deleteAuthorById").synthesizedInsert).isNull()
    assertThat(byName.getValue("findAllAuthor").synthesizedInsert).isNull()
    assertThat(byName.getValue("countAuthor").synthesizedInsert).isNull()
    assertThat(byName.getValue("deleteAllAuthor").synthesizedInsert).isNull()
  }

  @Test
  fun `synthesizedInsert has no batchSql for an exec insert`() {
    val table = table(
      "order_item",
      column("order_id", "int4", notNull = true, isPrimaryKey = true),
      column("item_id", "int4", notNull = true, isPrimaryKey = true),
      column("quantity", "int4", notNull = true),
    )
    val catalog = catalog(table)

    val insert = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "insertOrderItem" }

    assertThat(insert.synthesizedInsert)
      .isEqualTo(SynthesizedInsert(batchSql = null, overridableDefaultParameterPositions = emptySet()))
  }

  @Test
  fun `batchSql is not truncated by a required column named with a literal RETURNING separator`() {
    // The quoted column name puts " RETURNING " in the column list, ahead of the real RETURNING clause.
    val table = table(
      "t",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("a RETURNING b", "text", notNull = true),
    )
    val catalog = catalog(table)
    val quoter = { identifier: String ->
      if (identifier.matches(Regex("[a-z_][a-z0-9_\$]*"))) identifier else "\"$identifier\""
    }

    val insert = CrudQuerySynthesizer.synthesize(catalog, quoter).first { it.name == "insertT" }

    val batchSql = insert.synthesizedInsert?.batchSql
    assertThat(batchSql).isEqualTo("""INSERT INTO t ("a RETURNING b") VALUES (?)""")
    assertThat(insert.sql).isEqualTo(batchSql + " RETURNING id")
  }

  @Test
  fun `insert marks a nullable column with a default as overridable`() {
    val table = table(
      "session",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("token", "text", notNull = true),
      column("expires_at", "timestamptz", hasDefault = true),
    )
    val catalog = catalog(table)

    val insert = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "insertSession" }

    assertThat(insert.sql)
      .isEqualTo("INSERT INTO session (token, expires_at) VALUES (?, ?) RETURNING id, expires_at")
    assertThat(insert.synthesizedInsert?.overridableDefaultParameterPositions).isEqualTo(setOf(2))
  }

  @Test
  fun `insert uses exec when no columns are excluded`() {
    val table = table(
      "order_item",
      column("order_id", "int4", notNull = true, isPrimaryKey = true),
      column("item_id", "int4", notNull = true, isPrimaryKey = true),
      column("quantity", "int4", notNull = true),
    )
    val catalog = catalog(table)

    val insert = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "insertOrderItem" }

    assertThat(insert.sql).isEqualTo("INSERT INTO order_item (order_id, item_id, quantity) VALUES (?, ?, ?)")
    assertThat(insert.command).isEqualTo(Command.EXEC)
  }

  @Test
  fun `skips insert when every column is auto-increment or generated`() {
    val table = table(
      "auto_table",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("total", "numeric", isGenerated = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    assertThat(queries.map { it.name }).none { it.isEqualTo("insertAutoTable") }
  }

  @Test
  fun `generates insert with all-optional parameters when every non-auto-increment column has a default`() {
    val table = table(
      "all_default",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("created_at", "timestamptz", notNull = true, hasDefault = true),
      column("status", "text", notNull = true, hasDefault = true),
    )
    val catalog = catalog(table)

    val insert = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "insertAllDefault" }

    assertThat(insert.sql)
      .isEqualTo("INSERT INTO all_default (created_at, status) VALUES (?, ?) RETURNING id, created_at, status")
    assertThat(insert.command).isEqualTo(Command.ONE)
    assertThat(insert.synthesizedInsert?.overridableDefaultParameterPositions).isEqualTo(setOf(1, 2))
  }

  @Test
  fun `generates composite PK methods with multiple parameters`() {
    val table = table(
      "order_item",
      column("order_id", "int4", notNull = true, isPrimaryKey = true),
      column("item_id", "int4", notNull = true, isPrimaryKey = true),
      column("quantity", "int4", notNull = true),
    )
    val catalog = catalog(table)

    val findById = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "findOrderItemByOrderIdAndItemId" }

    assertThat(findById.sql).isEqualTo("SELECT * FROM order_item WHERE order_id = ? AND item_id = ?")
    assertThat(findById.command).isEqualTo(Command.MANY)
  }

  @Test
  fun `skips PK-dependent methods when table has no PK`() {
    val table = table(
      "audit_log",
      column("message", "text", notNull = true),
      column("logged_at", "timestamptz", notNull = true, hasDefault = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    assertThat(queries).extracting(ParsedQuery::name).containsExactly(
      "insertAuditLog",
      "findAllAuditLog",
      "countAuditLog",
      "deleteAllAuditLog",
    )
  }

  @Test
  fun `skips views entirely`() {
    val view = Table(
      rel = Identifier(name = "author_names", schema = "public"),
      columns = listOf(column("id", "int4", notNull = true, isPrimaryKey = true)),
      isView = true,
    )
    val catalog = catalog(view)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    assertThat(queries).isEmpty()
  }

  @Test
  fun `handles snake_case table names`() {
    val table = table(
      "order_item",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    assertThat(queries).extracting(ParsedQuery::name).isNotEmpty()
    assertThat(queries.first { it.name.startsWith("find") && it.name.endsWith("ById") }.name)
      .isEqualTo("findOrderItemById")
  }

  @Test
  fun `qualifies table name for non-public schemas`() {
    val table = Table(
      rel = Identifier(name = "event", schema = "analytics"),
      columns = listOf(
        column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
        column("data", "text", notNull = true),
      ),
    )
    val catalog = Catalog(
      schemas = listOf(Schema(name = "analytics", tables = listOf(table))),
    )

    val findAll = CrudQuerySynthesizer.synthesize(catalog).first { it.name == "findAllEvent" }

    assertThat(findAll.sql).isEqualTo("SELECT * FROM analytics.event")
  }

  @Test
  fun `synthesizeAndMerge gives user queries priority over synthetic ones`() {
    val table = table(
      "author",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
    )
    val catalog = catalog(table)
    val userFindAll = ParsedQuery(
      name = "findAllAuthor",
      command = Command.MANY,
      sql = "SELECT name FROM author",
      comments = emptyList(),
    )

    val merged = CrudQuerySynthesizer.synthesizeAndMerge(catalog, listOf(userFindAll))

    // User query appears first and is kept; synthetic findAllAuthor is discarded
    assertThat(merged.first { it.name == "findAllAuthor" }.sql).isEqualTo("SELECT name FROM author")
    // Only one findAllAuthor in the list
    assertThat(merged.count { it.name == "findAllAuthor" }).isEqualTo(1)
    // Other CRUD methods are still present
    assertThat(merged.map { it.name }).containsExactly(
      "findAllAuthor",
      "insertAuthor",
      "findAuthorById",
      "existsAuthorById",
      "deleteAuthorById",
      "countAuthor",
      "deleteAllAuthor",
    )
  }

  @Test
  fun `quoteIdentifier is applied to table name in all SQL positions`() {
    val table = table(
      "user",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
    )
    val catalog = catalog(table)
    val quoter = quoteOnly("user")

    val queries = CrudQuerySynthesizer.synthesize(catalog, quoter)
    val byName = queries.associateBy { it.name }

    assertThat(byName.getValue("insertUser").sql)
      .isEqualTo("""INSERT INTO "user" (name) VALUES (?) RETURNING id""")
    assertThat(byName.getValue("findUserById").sql)
      .isEqualTo("""SELECT * FROM "user" WHERE id = ?""")
    assertThat(byName.getValue("existsUserById").sql)
      .isEqualTo("""SELECT EXISTS(SELECT 1 FROM "user" WHERE id = ?)""")
    assertThat(byName.getValue("deleteUserById").sql)
      .isEqualTo("""DELETE FROM "user" WHERE id = ?""")
    assertThat(byName.getValue("findAllUser").sql)
      .isEqualTo("""SELECT * FROM "user"""")
    assertThat(byName.getValue("countUser").sql)
      .isEqualTo("""SELECT COUNT(*) FROM "user"""")
    assertThat(byName.getValue("deleteAllUser").sql)
      .isEqualTo("""DELETE FROM "user"""")
  }

  @Test
  fun `quoteIdentifier is applied to column names`() {
    val table = table(
      "setting",
      column("key", "text", notNull = true, isPrimaryKey = true),
      column("value", "text", notNull = true),
    )
    val catalog = catalog(table)
    val quoter = quoteOnly("key", "value")

    val queries = CrudQuerySynthesizer.synthesize(catalog, quoter)
    val byName = queries.associateBy { it.name }

    assertThat(byName.getValue("insertSetting").sql)
      .isEqualTo("""INSERT INTO setting ("key", "value") VALUES (?, ?)""")
    assertThat(byName.getValue("findSettingByKey").sql)
      .isEqualTo("""SELECT * FROM setting WHERE "key" = ?""")
    assertThat(byName.getValue("deleteSettingByKey").sql)
      .isEqualTo("""DELETE FROM setting WHERE "key" = ?""")
  }

  @Test
  fun `quoteIdentifier is applied to RETURNING column names`() {
    val table = table(
      "task",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("desc", "text", notNull = true),
      column("default", "text", notNull = true, hasDefault = true),
    )
    val catalog = catalog(table)
    val quoter = quoteOnly("desc", "default")

    val insert = CrudQuerySynthesizer.synthesize(catalog, quoter).first { it.name == "insertTask" }

    assertThat(insert.sql)
      .isEqualTo("""INSERT INTO task ("desc", "default") VALUES (?, ?) RETURNING id, "default"""")
  }

  @Test
  fun `quoteIdentifier is applied to schema-qualified table name parts independently`() {
    val table = Table(
      rel = Identifier(name = "order", schema = "select"),
      columns = listOf(
        column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
        column("item", "text", notNull = true),
      ),
    )
    val catalog = Catalog(
      schemas = listOf(Schema(name = "select", tables = listOf(table))),
    )
    val quoter = quoteOnly("select", "order")

    val findAll = CrudQuerySynthesizer.synthesize(catalog, quoter).first { it.name == "findAllOrder" }

    assertThat(findAll.sql).isEqualTo("""SELECT * FROM "select"."order"""")
  }

  @Test
  fun `synthesizeAndMerge passes quoteIdentifier through to synthesize`() {
    val table = table(
      "user",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("name", "text", notNull = true),
    )
    val catalog = catalog(table)
    val quoter = quoteOnly("user")

    val merged = CrudQuerySynthesizer.synthesizeAndMerge(catalog, emptyList(), quoter)

    assertThat(merged.first { it.name == "findAllUser" }.sql)
      .isEqualTo("""SELECT * FROM "user"""")
  }

  @Test
  fun `uses actual PK column name in method suffix`() {
    val table = table(
      "setting",
      column("key", "text", notNull = true, isPrimaryKey = true),
      column("value", "text", notNull = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    assertThat(queries).extracting(ParsedQuery::name).containsExactly(
      "insertSetting",
      "findSettingByKey",
      "existsSettingByKey",
      "deleteSettingByKey",
      "findAllSetting",
      "countSetting",
      "deleteAllSetting",
    )
  }

  @Test
  fun `uses all PK column names joined with And for composite keys`() {
    val table = table(
      "order_item",
      column("order_id", "int4", notNull = true, isPrimaryKey = true),
      column("item_id", "int4", notNull = true, isPrimaryKey = true),
      column("quantity", "int4", notNull = true),
    )
    val catalog = catalog(table)

    val queries = CrudQuerySynthesizer.synthesize(catalog)

    val findByPk = queries.first { it.name.startsWith("findOrderItem") && it.name != "findAllOrderItem" }
    assertThat(findByPk.name).isEqualTo("findOrderItemByOrderIdAndItemId")
    assertThat(findByPk.sql).isEqualTo("SELECT * FROM order_item WHERE order_id = ? AND item_id = ?")

    val existsByPk = queries.first { it.name.startsWith("existsOrderItem") }
    assertThat(existsByPk.name).isEqualTo("existsOrderItemByOrderIdAndItemId")

    val deleteByPk = queries.first { it.name.startsWith("deleteOrderItem") && it.name != "deleteAllOrderItem" }
    assertThat(deleteByPk.name).isEqualTo("deleteOrderItemByOrderIdAndItemId")
  }

  @Test
  fun `converts snake_case PK column name to camelCase in suffix`() {
    val table = table(
      "event",
      column("event_type_id", "int4", notNull = true, isPrimaryKey = true),
      column("data", "text", notNull = true),
    )
    val catalog = catalog(table)

    val findByPk = CrudQuerySynthesizer.synthesize(catalog)
      .first { it.name.startsWith("findEvent") && it.name != "findAllEvent" }

    assertThat(findByPk.name).isEqualTo("findEventByEventTypeId")
  }

  @Test
  fun `quoted, mixed-case, and space-containing column names are correctly quoted in every synthesized statement`() {
    // test-scenarios/comments/schema.sql's "tq" table (this is the same shape) covers reading these
    // columns back via a hand-written query, but CrudQuerySynthesizer building SQL that writes to
    // them is a different surface with no coverage of its own — this table has no PK-dependent CRUD
    // method whose own name would need to embed the quoted names (its PK is the plain "id"), so
    // only the raw SQL text below actually exercises the quoting.
    val table = table(
      "tq",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("Foo", "text", notNull = true),
      column("My Col", "text"),
    )
    val catalog = catalog(table)
    // Mirrors quoteSqlIdentifierIfNeeded's real policy (quotes any character outside
    // "[a-z_][a-z0-9_$]*", which "Foo"'s uppercase "F" and "My Col"'s space both are) without
    // needing a live connection just to fetch the (here, irrelevant) reserved-word set.
    val quoter = { identifier: String ->
      if (identifier.matches(Regex("[a-z_][a-z0-9_\$]*"))) identifier else "\"$identifier\""
    }

    val queries = CrudQuerySynthesizer.synthesize(catalog, quoter)
    val byName = queries.associateBy { it.name }

    assertThat(byName.getValue("insertTq").sql)
      .isEqualTo("""INSERT INTO tq ("Foo", "My Col") VALUES (?, ?) RETURNING id""")
    assertThat(byName.getValue("findAllTq").sql).isEqualTo("SELECT * FROM tq")
    assertThat(byName.getValue("countTq").sql).isEqualTo("SELECT COUNT(*) FROM tq")
    assertThat(byName.getValue("deleteAllTq").sql).isEqualTo("DELETE FROM tq")
  }

  @Test
  fun `a column name containing a backtick generates SQL against the real column, not a folded one`() {
    // Column.name stays the real database identifier, so the generated SQL references the column
    // "a`b" and not a rewritten name.
    val table = table(
      "bt",
      column("id", "int4", notNull = true, isPrimaryKey = true, isAutoIncrement = true),
      column("a`b", "text", notNull = true),
    )
    val catalog = catalog(table)
    val quoter = quoteOnly("a`b")

    val insert = CrudQuerySynthesizer.synthesize(catalog, quoter).first { it.name == "insertBt" }

    assertThat(insert.sql).isEqualTo("""INSERT INTO bt ("a`b") VALUES (?) RETURNING id""")
  }

  /**
   * Returns a quoting function that only quotes identifiers in [words], leaving everything else
   * unquoted. This simulates the behavior of [JdbcAnalyzer.buildIdentifierQuoter] without
   * needing a live database connection.
   */
  private fun quoteOnly(vararg words: String): (String) -> String {
    val wordSet = words.toSet()
    return { identifier -> if (identifier in wordSet) "\"$identifier\"" else identifier }
  }

  private fun column(
    name: String,
    typeName: String,
    notNull: Boolean = false,
    isPrimaryKey: Boolean = false,
    isAutoIncrement: Boolean = false,
    hasDefault: Boolean = false,
    isGenerated: Boolean = false,
  ) = Column(
    name = name,
    notNull = notNull,
    type = Identifier(name = typeName),
    table = Identifier(name = ""),
    originalName = name,
    isPrimaryKey = isPrimaryKey,
    isAutoIncrement = isAutoIncrement,
    hasDefault = hasDefault,
    isGenerated = isGenerated,
  )

  private fun table(name: String, vararg columns: Column) = Table(
    rel = Identifier(name = name, schema = "public"),
    columns = columns.toList(),
  )

  private fun catalog(vararg tables: Table) = Catalog(
    schemas = listOf(Schema(name = "public", tables = tables.toList())),
  )
}
