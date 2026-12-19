package eu.darken.butler.upgrade

import eu.darken.butler.common.coroutine.AppScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The latest upgrade state, held for the whole process, so synchronous readers (the first frame of
 * a screen) start from the current answer. Null until the repo first answered.
 */
@Singleton
class CurrentUpgradeInfo @Inject constructor(
    @AppScope appScope: CoroutineScope,
    upgradeRepo: UpgradeRepo,
) {
    val state: StateFlow<UpgradeRepo.Info?> = upgradeRepo.upgradeInfo.stateIn(appScope, SharingStarted.Eagerly, null)
}
