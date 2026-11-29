package norm.generator.libpgquery

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class RecordingMachineConcurrencyTest {

  @Test
  fun `overlapping records where the first to start finishes first each return only their own texts`() {
    val firstEntered = CountDownLatch(1)
    val secondEntered = CountDownLatch(1)
    val firstReturned = CountDownLatch(1)

    val first = RecordingThread {
      try {
        RecordingMachine.record {
          firstEntered.countDown()
          LibPgQuery.parse("SELECT 1")
          secondEntered.await(BOUND_SECONDS, TimeUnit.SECONDS)
        }
      } finally {
        firstReturned.countDown()
      }
    }
    val second = RecordingThread {
      RecordingMachine.record {
        secondEntered.countDown()
        firstReturned.await(BOUND_SECONDS, TimeUnit.SECONDS)
        LibPgQuery.parse("SELECT 2")
      }
    }

    first.start()
    assertThat(firstEntered.await(BOUND_SECONDS, TimeUnit.SECONDS)).isTrue()
    second.start()
    first.join()
    second.join()

    assertThat(first.failure()).isEqualTo(null)
    assertThat(second.failure()).isEqualTo(null)
    assertThat(first.calls().parseTexts).isEqualTo(listOf("SELECT 1"))
    assertThat(first.calls().scanTexts).isEqualTo(emptyList())
    assertThat(second.calls().parseTexts).isEqualTo(listOf("SELECT 2"))
    assertThat(second.calls().scanTexts).isEqualTo(emptyList())
  }

  private class RecordingThread(private val body: () -> RecordedCalls) {
    private val outcome = AtomicReference<Result<RecordedCalls>?>()
    private val thread = Thread { outcome.set(runCatching(body)) }

    fun start() = thread.start()

    fun join() {
      thread.join(JOIN_MILLISECONDS)
      assertThat(outcome.get()).isNotNull()
    }

    fun failure(): Throwable? = outcome.get()!!.exceptionOrNull()

    fun calls(): RecordedCalls = outcome.get()!!.getOrThrow()
  }

  private companion object {
    /** Covers the wasm instantiation that a second `record` call performs before it can install its instance. */
    const val BOUND_SECONDS = 10L

    const val JOIN_MILLISECONDS = 60_000L
  }
}
