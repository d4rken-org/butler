package eu.darken.butler.upgrade.core

import dagger.Lazy
import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.main.core.CurriculumVitae
import eu.darken.butler.upgrade.UpgradeDiagnostics
import eu.darken.entitlement.play.PlayBilling
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reports the entitlement library's state and the lifetime Pro-state history into the debug log header. The two
 * reads are bounded and caught separately, so a failure of one keeps the other's evidence.
 */
@Singleton
class UpgradeDiagnosticsGplay @Inject constructor(
    private val billing: Lazy<PlayBilling>,
    private val curriculumVitae: CurriculumVitae,
) : UpgradeDiagnostics {

    // Test seam: the bounded reads run on real dispatchers, so a virtual-time test cannot advance them.
    internal var timeoutMs: Long = TIMEOUT_MS

    override suspend fun debugInfo(): String {
        val billingInfo = bounded("Billing") { billing.get().diagnostics() }
        val history = bounded("Pro history") { curriculumVitae.proHistory().toString() }
        return "Billing($billingInfo), ProHistory=$history"
    }

    private suspend fun bounded(what: String, read: suspend () -> String): String = try {
        withTimeoutOrNull(timeoutMs) { read() } ?: run {
            log(TAG, WARN) { "$what timed out after ${timeoutMs}ms" }
            "unavailable"
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log(TAG, WARN) { "$what unavailable: ${e.asLog()}" }
        "unavailable"
    }

    companion object {
        private const val TIMEOUT_MS = 2_000L
        private val TAG = logTag("Upgrade", "Gplay", "Diagnostics")
    }
}
