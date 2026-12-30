package eu.darken.butler.common.compose

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import eu.darken.butler.common.CurrentOccasion
import eu.darken.butler.common.Occasions
import eu.darken.butler.common.Occasions.Period
import eu.darken.butler.common.seasonalEggs
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import org.junit.After
import org.junit.Test
import testhelpers.ComposeTest
import kotlin.random.Random

class EasterEggProgressMsgTest : ComposeTest() {

    private class CountingRandom : Random() {
        private val delegate = Random(42)
        var calls = 0
        var alwaysSeasonal = false

        override fun nextBits(bitCount: Int): Int {
            calls++
            return delegate.nextBits(bitCount)
        }

        override fun nextBoolean(): Boolean = alwaysSeasonal || super.nextBoolean()
    }

    private val random = CountingRandom()
    private val recompose = mutableStateOf(0)
    private var line: Int? = null

    @After
    fun tearDown() = CurrentOccasion.set(Occasions.current())

    private fun show(pin: Period?) {
        composeTestRule.setContent {
            PreviewWrapper {
                CompositionLocalProvider(LocalMascotOccasion provides pin) {
                    recompose.value
                    line = rememberEasterEggProgressMsg(random)
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun recomposeTimes(times: Int) = repeat(times) {
        composeTestRule.runOnIdle { recompose.value++ }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `the line stays put across recompositions`() {
        CurrentOccasion.set(Period.NONE)
        show(pin = null)
        val first = line
        val calls = random.calls

        recomposeTimes(5)

        line shouldBe first
        random.calls shouldBe calls
    }

    @Test
    fun `a new occasion draws a new line from its own pool`() {
        random.alwaysSeasonal = true
        CurrentOccasion.set(Period.HALLOWEEN)
        show(pin = null)
        (line in seasonalEggs(Period.HALLOWEEN)) shouldBe true
        val calls = random.calls

        composeTestRule.runOnIdle { CurrentOccasion.set(Period.XMAS) }
        composeTestRule.waitForIdle()

        random.calls shouldNotBe calls
        (line in seasonalEggs(Period.XMAS)) shouldBe true
    }

    @Test
    fun `a pinned occasion ignores the app's occasion`() {
        random.alwaysSeasonal = true
        CurrentOccasion.set(Period.HALLOWEEN)
        show(pin = Period.NONE)
        (line in seasonalEggs(Period.HALLOWEEN)) shouldBe false
        val first = line
        val calls = random.calls

        composeTestRule.runOnIdle { CurrentOccasion.set(Period.XMAS) }
        composeTestRule.waitForIdle()

        line shouldBe first
        random.calls shouldBe calls
    }
}
