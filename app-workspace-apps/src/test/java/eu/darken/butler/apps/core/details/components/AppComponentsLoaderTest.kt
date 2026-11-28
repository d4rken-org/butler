package eu.darken.butler.apps.core.details.components

import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.content.pm.ServiceInfo
import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.coroutine.TestDispatcherProvider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AppComponentsLoaderTest {

    private fun loaderFor(info: PackageInfo): AppComponentsLoader {
        val pm = mockk<PackageManager> {
            every { getPackageInfo(PKG, any<Int>()) } returns info
        }
        val context = mockk<Context> {
            every { packageManager } returns pm
        }
        return AppComponentsLoader(context, TestDispatcherProvider())
    }

    private fun activity(name: String) = ActivityInfo().apply {
        packageName = PKG
        this.name = name
    }

    @Test
    fun `a class listed twice in one kind yields one entry`() = runTest {
        val info = PackageInfo().apply {
            packageName = PKG
            activities = arrayOf(activity(MAIN), activity("$PKG.Settings"), activity(MAIN))
            services = Array(2) { ServiceInfo().apply { packageName = PKG; name = MAIN } }
            receivers = arrayOf(activity(RECEIVER), activity(RECEIVER))
            providers = Array(2) { ProviderInfo().apply { packageName = PKG; name = PROVIDER } }
        }

        val data = loaderFor(info).load(PKG)

        data.activities.map { it.className } shouldBe listOf(MAIN, "$PKG.Settings")
        data.services.map { it.key } shouldBe listOf("SERVICE:$MAIN")
        data.receivers.map { it.className } shouldBe listOf(RECEIVER)
        data.providers.map { it.className } shouldBe listOf(PROVIDER)
        data.all.map { it.key }.distinct().size shouldBe data.all.size
    }

    companion object {
        private const val PKG = "com.google.android.dialer"
        private const val MAIN = "com.android.dialer.main.impl.MainActivity"
        private const val RECEIVER = "$PKG.BootReceiver"
        private const val PROVIDER = "$PKG.FileProvider"
    }
}
