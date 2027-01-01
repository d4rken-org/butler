package eu.darken.butler.upgrade

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import eu.darken.butler.upgrade.core.FossProAdapter
import eu.darken.butler.upgrade.core.UpgradeDiagnosticsFoss
import eu.darken.entitlement.ProDisplay
import eu.darken.entitlement.ProGate

@InstallIn(SingletonComponent::class)
@Module
abstract class UpgradeModule {
    @Binds
    abstract fun display(foss: FossProAdapter): ProDisplay

    @Binds
    abstract fun gate(foss: FossProAdapter): ProGate

    @Binds
    @IntoSet
    abstract fun diagnostics(foss: UpgradeDiagnosticsFoss): UpgradeDiagnostics

}
