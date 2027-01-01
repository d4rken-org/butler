package eu.darken.butler.upgrade.core.billing.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The worker the releases before the entitlement library run, as a fixture for the rollback direction:
 * after a rollback, that code runs whatever the library enqueued. Only the sweep is injected; the input handling,
 * deadline, bound and result mapping are those releases' code.
 */
class LegacyPurchaseAckWorker(
    context: Context,
    params: WorkerParameters,
    private val ensureAllAcknowledged: suspend () -> AckSweepResult,
) : CoroutineWorker(context, params) {

    enum class AckSweepResult { COMPLETE, RETRY, PERMANENT_FAILURE }

    override suspend fun doWork(): Result {
        val expiresAt = inputData.getLong(KEY_EXPIRES_AT, 0L)

        if (!isWorthSweeping(System.currentTimeMillis(), expiresAt)) {
            return Result.failure()
        }

        val sweep = withTimeoutOrNull(SWEEP_TIMEOUT_MS) {
            ensureAllAcknowledged()
        }

        return mapSweep(sweep, System.currentTimeMillis(), expiresAt)
    }

    companion object {
        const val KEY_EXPIRES_AT = "purchase.ack.expiresAt"

        private const val SWEEP_TIMEOUT_MS = 4 * 60 * 1000L

        internal fun isWorthSweeping(now: Long, expiresAt: Long): Boolean =
            expiresAt > 0L && now < expiresAt

        internal fun mapSweep(
            sweep: AckSweepResult?,
            now: Long,
            expiresAt: Long,
        ): Result = when (sweep) {
            AckSweepResult.COMPLETE -> Result.success()
            AckSweepResult.PERMANENT_FAILURE -> Result.failure()
            else -> if (now < expiresAt) Result.retry() else Result.failure()
        }
    }
}
