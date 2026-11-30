package norm

/** Runs [cleanup] and adds any failure it throws to this throwable's suppressed list. */
internal inline fun Throwable.suppressFailuresOf(cleanup: () -> Unit) {
  try {
    cleanup()
  } catch (causeOfCleanup: Throwable) {
    addSuppressed(causeOfCleanup)
  }
}
