package eu.darken.butler.explorer.ui.explorer

import eu.darken.butler.explorer.core.ExplorerAwayTracker
import eu.darken.butler.explorer.ui.explorer.ExplorerAwayRefreshController.ListingState
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ExplorerAwayRefreshControllerTest : BaseTest() {

    private var now = Duration.ZERO
    private var listingState = ListingState.Settled
    private var hasSelection = false
    private var refreshes = 0

    private val tracker = ExplorerAwayTracker(elapsedRealtime = { now })

    private fun createController() = ExplorerAwayRefreshController(
        listingState = { listingState },
        hasSelection = { hasSelection },
        refresh = { refreshes++ },
        tag = "Test",
    )

    /** A controller whose page was shown and then hidden for [away]. */
    private fun controllerAwayFor(away: Duration) = createController().apply {
        onWorkspace(tracker)
        onPageShown()
        onPageHidden()
        now += away
    }

    @Test
    fun `due and settled refreshes once`() {
        val controller = controllerAwayFor(2.minutes)

        controller.onPageShown()
        refreshes shouldBe 1

        controller.onStateChanged()
        refreshes shouldBe 1
    }

    @Test
    fun `not due does not refresh`() {
        val controller = controllerAwayFor(30.seconds)

        controller.onPageShown()
        controller.onStateChanged()
        refreshes shouldBe 0
    }

    @Test
    fun `due while loading drops the refresh`() {
        val controller = controllerAwayFor(2.minutes)
        listingState = ListingState.Loading

        controller.onPageShown()
        refreshes shouldBe 0

        listingState = ListingState.Settled
        controller.onStateChanged()
        refreshes shouldBe 0
    }

    @Test
    fun `due with an error drops the refresh`() {
        val controller = controllerAwayFor(2.minutes)
        listingState = ListingState.Error

        controller.onPageShown()
        refreshes shouldBe 0

        listingState = ListingState.Settled
        controller.onStateChanged()
        refreshes shouldBe 0
    }

    @Test
    fun `due with a selection waits until it clears`() {
        val controller = controllerAwayFor(2.minutes)
        hasSelection = true

        controller.onPageShown()
        controller.onStateChanged()
        refreshes shouldBe 0

        hasSelection = false
        controller.onStateChanged()
        refreshes shouldBe 1

        controller.onStateChanged()
        hasSelection = true
        controller.onStateChanged()
        hasSelection = false
        controller.onStateChanged()
        refreshes shouldBe 1
    }

    @Test
    fun `a deferred refresh does not fire while hidden`() {
        val controller = controllerAwayFor(2.minutes)
        hasSelection = true
        controller.onPageShown()
        controller.onPageHidden()

        hasSelection = false
        controller.onStateChanged()
        refreshes shouldBe 0

        controller.onPageShown()
        refreshes shouldBe 1
    }

    @Test
    fun `workspace arriving after the page was shown still refreshes`() {
        tracker.onHidden()
        now += 2.minutes
        val controller = createController()

        controller.onPageShown()
        refreshes shouldBe 0

        controller.onWorkspace(tracker)
        refreshes shouldBe 1

        controller.onWorkspace(tracker)
        refreshes shouldBe 1
    }

    @Test
    fun `due before any ready state waits for it`() {
        val controller = controllerAwayFor(2.minutes)
        listingState = ListingState.Unknown

        controller.onPageShown()
        refreshes shouldBe 0

        listingState = ListingState.Settled
        controller.onStateChanged()
        refreshes shouldBe 1
    }
}
