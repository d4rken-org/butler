package eu.darken.butler.explorer.ui.explorer

import eu.darken.butler.upgrade.UpgradeRepo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlin.time.Instant

/**
 * Hot, like the production repos' replaying share. [pending] is a repo that has not emitted yet,
 * the one state in which `hasProAccess()` suspends; an unsettled emission already counts as Pro.
 */
class FakeUpgradeRepo(
    pro: Boolean = true,
    settled: Boolean = true,
    error: Throwable? = null,
    pending: Boolean = false,
) : UpgradeRepo {

    private class FakeInfo(
        override val isPro: Boolean,
        override val isSettled: Boolean,
        override val error: Throwable?,
    ) : UpgradeRepo.Info {
        override val type = UpgradeRepo.Type.FOSS
        override val upgradedAt: Instant? = null
    }

    override val storeSite = ""
    override val upgradeSite = ""
    override val betaSite = ""
    private val info = MutableStateFlow<UpgradeRepo.Info?>(FakeInfo(pro, settled, error).takeUnless { pending })
    override val upgradeInfo: Flow<UpgradeRepo.Info> = info.filterNotNull()

    override suspend fun refresh() = Unit

    fun set(pro: Boolean, settled: Boolean = true) {
        info.value = FakeInfo(pro, settled, error = null)
    }
}
