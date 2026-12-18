package example.lake

import java.sql.SQLException
import kotlin.Any
import kotlin.Long
import kotlin.jvm.Throws
import norm.Transactable
import norm.inputValue

public interface TestQueries : Transactable {
  /**
   * ```sql
   * SELECT count(*) FROM reading
   * ```
   */
  @Throws(SQLException::class)
  public fun <T : Any> countReadings(mapper: (count: Long) -> T): T

  /**
   * ```sql
   * SELECT count(*) FROM reading
   * ```
   */
  @Throws(SQLException::class)
  public fun countReadings(): Long = countReadings(::inputValue)
}
