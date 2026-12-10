package eu.darken.butler.main.ui.onboarding

import android.content.Context
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.R
import eu.darken.butler.common.compose.PreviewWrapper
import eu.darken.butler.main.ui.onboarding.OnboardingViewModel.State.Page
import io.kotest.matchers.shouldBe
import org.junit.Test
import testhelpers.ComposeTest

class OnboardingScreenTest : ComposeTest() {

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    private fun string(id: Int, vararg args: Any) = context.getString(id, *args)

    private fun show(
        isBeta: Boolean,
        startPage: Page = Page.WELCOME,
        isGuidedToursEnabled: Boolean = true,
        onGuidedToursChange: (Boolean) -> Unit = {},
    ) = composeTestRule.setContent {
        PreviewWrapper {
            OnboardingScreen(
                state = OnboardingViewModel.State(
                    isBeta = isBeta,
                    startPage = startPage,
                    isGuidedToursEnabled = isGuidedToursEnabled,
                ),
                onUpdateCheckChange = {},
                onMotdCheckChange = {},
                onGuidedToursChange = onGuidedToursChange,
                onReadPrivacyPolicy = {},
                onFinishOnboarding = {},
            )
        }
    }

    private fun click(id: Int) {
        composeTestRule.onNodeWithText(string(id)).performClick()
        composeTestRule.waitForIdle()
    }

    @Test
    fun `beta builds show the beta page after the workspaces page`() {
        show(isBeta = true)
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 1, 4)).assertExists()

        click(R.string.onboarding_welcome_action)
        click(R.string.onboarding_workspaces_action)

        composeTestRule.onNodeWithText(string(R.string.onboarding_beta_title)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 3, 4)).assertExists()

        click(R.string.onboarding_beta_action)

        composeTestRule.onNodeWithText(string(R.string.onboarding_privacy_title)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 4, 4)).assertExists()
    }

    @Test
    fun `release builds go from the workspaces page straight to privacy`() {
        show(isBeta = false)
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 1, 3)).assertExists()

        click(R.string.onboarding_welcome_action)
        click(R.string.onboarding_workspaces_action)

        composeTestRule.onNodeWithText(string(R.string.onboarding_beta_title)).assertDoesNotExist()
        composeTestRule.onNodeWithText(string(R.string.onboarding_privacy_title)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 3, 3)).assertExists()
    }

    @Test
    fun `skip lands on the privacy page in release builds`() {
        show(isBeta = false)

        click(R.string.onboarding_skip_action)

        composeTestRule.onNodeWithText(string(R.string.onboarding_privacy_title)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 3, 3)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_skip_action)).assertDoesNotExist()
    }

    @Test
    fun `skip lands on the privacy page in beta builds`() {
        show(isBeta = true)

        click(R.string.onboarding_skip_action)

        composeTestRule.onNodeWithText(string(R.string.onboarding_privacy_title)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 4, 4)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_skip_action)).assertDoesNotExist()
    }

    @Test
    fun `release builds open on the requested start page`() {
        show(isBeta = false, startPage = Page.WORKSPACES)

        composeTestRule.onNodeWithText(string(R.string.onboarding_workspaces_action)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 2, 3)).assertExists()
    }

    @Test
    fun `a start page that release builds do not show opens on the first page`() {
        show(isBeta = false, startPage = Page.BETA)

        composeTestRule.onNodeWithText(string(R.string.onboarding_welcome_action)).assertExists()
        composeTestRule.onNodeWithText(string(R.string.onboarding_progress_step, 1, 3)).assertExists()
    }

    private fun toursSwitch() = composeTestRule.onNode(
        isToggleable() and hasText(string(R.string.onboarding_guided_tours_title))
    )

    @Test
    fun `turning guided tours off on the privacy page reports false`() {
        val changes = mutableListOf<Boolean>()
        show(isBeta = false, startPage = Page.PRIVACY, onGuidedToursChange = { changes += it })

        toursSwitch().assertIsOn()
        toursSwitch().performScrollTo().performClick()

        changes shouldBe listOf(false)
    }

    @Test
    fun `turning guided tours back on on the privacy page reports true`() {
        val changes = mutableListOf<Boolean>()
        show(
            isBeta = false,
            startPage = Page.PRIVACY,
            isGuidedToursEnabled = false,
            onGuidedToursChange = { changes += it },
        )

        toursSwitch().assertIsOff()
        toursSwitch().performScrollTo().performClick()

        changes shouldBe listOf(true)
    }
}
