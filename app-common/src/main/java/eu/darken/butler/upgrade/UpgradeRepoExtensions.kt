package eu.darken.butler.upgrade

import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private val TAG = logTag("Upgrade", "Repo", "Extensions")

internal val FIRST_ANSWER_TIMEOUT = 2.seconds

/**
 * Whether a Pro gate lets this state through. Unknown, loading and failed lookups get the benefit
 * of the doubt; only [UpgradeRepo.Info.isConfirmedNotPro] applies the free behaviour. A paying user
 * losing a feature is worse than a free user rarely getting one.
 */
val UpgradeRepo.Info.hasProAccess: Boolean
    get() = !isConfirmedNotPro

/**
 * The Pro check for every gate, UI and runtime alike. Answers from the current state without
 * waiting for billing: an unsettled state already counts as Pro. A repo that has not answered at
 * all is unknown too, so it only gets [FIRST_ANSWER_TIMEOUT] for its first local read.
 */
suspend fun UpgradeRepo.hasProAccess(): Boolean = try {
    withTimeoutOrNull(FIRST_ANSWER_TIMEOUT) { upgradeInfo.first() }?.hasProAccess ?: true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    log(TAG, WARN) { "hasProAccess() failed, allowing: ${e.asLog()}" }
    true
}
