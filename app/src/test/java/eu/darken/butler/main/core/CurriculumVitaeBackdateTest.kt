package eu.darken.butler.main.core

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.serialization.SerializationAppModule
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.ProDisplay
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import testhelpers.entitlement.TestEntitlement
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CurriculumVitaeBackdateTest : BaseTest() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun teardown() {
        appScope.cancel()
    }

    private fun contextInstalledAt(firstInstallTime: Instant): Context {
        val base: Context = ApplicationProvider.getApplicationContext()
        val info = PackageInfo().apply {
            this.firstInstallTime = firstInstallTime.toEpochMilliseconds()
            versionName = "1.0.0"
        }
        val pm = mockk<PackageManager> {
            every { getPackageInfo(any<String>(), any<Int>()) } returns info
        }
        return object : ContextWrapper(base) {
            override fun getPackageManager(): PackageManager = pm
        }
    }

    private class ScriptedProDisplay(view: EntitlementView) : ProDisplay {
        val state = MutableStateFlow(view)
        var error: Throwable? = null
        var reads = 0
            private set

        override val views: StateFlow<EntitlementView>
            get() {
                reads++
                error?.let { throw it }
                return state
            }

        override fun snapshot(): EntitlementView = state.value
        override suspend fun firstFrame(): EntitlementView = state.value
    }

    // One test method on purpose: DataStore forbids two active instances on the same file.
    @Test
    fun `reinstall is back-dated to the purchase, a later purchase changes nothing`() = runBlocking<Unit> {
        val reinstall = Instant.parse("2025-09-08T14:49:48Z")
        val purchase = Instant.parse("2023-03-28T17:14:16Z")
        // Accepting this unsettled non-Pro seed would skip the back-dating.
        val display = ScriptedProDisplay(TestEntitlement.loadingView())
        launch {
            display.state.subscriptionCount.first { it > 0 }
            display.state.value = TestEntitlement.proView(upgradedAtMs = purchase.toEpochMilliseconds())
        }
        val vitae = CurriculumVitae(
            context = contextInstalledAt(reinstall),
            appScope = appScope,
            json = SerializationAppModule().json(),
            proDisplay = { display },
        )

        vitae.updateAppLaunch().join()
        withTimeout(5.seconds) { vitae.installedAt.first() } shouldBe purchase

        display.state.value = TestEntitlement.proView(
            upgradedAtMs = Instant.parse("2026-01-01T00:00:00Z").toEpochMilliseconds(),
        )
        vitae.updateAppLaunch().join()
        withTimeout(5.seconds) { vitae.installedAt.first() } shouldBe purchase

        // A failing billing lookup stays inside its own coroutine.
        display.error = IllegalStateException("billing")
        val job = vitae.updateAppLaunch()
        job.join()
        job.isCancelled shouldBe false
        display.reads shouldBe 3
        withTimeout(5.seconds) { vitae.installedAt.first() } shouldBe purchase
    }
}
