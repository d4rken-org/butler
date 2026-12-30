package eu.darken.butler.common

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.common.Occasions.Period
import eu.darken.butler.common.compose.LocalMascotOccasion
import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.common.compose.currentOccasion
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import testhelpers.ComposeTest
import java.io.File

class OccasionRefreshTest : ComposeTest() {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val file get() = File(context.getExternalFilesDir(null), "occasion-override")
    private val calendar get() = Occasions.current()

    // Never the calendar's answer, so a test can't pass by falling back to it
    private val forced get() = if (calendar == Period.XMAS) Period.HALLOWEEN else Period.XMAS

    @After
    fun tearDown() {
        file.deleteRecursively()
        CurrentOccasion.set(Occasions.current())
    }

    private fun refresh(): Period {
        runBlocking { CurrentOccasion.refresh(context) }
        return CurrentOccasion.value
    }

    @Test
    fun `the file forces an occasion and a broken one falls back to the calendar`() {
        file.writeText(forced.name.lowercase() + "\n")
        refresh() shouldBe forced

        file.writeText("NONE")
        refresh() shouldBe Period.NONE

        file.writeText(forced.name)
        refresh() shouldBe forced
        file.writeText("easter")
        refresh() shouldBe calendar

        file.writeText(forced.name)
        refresh() shouldBe forced
        file.delete()
        refresh() shouldBe calendar
    }

    @Test
    fun `a directory at the override path follows the calendar`() {
        file.mkdirs()
        CurrentOccasion.set(forced)
        refresh() shouldBe calendar
    }

    @Test
    fun `a bound lifecycle reads on every resume and mounted text follows`() {
        val owner = TestLifecycleOwner()
        file.writeText(forced.name)
        var shown: Period? = null
        composeTestRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalMascotOccasion provides null) {
                    shown = currentOccasion()
                }
            }
        }

        composeTestRule.runOnIdle {
            CurrentOccasion.bindTo(owner.lifecycle, context)
            owner.registry.currentState = Lifecycle.State.RESUMED
        }
        awaitShown { shown == forced }

        file.writeText("NONE")
        composeTestRule.runOnIdle { owner.registry.currentState = Lifecycle.State.STARTED }
        composeTestRule.waitForIdle()
        shown shouldBe forced

        composeTestRule.runOnIdle { owner.registry.currentState = Lifecycle.State.RESUMED }
        awaitShown { shown == Period.NONE }

        composeTestRule.runOnIdle { owner.registry.currentState = Lifecycle.State.DESTROYED }
    }

    // Compose BOM 2026.09 on Robolectric: waitUntil never ran the main-thread resume of the IO read, waitForIdle does
    private fun awaitShown(condition: () -> Boolean) {
        val deadline = System.currentTimeMillis() + TIMEOUT
        while (true) {
            composeTestRule.waitForIdle()
            if (condition()) return
            check(System.currentTimeMillis() < deadline) { "Occasion never reached the composition" }
            Thread.sleep(20)
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply { currentState = Lifecycle.State.CREATED }
        override val lifecycle: Lifecycle get() = registry
    }

    companion object {
        private const val TIMEOUT = 10_000L
    }
}
