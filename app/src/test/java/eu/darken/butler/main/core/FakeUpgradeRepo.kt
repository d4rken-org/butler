package eu.darken.butler.main.core

import eu.darken.butler.upgrade.UpgradeRepo
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlin.time.Instant

class FakeUpgradeRepo(
    var infos: List<UpgradeRepo.Info> = listOf(FakeInfo()),
    var error: Throwable? = null,
) : UpgradeRepo {

    var collections = 0
        private set

    data class FakeInfo(
        override val isPro: Boolean = false,
        override val isSettled: Boolean = true,
        override val upgradedAt: Instant? = null,
    ) : UpgradeRepo.Info {
        override val type = UpgradeRepo.Type.GPLAY
        override val error: Throwable? = null
    }

    override val storeSite = ""
    override val upgradeSite = ""
    override val betaSite = ""
    override val upgradeInfo: Flow<UpgradeRepo.Info> = flow {
        collections++
        error?.let { throw it }
        emitAll(infos.asFlow())
    }

    override suspend fun refresh() = Unit
}
