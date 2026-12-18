package example.lake

import kotlin.Int
import kotlin.String
import kotlin.jvm.JvmRecord

/**
 * Maps to the `reading` table.
 */
@JvmRecord
public data class Reading(
  public val id: Int,
  public val `value`: String,
  public val mood: Mood?,
)
