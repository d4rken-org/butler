package eu.darken.butler.upgrade

import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

private val TAG = logTag("Upgrade", "Repo", "Extensions")

/**
 * Whether a Pro gate lets this state through. Unknown, loading and failed lookups get the benefit
 * of the doubt; only [UpgradeRepo.Info.isConfirmedNotPro] applies the free behaviour. A paying user
 * losing a feature is worse than a free user rarely getting one.
 */
val UpgradeRepo.Info.hasProAccess: Boolean
    get() = !isConfirmedNotPro

/**
 * The Pro check for every gate, UI and runtime alike. Answers from the current state without
 * waiting for billing: an unsettled state already counts as Pro.
 */
suspend fun UpgradeRepo.hasProAccess(): Boolean = try {
    upgradeInfo.first().hasProAccess
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    log(TAG, WARN) { "hasProAccess() failed, allowing: ${e.asLog()}" }
    true
}
