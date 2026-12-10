package eu.darken.butler.common.updater

import eu.darken.butler.common.datastore.DataStoreValue
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import java.time.OffsetDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

class FossUpdateCheckerTest : BaseTest() {

    private val cachedRelease = release("v1.0.0-rc0")
    private val fetchedRelease = release("v1.0.1-rc0")

    private val checker = mockk<GithubReleaseCheck>().apply {
        coEvery { latestRelease(any(), any()) } returns fetchedRelease
    }

    private fun release(tag: String) = GithubApi.ReleaseInfo(
        name = tag,
        tagName = tag,
        isPreRelease = false,
        htmlUrl = "https://github.com/d4rken-org/butler/releases/tag/$tag",
        publishedAt = OffsetDateTime.parse("2026-12-01T00:00:00Z"),
        body = "",
        assets = emptyList(),
    )

    private fun <T> storedValue(value: T) = mockk<DataStoreValue<T>>().apply {
        every { flow } returns flowOf(value)
        coEvery { update(any()) } returns DataStoreValue.Updated(value, value)
    }

    private fun create(lastCheck: Instant) = FossUpdateChecker(
        context = mockk(),
        checker = checker,
        webpageTool = mockk(),
        settings = mockk<FossUpdateSettings>().apply {
            every { lastReleaseCheck } returns storedValue(lastCheck)
            every { lastReleaseProd } returns storedValue<GithubApi.ReleaseInfo?>(cachedRelease)
            every { lastReleaseBeta } returns storedValue<GithubApi.ReleaseInfo?>(null)
        },
    )

    @Test
    fun `never checked fetches`() = runTest {
        create(lastCheck = Instant.fromEpochMilliseconds(0))
            .getLatest(UpdateChecker.Channel.PROD)!!.versionName shouldBe "v1.0.1-rc0"
        coVerify(exactly = 1) { checker.latestRelease("d4rken-org", "butler") }
    }

    @Test
    fun `checked within the interval uses the cache`() = runTest {
        create(lastCheck = Clock.System.now() - 1.hours)
            .getLatest(UpdateChecker.Channel.PROD)!!.versionName shouldBe "v1.0.0-rc0"
        coVerify(exactly = 0) { checker.latestRelease(any(), any()) }
    }

    @Test
    fun `checked before the interval fetches`() = runTest {
        create(lastCheck = Clock.System.now() - 4.days)
            .getLatest(UpdateChecker.Channel.PROD)!!.versionName shouldBe "v1.0.1-rc0"
        coVerify(exactly = 1) { checker.latestRelease("d4rken-org", "butler") }
    }
}
