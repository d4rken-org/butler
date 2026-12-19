package eu.darken.butler.common.files.smb

import eu.darken.butler.upgrade.UpgradeRepo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.time.Instant

/** Hot, like the production repos' replaying share: `hasProAccess()` reads its current value. */
class FakeUpgradeRepo(
    pro: Boolean = true,
    settled: Boolean = true,
) : UpgradeRepo {

    private class FakeInfo(
        override val isPro: Boolean,
        override val isSettled: Boolean,
    ) : UpgradeRepo.Info {
        override val type = UpgradeRepo.Type.FOSS
        override val upgradedAt: Instant? = null
        override val error: Throwable? = null
    }

    override val storeSite = ""
    override val upgradeSite = ""
    override val betaSite = ""
    override val upgradeInfo: Flow<UpgradeRepo.Info> = MutableStateFlow(FakeInfo(pro, settled))

    override suspend fun refresh() = Unit
}
