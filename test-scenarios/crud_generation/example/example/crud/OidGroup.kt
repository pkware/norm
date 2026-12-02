package example.crud

import kotlin.Int
import kotlin.jvm.JvmRecord

/**
 * Maps to the `oid_group` table.
 */
@JvmRecord
public data class OidGroup(
  public val id: Int,
  public val required_oids: OidSet,
  public val optional_oids: OidSet?,
)
