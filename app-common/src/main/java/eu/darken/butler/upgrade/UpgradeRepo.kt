package eu.darken.butler.upgrade

import kotlinx.coroutines.flow.Flow
import kotlin.time.Instant

interface UpgradeRepo {
    val storeSite: String
    val upgradeSite: String
    val betaSite: String

    val upgradeInfo: Flow<Info>

    suspend fun refresh()

    interface Info {
        val type: Type

        val isPro: Boolean

        /**
         * Whether this Info reflects a real entitlement lookup (or a definitive can't-reach-Play
         * outcome). Settledness rides each emission instead of a parallel flow, so it can never
         * be observed out of step with the ownership data it describes. On GPlay the seed emitted
         * before the first billing result after process start is unsettled (and reports non-Pro
         * even for paying users); FOSS reads a local cache and is settled from the first
         * emission. See `isConfirmedNotPro` and `hasProAccess` for how gates read it.
         */
        val isSettled: Boolean

        val upgradedAt: Instant?

        val error: Throwable?

        /**
         * True only when a real entitlement lookup found no purchase. Loading, unknown and failed
         * lookups are false, so every gate (see `hasProAccess`) gives them the benefit of the doubt.
         */
        val isConfirmedNotPro: Boolean
            get() = isSettled && !isPro && error == null
    }

    enum class Type {
        GPLAY,
        FOSS
    }
}
