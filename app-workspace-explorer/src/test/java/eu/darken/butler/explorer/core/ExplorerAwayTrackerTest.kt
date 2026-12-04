package eu.darken.butler.explorer.core

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ExplorerAwayTrackerTest : BaseTest() {

    private var now = Duration.ZERO
    private val tracker = ExplorerAwayTracker(elapsedRealtime = { now })

    @Test
    fun `first show without a hide is not due`() {
        tracker.onShown() shouldBe false
    }

    @Test
    fun `away for 59 seconds is not due`() {
        tracker.onHidden()
        now += 59.seconds
        tracker.onShown() shouldBe false
    }

    @Test
    fun `away for exactly the threshold is due`() {
        tracker.onHidden()
        now += 1.minutes
        tracker.onShown() shouldBe true
    }

    @Test
    fun `away for longer than the threshold is due`() {
        tracker.onHidden()
        now += 3.minutes
        tracker.onShown() shouldBe true
    }

    @Test
    fun `a show consumes the hide`() {
        tracker.onHidden()
        now += 2.minutes
        tracker.onShown() shouldBe true

        now += 2.minutes
        tracker.onShown() shouldBe false
    }

    @Test
    fun `short absences never add up`() {
        repeat(4) {
            tracker.onHidden()
            now += 40.seconds
            tracker.onShown() shouldBe false
            now += 40.seconds
        }
    }
}
