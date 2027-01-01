package eu.darken.butler.upgrade.core

import android.os.Handler
import android.os.Looper
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.ProBasis
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.ProDisplay
import eu.darken.entitlement.ProGate
import eu.darken.entitlement.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The FOSS flavor's [ProDisplay] and [ProGate] over the unlock record:
 * - nothing read yet: Loading, `decide()` waits up to [DECISION_DEADLINE_MS]
 * - record (or last known Pro) present, readable or not: Granted
 * - no record: Denied
 * - read failed and no Pro seen: history unknown, Unresolved
 * A failed read is retried on the next foreground and by a decision that comes back Unresolved.
 */
@Singleton
class FossProAdapter internal constructor(
    private val appScope: CoroutineScope,
    private val upgradeRepo: UpgradeRepoFoss,
    registerForeground: (onStart: () -> Unit) -> Unit,
) : ProDisplay, ProGate {

    @Inject constructor(
        @AppScope appScope: CoroutineScope,
        upgradeRepo: UpgradeRepoFoss,
    ) : this(appScope, upgradeRepo, { registerProcessForeground(it) })

    private val state = MutableStateFlow(LOADING)

    override val views: StateFlow<EntitlementView> = state.asStateFlow()

    // Separate from the view: a failed read can still resolve to Pro (the record exists), and that
    // view looks healthy while the record's date is missing until the next successful read.
    @Volatile private var lastReadFailed = false

    init {
        upgradeRepo.upgradeInfo
            .onEach { info ->
                lastReadFailed = info.error != null
                state.value = info.toView()
            }
            .launchIn(appScope)
        registerForeground { retry("foreground") }
    }

    override fun snapshot(): EntitlementView = state.value

    override suspend fun firstFrame(): EntitlementView =
        withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) { state.first { it.settled } } ?: state.value

    override suspend fun decide(): ProDecision {
        val view = withTimeoutOrNull(DECISION_DEADLINE_MS) { state.first { it.settled } } ?: state.value
        return when {
            view.entitlement.isPro -> ProDecision.Granted(view)
            view.historyKnown -> ProDecision.Denied(view)
            else -> {
                if (view.settled) retry("decide")
                ProDecision.Unresolved(view)
            }
        }
    }

    private fun retry(reason: String) {
        // Only a failed read has anything to recover; a healthy subscription already follows the record.
        if (!lastReadFailed) return
        log(TAG) { "Re-reading the unlock record ($reason)" }
        appScope.launch { upgradeRepo.refresh() }
    }

    companion object {
        internal const val DECISION_DEADLINE_MS = 2_000L
        internal const val FIRST_FRAME_TIMEOUT_MS = 500L
        private val TAG = logTag("Upgrade", "Foss", "ProAdapter")

        internal val LOADING = EntitlementView(
            entitlement = Entitlement.Free(FreeBasis.Loading),
            settled = false,
            historyKnown = false,
            source = Source.FOSS,
        )

        /** `isPro` wins over `error`: a record that exists but no longer reads is still the unlock. */
        internal fun UpgradeRepoFoss.Info.toView(): EntitlementView = when {
            isPro -> EntitlementView(
                entitlement = Entitlement.Pro(ProBasis.Unlocked),
                settled = true,
                historyKnown = true,
                upgradedAtMs = upgradedAt?.toEpochMilliseconds(),
                everProAtMs = upgradedAt?.toEpochMilliseconds(),
                source = Source.FOSS,
            )

            error == null -> EntitlementView(
                entitlement = Entitlement.Free(FreeBasis.NoHistory),
                settled = true,
                historyKnown = true,
                source = Source.FOSS,
            )

            else -> EntitlementView(
                entitlement = Entitlement.Free(FreeBasis.Loading),
                settled = true,
                historyKnown = false,
                source = Source.FOSS,
            )
        }

        private fun registerProcessForeground(onStart: () -> Unit) {
            // addObserver needs the main thread, whatever thread first builds this singleton.
            Handler(Looper.getMainLooper()).post {
                ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                    override fun onStart(owner: LifecycleOwner) = onStart()
                })
            }
        }
    }
}
