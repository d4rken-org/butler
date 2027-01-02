package eu.darken.butler.upgrade

import android.content.Context
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import eu.darken.butler.common.coroutine.AppScope
import eu.darken.butler.upgrade.core.ButlerProducts
import eu.darken.butler.upgrade.core.GplayEntitlementHooks
import eu.darken.butler.upgrade.core.UpgradeDiagnosticsGplay
import eu.darken.butler.upgrade.core.billing.work.PurchaseAckWorker
import eu.darken.entitlement.ProDisplay
import eu.darken.entitlement.ProGate
import eu.darken.entitlement.play.PlayBilling
import eu.darken.entitlement.play.StorageOptions
import kotlinx.coroutines.CoroutineScope
import javax.inject.Singleton

@InstallIn(SingletonComponent::class)
@Module
abstract class UpgradeModule {
    @Binds
    abstract fun display(billing: PlayBilling): ProDisplay

    @Binds
    abstract fun gate(billing: PlayBilling): ProGate

    @Binds
    @IntoSet
    abstract fun diagnostics(gplay: UpgradeDiagnosticsGplay): UpgradeDiagnostics

    companion object {
        @Provides
        @Singleton
        fun playBilling(
            @ApplicationContext context: Context,
            @AppScope appScope: CoroutineScope,
            hooks: GplayEntitlementHooks,
        ): PlayBilling = PlayBilling.create(
            context = context,
            appScope = appScope,
            config = ButlerProducts.CONFIG,
            hooks = hooks,
            storage = StorageOptions(),
            ackWorker = PurchaseAckWorker::class.java,
        )
    }
}
