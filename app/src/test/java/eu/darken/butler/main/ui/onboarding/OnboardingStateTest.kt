package eu.darken.butler.main.ui.onboarding

import eu.darken.butler.main.ui.onboarding.OnboardingViewModel.State
import eu.darken.butler.main.ui.onboarding.OnboardingViewModel.State.Page
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class OnboardingStateTest : BaseTest() {

    @Test
    fun `beta builds show every page`() {
        State(isBeta = true).pages shouldBe listOf(Page.WELCOME, Page.WORKSPACES, Page.BETA, Page.PRIVACY)
    }

    @Test
    fun `release builds skip the beta page`() {
        State(isBeta = false).pages shouldBe listOf(Page.WELCOME, Page.WORKSPACES, Page.PRIVACY)
    }

    @Test
    fun `the start page indexes into the shown pages`() {
        State(isBeta = true, startPage = Page.PRIVACY).startPageIndex shouldBe 3
        State(isBeta = false, startPage = Page.PRIVACY).startPageIndex shouldBe 2
    }

    @Test
    fun `a start page that is not shown falls back to the first page`() {
        State(isBeta = false, startPage = Page.BETA).startPageIndex shouldBe 0
    }
}
