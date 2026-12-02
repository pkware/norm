package norm.e2e

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import example.crud.OidSet
import example.crud.PostgresQueries
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

/**
 * End-to-end coverage for `CREATE DOMAIN oid_set AS OID[]`, against the `oid_group` table in
 * `test-scenarios/crud_generation/schema.sql`.
 */
class OidSetDomainE2ETest : PostgresTestBase() {

  private lateinit var queries: PostgresQueries

  override fun schemaFile(): File = projectRoot.resolve("test-scenarios/crud_generation/schema.sql")

  @BeforeEach
  fun setupQueries() {
    queries = PostgresQueries(connectionProvider)
  }

  @Test
  fun `insert and read back an oid_set value, including the unsigned oid maximum and a null element`() {
    // 4_294_967_295 is the largest oid. It exceeds Int.MAX_VALUE, so it only survives a Long read.
    val requiredOids = OidSet(listOf(1L, null, 4_294_967_295L))

    val id = queries.insertOidGroup(requiredOids, optional_oids = null)

    val stored = queries.findOidGroupById(id).list().single()
    assertThat(stored.required_oids).isEqualTo(requiredOids)
    assertThat(stored.optional_oids).isNull()
  }

  @Test
  fun `reading the same row twice produces equal values`() {
    val id = queries.insertOidGroup(OidSet(listOf(1L, null)), OidSet(listOf(2L, 3L)))

    val firstRead = queries.findOidGroupById(id).list().single()
    val secondRead = queries.findOidGroupById(id).list().single()

    assertThat(firstRead).isEqualTo(secondRead)
  }
}
