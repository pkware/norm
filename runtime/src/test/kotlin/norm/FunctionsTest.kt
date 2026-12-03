package norm

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isSameInstanceAs
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

class FunctionsTest {

  @Nested
  inner class InputValue {

    @Test
    fun `returns the input unchanged`() {
      val input = "test"

      val result = inputValue(input)

      assertThat(result).isSameInstanceAs(input)
    }

    @Test
    fun `works with nullable values`() {
      val input: String? = null

      val result = inputValue(input)

      assertThat(result).isEqualTo(null)
    }
  }
}
