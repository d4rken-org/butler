package eu.darken.butler.main.ui.settings.acknowledgements

import android.content.Context
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import eu.darken.butler.R
import eu.darken.butler.common.compose.PreviewWrapper
import org.junit.Test
import org.robolectric.annotation.Config
import testhelpers.ComposeTest

@Config(qualifiers = "w400dp-h800dp")
class AcknowledgementsScreenTest : ComposeTest() {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    private val translationRows = listOf(
        R.string.settings_acks_translation_header,
        R.string.settings_acks_translate_title,
        R.string.settings_acks_translators_title,
        R.string.settings_acks_translators_people,
        R.string.settings_acks_crowdin_title,
    ).map { context.getString(it) }

    private val thanksHeader = context.getString(R.string.settings_acks_thanks_header)
    private val maxpatchsTitle = context.getString(R.string.settings_acks_maxpatchs_title)

    private fun setScreen(state: AcknowledgementsScreenViewModel.State) {
        composeTestRule.setContent {
            PreviewWrapper {
                AcknowledgementsScreen(
                    state = state,
                    onNavigateUp = {},
                    onOpenUrl = {},
                )
            }
        }
    }

    @Test
    fun `the default state hides the translation section and the crowdin row`() {
        setScreen(AcknowledgementsScreenViewModel.State())

        translationRows.forEach { composeTestRule.onNodeWithText(it).assertDoesNotExist() }
        composeTestRule.onNodeWithText(thanksHeader).assertExists()
        composeTestRule.onNodeWithText(maxpatchsTitle).assertExists()
    }

    @Test
    fun `enabling translation credits brings all of them back`() {
        setScreen(AcknowledgementsScreenViewModel.State(showTranslationCredits = true))

        translationRows.forEach { composeTestRule.onNodeWithText(it).assertExists() }
        composeTestRule.onNodeWithText(thanksHeader).assertExists()
        composeTestRule.onNodeWithText(maxpatchsTitle).assertExists()
    }
}
