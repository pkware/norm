package example.crud

import kotlin.Array
import kotlin.Long
import norm.ColumnAdapter

public class OidSetAdapter : ColumnAdapter<OidSet, Array<Long?>> {
  override fun decode(databaseValue: Array<Long?>): OidSet = OidSet(databaseValue.asList())

  override fun encode(`value`: OidSet): Array<Long?> = value.value.toTypedArray()
}
