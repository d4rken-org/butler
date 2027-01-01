package eu.darken.butler.common.compose

import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.model.LottieCompositionCache
import eu.darken.butler.common.CurrentOccasion
import eu.darken.butler.common.Occasions
import eu.darken.butler.common.Occasions.Period
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemeState
import io.kotest.matchers.shouldBe
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.robolectric.annotation.Config
import testhelpers.ComposeTest

@Config(qualifiers = "w400dp-h800dp")
class MascotOccasionTest : ComposeTest() {

    @Before
    fun setup() = LottieCompositionCache.getInstance().clear()

    @After
    fun tearDown() {
        LottieCompositionCache.getInstance().clear()
        CurrentOccasion.set(Occasions.current())
    }

    private fun showDrink(occasion: Period, mode: ThemeMode = ThemeMode.LIGHT, suit: Color? = null) =
        showDrink(mutableStateOf(occasion), mode, suit)

    private fun showDrink(occasion: State<Period>, mode: ThemeMode, suit: Color? = null) {
        composeTestRule.setContent {
            PreviewWrapper(theme = ThemeState(mode = mode)) {
                CompositionLocalProvider(
                    LocalMascotOccasion provides occasion.value,
                    LocalMascotSuitColor provides suit,
                ) {
                    ButlerMascot(
                        modifier = Modifier.size(96.dp),
                        variant = ButlerMascotMode.Animated.Drink(loop = false, standalone = true),
                    )
                }
            }
        }
    }

    private fun awaitCached(key: String): LottieComposition {
        composeTestRule.waitUntil(TIMEOUT) { LottieCompositionCache.getInstance().get(key) != null }
        return LottieCompositionCache.getInstance().get(key)!!
    }

    @Test
    fun `a prop alone loads on the day palette`() {
        showDrink(Period.OKTOBERFEST)
        awaitCached("mascot_lottie_drink_standalone_day_stein_hat_oktoberfest").hatKeyPaths().size shouldBe 1
    }

    @Test
    fun `a prop at night loads on the night palette`() {
        showDrink(Period.OKTOBERFEST, mode = ThemeMode.DARK)
        awaitCached("mascot_lottie_drink_standalone_night_stein_hat_oktoberfest")
    }

    @Test
    fun `halloween dresses him in orange`() {
        showDrink(Period.HALLOWEEN)
        awaitCached("mascot_lottie_drink_standalone_day_b4530f_pumpkin_hat_halloween")
    }

    @Test
    fun `a picked suit wins over the occasion's`() {
        showDrink(Period.HALLOWEEN, suit = Color(0xFF3D4A63))
        awaitCached("mascot_lottie_drink_standalone_day_3d4a63_pumpkin_hat_halloween")
    }

    @Test
    fun `cold props leave the steam out`() {
        showDrink(Period.OKTOBERFEST)
        val steamless = awaitCached("mascot_lottie_drink_standalone_day_stein_hat_oktoberfest")
        steamless.layers.none { it.name in MascotProp.STEAM_LAYERS } shouldBe true
    }

    // A write from the test thread reaches the composition only once the snapshot change is applied,
    // which waitUntil alone does not guarantee
    private fun switchTo(occasion: MutableState<Period>, next: Period) {
        composeTestRule.runOnIdle { occasion.value = next }
        composeTestRule.waitForIdle()
    }

    @Test
    fun `a mounted mascot follows the occasion`() {
        val occasion = mutableStateOf(Period.NONE)
        showDrink(occasion, mode = ThemeMode.DARK)
        awaitCached("mascot_lottie_drink_standalone_night")

        switchTo(occasion, Period.OKTOBERFEST)
        awaitCached("mascot_lottie_drink_standalone_night_stein_hat_oktoberfest")

        switchTo(occasion, Period.HALLOWEEN)
        awaitCached("mascot_lottie_drink_standalone_night_b4530f_pumpkin_hat_halloween")
    }

    @Test
    fun `the settings default follows the occasion`() {
        var halloween: Color? = null
        var none: Color? = null
        composeTestRule.setContent {
            PreviewWrapper(theme = ThemeState(mode = ThemeMode.LIGHT)) {
                CompositionLocalProvider(LocalMascotOccasion provides Period.HALLOWEEN) {
                    halloween = mascotDefaultSuitColor()
                }
                none = mascotDefaultSuitColor()
            }
        }
        composeTestRule.waitForIdle()

        halloween shouldBe Color(0xFFB4530F)
        none shouldBe Color(0xFF262626)
    }

    @Test
    fun `a pin wins over the app's occasion`() {
        // Never the calendar's answer, so a calendar read can't pass for the app's occasion
        val appOccasion = if (Occasions.current() == Period.XMAS) Period.HALLOWEEN else Period.XMAS
        CurrentOccasion.set(appOccasion)
        var pinned: Period? = null
        var unpinned: Period? = null
        composeTestRule.setContent {
            PreviewWrapper {
                pinned = currentOccasion()
                CompositionLocalProvider(LocalMascotOccasion provides null) {
                    unpinned = currentOccasion()
                }
            }
        }
        composeTestRule.waitForIdle()

        pinned shouldBe Period.NONE
        unpinned shouldBe appOccasion
    }

    @Test
    fun `an unpinned mascot follows the app's occasion`() {
        CurrentOccasion.set(Period.NONE)
        composeTestRule.setContent {
            PreviewWrapper(theme = ThemeState(mode = ThemeMode.DARK)) {
                CompositionLocalProvider(LocalMascotOccasion provides null) {
                    ButlerMascot(
                        modifier = Modifier.size(96.dp),
                        variant = ButlerMascotMode.Animated.Drink(loop = false, standalone = true),
                    )
                }
            }
        }
        awaitCached("mascot_lottie_drink_standalone_night")

        composeTestRule.runOnIdle { CurrentOccasion.set(Period.OKTOBERFEST) }
        composeTestRule.waitForIdle()
        awaitCached("mascot_lottie_drink_standalone_night_stein_hat_oktoberfest")
    }

    private fun showPinned(variant: ButlerMascotMode, occasion: Period, mode: ThemeMode = ThemeMode.LIGHT) {
        composeTestRule.setContent {
            PreviewWrapper(theme = ThemeState(mode = mode)) {
                CompositionLocalProvider(LocalMascotOccasion provides occasion) {
                    ButlerMascot(modifier = Modifier.size(96.dp), variant = variant)
                }
            }
        }
    }

    @Test
    fun `the hat-off clip doffs the seasonal hat and keeps the occasion's suit`() {
        showPinned(ButlerMascotMode.Animated.HatOff(loop = false), Period.HALLOWEEN)
        awaitCached("mascot_lottie_hatoff_day_b4530f_hat_halloween").hatKeyPaths().size shouldBe 1
    }

    @Test
    fun `an explicit bowler ignores the occasion`() {
        showPinned(
            ButlerMascotMode.Animated.Wink(loop = false, hat = ButlerMascotMode.Hat.NO_HAT),
            Period.XMAS,
            mode = ThemeMode.DARK,
        )
        awaitCached("mascot_lottie_wink_night").hatKeyPaths().size shouldBe 0
        LottieCompositionCache.getInstance().get("mascot_lottie_wink_night_hat_xmas") shouldBe null
    }

    companion object {
        private const val TIMEOUT = 10_000L
    }
}
