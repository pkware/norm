package example.crud

import kotlin.Long
import kotlin.collections.List
import kotlin.jvm.JvmInline

/**
 * @property value The underlying database value.
 */
@JvmInline
public value class OidSet(
  public val `value`: List<Long?>,
)
