package eu.darken.butler.main.core

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.serialization.SerializationAppModule
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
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
class CurriculumVitaeTest : BaseTest() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    @After
    fun teardown() {
        appScope.cancel()
    }

    private fun brokenPackageInfoContext(): Context {
        val base: Context = ApplicationProvider.getApplicationContext()
        val brokenPm = mockk<PackageManager> {
            every { getPackageInfo(any<String>(), any<Int>()) } throws PackageManager.NameNotFoundException("nope")
        }
        return object : ContextWrapper(base) {
            override fun getPackageManager(): PackageManager = brokenPm
        }
    }

    @Test
    fun `updateAppLaunch does not propagate stats failures`() {
        val purchase = Instant.parse("2023-03-28T17:14:16Z")
        val proDisplay = TestEntitlement.display(TestEntitlement.proView(upgradedAtMs = purchase.toEpochMilliseconds()))
        val vitae = CurriculumVitae(
            context = brokenPackageInfoContext(),
            appScope = appScope,
            json = SerializationAppModule().json(),
            proDisplay = { proDisplay },
        )

        val job = vitae.updateAppLaunch()
        runBlocking {
            job.join()
            // The purchase date still lands without package info.
            withTimeout(5.seconds) { vitae.installedAt.first() } shouldBe purchase
        }

        job.isCompleted shouldBe true
        job.isCancelled shouldBe false
    }
}
