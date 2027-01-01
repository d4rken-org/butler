package eu.darken.butler.upgrade.core.billing.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import eu.darken.butler.common.debug.logging.Logging.Priority.INFO
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.entitlement.play.PlayBilling

/**
 * The acknowledgement safety net the entitlement library enqueues. WorkManager persists this class's name with each
 * request, so the package and name must stay stable (pinned by PurchaseAckWorkerCompatTest and
 * PurchaseAckRollbackCompatTest).
 */
@HiltWorker
class PurchaseAckWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val billing: PlayBilling,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        log(TAG) { "doWork(): attempt=$runAttemptCount" }
        return billing.runAckWork(inputData, runAttemptCount).also {
            log(TAG, INFO) { "doWork(): $it" }
        }
    }

    companion object {
        val TAG: String = logTag("Upgrade", "Gplay", "Billing", "AckWorker")
    }
}
