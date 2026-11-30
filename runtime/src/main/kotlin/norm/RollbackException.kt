package norm

/**
 * Signals an explicit rollback from [TransactionScope.rollback]. Not an [Exception], so `catch (e: Exception)` does
 * not intercept it.
 *
 * [Transactable.transactionWithResult] throws it to its caller after rolling back.
 */
public class RollbackException internal constructor() : Throwable()
