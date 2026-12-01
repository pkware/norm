package norm.generator

import assertk.assertFailure
import assertk.assertions.hasMessage
import assertk.assertions.isInstanceOf
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource

class QuerySignaturesTest {

  @ParameterizedTest
  @EnumSource(Command::class, names = ["ONE", "MANY"])
  fun `a row-returning command on a statement without result columns is rejected`(command: Command) {
    val statement = createStatement("CALL my_procedure();", cmd = command)

    assertFailure { sqlFunction(statement) }
      .isInstanceOf(IllegalArgumentException::class)
      .hasMessage("A DML statement marked as $command doesn't return anything")
  }
}
