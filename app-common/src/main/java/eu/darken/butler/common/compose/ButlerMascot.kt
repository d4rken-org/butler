package eu.darken.butler.common.compose

import android.content.Context
import android.content.res.Configuration
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.preferredFrameRate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.PreviewWrapper as ComposePreviewWrapper
import androidx.compose.ui.unit.dp
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.compose.LottieAnimation
import com.airbnb.lottie.compose.LottieCompositionSpec.*
import com.airbnb.lottie.compose.rememberLottieAnimatable
import com.airbnb.lottie.compose.rememberLottieComposition
import com.airbnb.lottie.model.LottieCompositionCache
import eu.darken.butler.common.CurrentOccasion
import eu.darken.butler.common.Occasions
import eu.darken.butler.common.R
import eu.darken.butler.common.compose.ButlerMascotMode.*
import eu.darken.butler.common.compose.ButlerPreviewWrapper
import eu.darken.butler.common.easterEggProgressMsg
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/**
 * A suit color the user picked, which overrides the per-theme default in both modes. Provided by
 * `ButlerTheme`; null means the mascot wears whatever the current theme dresses him in.
 */
val LocalMascotSuitColor: ProvidableCompositionLocal<Color?> = staticCompositionLocalOf { null }

/**
 * Pins the occasion [currentOccasion] returns. Null follows [CurrentOccasion]; pin
 * [Occasions.Period.NONE] wherever the run date must not change the render.
 */
val LocalMascotOccasion: ProvidableCompositionLocal<Occasions.Period?> = staticCompositionLocalOf { null }

@Composable
fun currentOccasion(): Occasions.Period = LocalMascotOccasion.current ?: CurrentOccasion.value

/** A loading line that stays put across recompositions and is redrawn only when the occasion changes. */
@Composable
@StringRes
fun rememberEasterEggProgressMsg(random: Random = Random): Int {
    val occasion = currentOccasion()
    return remember(occasion) { easterEggProgressMsg(occasion, random) }
}

private const val ALPHA_OPAQUE = 0xFF000000.toInt()

internal const val MASCOT_HAT_TEST_TAG = "common.mascot.hat"

private fun Color.rgb(): Int = toArgb() and 0xFFFFFF

internal fun resolveHat(hat: ButlerMascotMode.Hat, occasion: Occasions.Period): Int? {
    return when (hat) {
        Hat.NO_HAT -> null
        Hat.PARTY -> R.drawable.mascot_hat_party
        Hat.XMAS -> R.drawable.mascot_hat_xmas
        Hat.HALLOWEEN -> R.drawable.mascot_hat_halloween
        Hat.ST_PATRICKS -> R.drawable.mascot_hat_stpatricks
        Hat.APRIL_FOOLS -> R.drawable.mascot_hat_aprilfools
        Hat.OKTOBERFEST -> R.drawable.mascot_hat_oktoberfest
        Hat.AUTO -> when (occasion) {
            Occasions.Period.HALLOWEEN -> R.drawable.mascot_hat_halloween
            Occasions.Period.ST_PATRICKS -> R.drawable.mascot_hat_stpatricks
            Occasions.Period.APRIL_FOOLS -> R.drawable.mascot_hat_aprilfools
            Occasions.Period.OKTOBERFEST -> R.drawable.mascot_hat_oktoberfest
            Occasions.Period.XMAS -> R.drawable.mascot_hat_xmas
            Occasions.Period.NEW_YEAR -> R.drawable.mascot_hat_party
            Occasions.Period.NONE -> null
        }
    }
}

// Every Lottie frame costs a full-window redraw, so vote for a lower rate while animating. Honored
// where the panel can drop that far (Pixel 8: 60Hz -> 30Hz), ignored where the current rate is
// already a multiple of it (Galaxy Tab A9+ stays at 90Hz).
private const val MASCOT_FRAME_RATE = 30f

// No touch or key event for this long means nobody is watching the mascot
private val MASCOT_IDLE_AFTER = 30.seconds

private fun Duration.jittered(): Duration = this + Random.nextLong(inWholeMilliseconds + 1).milliseconds

private val randomCyclingSequences: List<List<Int>> = listOf(
    listOf(R.raw.mascot_lottie_wink),
    listOf(R.raw.mascot_lottie_drink_standalone),
    listOf(R.raw.mascot_lottie_moustache_stroke),
    listOf(
        R.raw.mascot_lottie_sleep_sleeping,
        R.raw.mascot_lottie_sleep_snoring,
        R.raw.mascot_lottie_sleep_waking,
    ),
    listOf(R.raw.mascot_lottie_greeting),
    listOf(R.raw.mascot_lottie_hatoff),
)


private fun Context.rawText(@androidx.annotation.RawRes resId: Int): String =
    resources.openRawResource(resId).bufferedReader().use { it.readText() }

private suspend fun loadComposition(
    context: Context,
    @androidx.annotation.RawRes resId: Int,
    night: Boolean = false,
    suit: Color? = null,
    prop: MascotProp? = null,
): LottieComposition? = withContext(Dispatchers.Default) {
    val outfit = mascotOutfit(night, suit)
    val swap = prop?.takeIf { resId in MascotProp.DRINK_CLIPS }
    if (outfit == null && swap == null) {
        return@withContext LottieCompositionFactory.fromRawResSync(context, resId).value
    }

    // Recoloring costs a read plus a pass over ~30KB of json, so ask the cache before paying it.
    val cacheKey = buildString {
        append(context.resources.getResourceEntryName(resId))
        append(if (night) "_night" else "_day")
        suit?.let { append("_%06x".format(it.rgb())) }
        swap?.let { append("_${it.name.lowercase()}") }
    }
    val cached = LottieCompositionCache.getInstance().get(cacheKey)
    if (cached != null) return@withContext cached

    val json = dressClip(context.rawText(resId), outfit, swap) { context.rawText(it) }
    LottieCompositionFactory.fromJsonStringSync(json, cacheKey).value
}

/** The repaint a clip needs, or null when it plays in the colors it ships with. */
internal fun mascotOutfit(night: Boolean, suit: Color?): Map<Int, Int>? = when {
    suit != null -> MascotPalette.ramp(suit.rgb(), night)
    night -> MascotPalette.NIGHT
    else -> null
}

internal fun dressClip(clip: String, outfit: Map<Int, Int>?, prop: MascotProp?, readRaw: (Int) -> String): String {
    var json = clip
    if (outfit != null) json = MascotPalette.recolor(json, outfit)
    // Last, so no outfit repaint can reach the prop's own colors
    if (prop != null) json = MascotProp.swap(json, readRaw(prop.shapes), prop.steaming)
    return json
}

/**
 * Whether the mascot is standing on a dark ground. Both halves of his palette hang off this one
 * answer, so the drawables and the clips can never end up in opposite themes.
 */
@Composable
private fun isNight(): Boolean = MaterialTheme.colorScheme.surface.luminance() < 0.5f

private fun Occasions.Period.suitColor(): Color? = when (this) {
    Occasions.Period.HALLOWEEN -> Color(0xFFB4530F)
    else -> null
}

/** A picked color wins over the occasion's; null leaves him in the theme's own palette. */
@Composable
private fun mascotSuitColor(): Color? = LocalMascotSuitColor.current ?: currentOccasion().suitColor()

/** What the mascot wears while nobody picked a suit color: the occasion's suit, else the theme's. */
@Composable
fun mascotDefaultSuitColor(): Color =
    currentOccasion().suitColor() ?: Color(MascotPalette.suitColor(isNight()) or ALPHA_OPAQUE)

/** Butler's own clips, repainted for the dark theme. SD Maid's cameo is not his palette. */
@Composable
private fun rememberButlerComposition(@androidx.annotation.RawRes resId: Int): LottieComposition? {
    val context = LocalContext.current
    val night = isNight()
    val suit = mascotSuitColor()
    val prop = MascotProp.forOccasion(currentOccasion())
    return produceState<LottieComposition?>(null, resId, night, suit, prop) {
        value = loadComposition(context, resId, night, suit, prop)
    }.value
}

/**
 * The mascot drawables resolve `@color/mascot_*` out of `values-night`, which the platform picks by
 * the configuration's night bit. Butler's own theme setting does not reach that bit - the app runs
 * on plain ComponentActivity, so nothing creates the AppCompat delegate that would apply it - which
 * would leave a user on "dark theme, light system" with the day palette on a dark ground. Handing
 * the parser resources configured from [isNight] instead settles it the same way the clips do.
 *
 * A picked suit color repaints the resolved fills itself, on whichever baseline they arrive in.
 */
@Composable
private fun mascotVector(@DrawableRes resId: Int): ImageVector {
    val context = LocalContext.current
    val night = isNight()
    val suit = mascotSuitColor()
    val resources = remember(context, night, suit) {
        val config = Configuration(context.resources.configuration).apply {
            uiMode = (uiMode and Configuration.UI_MODE_NIGHT_MASK.inv()) or when {
                night -> Configuration.UI_MODE_NIGHT_YES
                else -> Configuration.UI_MODE_NIGHT_NO
            }
        }
        context.createConfigurationContext(config).resources
    }
    return remember(resources, resId, suit) {
        val vector = ImageVector.vectorResource(context.theme, resources, resId)
        when (suit) {
            null -> vector
            else -> vector.repainted(MascotPalette.ramp(suit.rgb(), night))
        }
    }
}

/** Rebuilds the vector with the outfit fills swapped, carrying every other path property over. */
internal fun ImageVector.repainted(outfit: Map<Int, Int>): ImageVector {
    val palette = MascotPalette.rampForEitherBaseline(outfit)
    val builder = ImageVector.Builder(
        name = this.name,
        defaultWidth = this.defaultWidth,
        defaultHeight = this.defaultHeight,
        viewportWidth = this.viewportWidth,
        viewportHeight = this.viewportHeight,
        tintColor = this.tintColor,
        tintBlendMode = this.tintBlendMode,
        autoMirror = this.autoMirror,
    )
    root.forEach { node ->
        // The mascot drawables are flat, so no group transform has to survive the rebuild
        val path = node as? VectorPath ?: error("$name carries a group, which is not repainted")
        val repainted = (path.fill as? SolidColor)
            ?.let { palette[it.value.rgb()] }
            ?.let { SolidColor(Color(it or ALPHA_OPAQUE)) }
        builder.addPath(
            pathData = path.pathData,
            pathFillType = path.pathFillType,
            name = path.name,
            fill = repainted ?: path.fill,
            fillAlpha = path.fillAlpha,
            stroke = path.stroke,
            strokeAlpha = path.strokeAlpha,
            strokeLineWidth = path.strokeLineWidth,
            strokeLineCap = path.strokeLineCap,
            strokeLineJoin = path.strokeLineJoin,
            strokeLineMiter = path.strokeLineMiter,
            trimPathStart = path.trimPathStart,
            trimPathEnd = path.trimPathEnd,
            trimPathOffset = path.trimPathOffset,
        )
    }
    return builder.build()
}

@Composable
fun ButlerMascot(
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    variant: ButlerMascotMode = Static.Normal(),
) {
    // SD Maid drops by via MascotCameo. The animatable keeps rendering its last composition after
    // animate() returns, so her styling has to key off what is on screen rather than off a flag the
    // cycle clears - otherwise Butler's hat and scaling snap back over her still-visible last frame.
    val animatable = rememberLottieAnimatable()
    var cameoComposition by remember { mutableStateOf<LottieComposition?>(null) }
    val showingCameo = cameoComposition != null && animatable.composition === cameoComposition

    // Keyed off what is on screen, like the cameo: the clip's last frame stays up after animate()
    var hatOffComposition by remember { mutableStateOf<LottieComposition?>(null) }
    val showingHatOff = variant is Animated.HatOff ||
        (hatOffComposition != null && animatable.composition === hatOffComposition)

    // Butler's hat overlay is positioned for his head in a 512x512 frame, so it sits her visit out.
    // In the hat-off clip he doffs his own hat, so the seasonal one sits that out too.
    val hatDrawable = if (showingCameo || showingHatOff) null else resolveHat(variant.hat, currentOccasion())

    Box(modifier = modifier) {
        when (variant) {
        is Static -> Image(
            imageVector = mascotVector(
                resId = when (variant) {
                    is Static.Normal -> R.drawable.mascot_normal
                    is Static.Happy -> R.drawable.mascot_happy
                    is Static.Sad -> R.drawable.mascot_sad
                    is Static.Ko -> R.drawable.mascot_ko
                }
            ),
            contentDescription = contentDescription ?: stringResource(R.string.butler_mascot_description),
            modifier = Modifier.fillMaxSize(),
        )

        is Animated -> {
            val userActivity = LocalUserActivity.current
            val animatedDescription = contentDescription ?: stringResource(
                if (showingCameo) R.string.butler_mascot_animation_cameo_description else variant.description
            )
            // SD Maid's artwork fills only the middle of its 1080x1920 canvas, so fitting that
            // canvas into Butler's square slot would draw her at half his size. Cropping the empty
            // canvas away instead lands her within a few percent of him.
            val contentScale = if (showingCameo || variant is Animated.Cameo) {
                ContentScale.Crop
            } else {
                ContentScale.Fit
            }
            val semanticsModifier = Modifier
                .fillMaxSize()
                .preferredFrameRate(MASCOT_FRAME_RATE)
                .semantics { this.contentDescription = animatedDescription }

            when (variant) {
                is Animated.RandomCycling -> {
                    val context = LocalContext.current
                    val night = isNight()
                    val suit = mascotSuitColor()
                    val prop = MascotProp.forOccasion(currentOccasion())

                    // Butler's clips are pure vector, but SD Maid's is built from raster layers and
                    // loadComposition() drops those - she renders as a lone coffee cup. Composing her
                    // only once the draw is won keeps Butler's clips on the on-demand path.
                    var cameoRequested by remember { mutableStateOf(false) }
                    var cameoSettled by remember { mutableStateOf(false) }
                    if (cameoRequested) {
                        val result = rememberLottieComposition(RawRes(R.raw.mascot_lottie_cameo_sdmaid))
                        LaunchedEffect(result) {
                            // await() also completes on a parse failure, where the value stays null
                            cameoComposition = runCatching { result.await() }.getOrNull()
                            cameoSettled = true
                        }
                    }

                    LaunchedEffect(variant, userActivity, night, suit, prop) {
                        val isUserActive = userActivity.isActive(MASCOT_IDLE_AFTER)
                        while (currentCoroutineContext().isActive) {
                            // A Lottie frame invalidates the whole Compose view, so an unattended
                            // screen would redraw at panel rate forever. Rest until someone looks.
                            isUserActive.first { it }

                            var animated = false
                            if (MascotCameo.claim()) {
                                cameoRequested = true
                                // Waits for the load to settle either way, so a failed parse falls
                                // through to a Butler clip instead of stalling the cycle forever
                                snapshotFlow { cameoSettled }.first { it }
                                cameoComposition?.let {
                                    animated = true
                                    animatable.animate(
                                        composition = it,
                                        iterations = 1,
                                        speed = variant.speed,
                                    )
                                }
                            }
                            if (!animated) {
                                // Load on demand, one at a time - parsing all upfront saturates the CPU during startup
                                for (resId in randomCyclingSequences.random()) {
                                    val composition = loadComposition(context, resId, night, suit, prop) ?: continue
                                    if (resId == R.raw.mascot_lottie_hatoff) hatOffComposition = composition
                                    animated = true
                                    animatable.animate(
                                        composition = composition,
                                        iterations = 1,
                                        speed = variant.speed,
                                    )
                                }
                            }
                            if (!animated) {
                                delay(1.seconds)
                                continue
                            }
                            if (!variant.loop) break
                            // Jittered so several on-screen mascots don't fall into lockstep
                            delay(variant.loopDelay.jittered())
                        }
                    }

                    if (animatable.composition != null) {
                        LottieAnimation(
                            composition = animatable.composition,
                            progress = { animatable.progress },
                            modifier = semanticsModifier,
                            contentScale = contentScale,
                        )
                    } else {
                        Image(
                            imageVector = mascotVector(R.drawable.mascot_normal),
                            contentDescription = animatedDescription,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }

                is Animated.Sleep -> when (variant) {
                    is Animated.Sleep.EyesClose -> {
                        val composition = rememberButlerComposition(R.raw.mascot_lottie_sleep_sleeping)
                        LottieAnimation(
                            composition = composition,
                            modifier = semanticsModifier,
                            iterations = 1,
                            speed = variant.speed,
                        )
                    }

                    is Animated.Sleep.Snoring -> {
                        val composition = rememberButlerComposition(R.raw.mascot_lottie_sleep_snoring)
                        LottieAnimation(
                            composition = composition,
                            modifier = semanticsModifier,
                            iterations = 1,
                            speed = variant.speed,
                        )
                    }

                    is Animated.Sleep.WakeUp -> {
                        val composition = rememberButlerComposition(R.raw.mascot_lottie_sleep_waking)
                        LottieAnimation(
                            composition = composition,
                            modifier = semanticsModifier,
                            iterations = 1,
                            speed = variant.speed,
                        )
                    }
                }

                else -> {
                    val composition = when (variant) {
                        // Her clip carries raster layers, which only the RawRes spec loads
                        is Animated.Cameo -> rememberLottieComposition(RawRes(R.raw.mascot_lottie_cameo_sdmaid)).value
                        is Animated.Wink -> rememberButlerComposition(R.raw.mascot_lottie_wink)
                        is Animated.Greeting -> rememberButlerComposition(R.raw.mascot_lottie_greeting)
                        is Animated.Drink -> rememberButlerComposition(
                            if (variant.standalone) R.raw.mascot_lottie_drink_standalone else R.raw.mascot_lottie_drink
                        )
                        is Animated.HatOff -> rememberButlerComposition(R.raw.mascot_lottie_hatoff)
                        is Animated.MoustacheStroke -> rememberButlerComposition(R.raw.mascot_lottie_moustache_stroke)
                        is Animated.Sleep -> error("Handled above")
                        is Animated.RandomCycling -> error("Handled above")
                    }

                    LaunchedEffect(composition, variant.loop, variant.loopDelay, variant.speed, userActivity) {
                        composition ?: return@LaunchedEffect
                        if (variant.loop) {
                            val isUserActive = userActivity.isActive(MASCOT_IDLE_AFTER)
                            while (currentCoroutineContext().isActive) {
                                isUserActive.first { it }
                                animatable.animate(
                                    composition = composition,
                                    iterations = 1,
                                    speed = variant.speed,
                                )
                                if (variant.loopDelay > Duration.ZERO) {
                                    delay(variant.loopDelay.inWholeMilliseconds)
                                }
                            }
                        } else {
                            animatable.animate(
                                composition = composition,
                                iterations = 1,
                                speed = variant.speed,
                            )
                        }
                    }

                    // Compositions parse off the main thread, so the animatable has none for the
                    // first frames and LottieAnimation would draw nothing - a hole wherever the
                    // mascot is sized. Hold the neutral pose until it resolves, as RandomCycling does.
                    if (animatable.composition != null) {
                        LottieAnimation(
                            composition = animatable.composition,
                            progress = { animatable.progress },
                            modifier = semanticsModifier,
                            contentScale = contentScale,
                        )
                    } else {
                        Image(
                            imageVector = mascotVector(R.drawable.mascot_normal),
                            contentDescription = animatedDescription,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }

        if (hatDrawable != null) {
            Image(
                painter = painterResource(id = hatDrawable),
                contentDescription = null,
                modifier = Modifier.fillMaxSize().testTag(MASCOT_HAT_TEST_TAG),
            )
        }
    }
}

sealed interface ButlerMascotMode {
    enum class Hat {
        AUTO,
        PARTY,
        XMAS,
        HALLOWEEN,
        ST_PATRICKS,
        APRIL_FOOLS,
        OKTOBERFEST,
        NO_HAT,
    }

    val hat: Hat
        get() = Hat.AUTO

    sealed interface Static : ButlerMascotMode {
        data class Normal(override val hat: Hat = Hat.AUTO) : Static
        data class Happy(override val hat: Hat = Hat.AUTO) : Static
        data class Sad(override val hat: Hat = Hat.AUTO) : Static
        data class Ko(override val hat: Hat = Hat.AUTO) : Static
    }

    sealed interface Animated : ButlerMascotMode {
        val loop: Boolean
        val loopDelay: Duration
        val speed: Float
        val description: Int

        data class RandomCycling(
            override val loop: Boolean = true,
            override val loopDelay: Duration = 15.seconds,
            override val speed: Float = 1f,
            override val hat: Hat = Hat.AUTO,
        ) : Animated {
            override val description: Int = R.string.butler_mascot_animation_random_description
        }

        data class Wink(
            override val loop: Boolean = true,
            override val loopDelay: Duration = 3.seconds,
            override val speed: Float = 1f,
            override val hat: Hat = Hat.AUTO,
        ) : Animated {
            override val description: Int = R.string.butler_mascot_animation_wink_description
        }

        data class Greeting(
            override val loop: Boolean = true,
            override val loopDelay: Duration = 3.seconds,
            override val speed: Float = 1f,
            override val hat: Hat = Hat.AUTO,
        ) : Animated {
            override val description: Int = R.string.butler_mascot_animation_greeting_description
        }

        data class HatOff(
            override val loop: Boolean = true,
            override val loopDelay: Duration = 3.seconds,
            override val speed: Float = 1f,
            override val hat: Hat = Hat.AUTO,
        ) : Animated {
            override val description: Int = R.string.butler_mascot_animation_hatoff_description
        }

        data class Drink(
            override val loop: Boolean = true,
            override val loopDelay: Duration = 3.seconds,
            override val speed: Float = 1f,
            val standalone: Boolean = false,
            override val hat: Hat = Hat.AUTO,
        ) : Animated {
            override val description: Int = R.string.butler_mascot_animation_drink_description
        }

        data class MoustacheStroke(
            override val loop: Boolean = true,
            override val loopDelay: Duration = 3.seconds,
            override val speed: Float = 1f,
            override val hat: Hat = Hat.AUTO,
        ) : Animated {
            override val description: Int = R.string.butler_mascot_animation_moustache_description
        }

        data class Cameo(
            override val loop: Boolean = false,
            override val loopDelay: Duration = Duration.ZERO,
            override val speed: Float = 1f,
        ) : Animated {
            override val hat: Hat = Hat.NO_HAT
            override val description: Int = R.string.butler_mascot_animation_cameo_description
        }

        sealed interface Sleep : Animated {
            override val loop: Boolean get() = false
            override val loopDelay: Duration get() = Duration.ZERO
            override val speed: Float get() = 1f

            data class EyesClose(override val hat: Hat = Hat.AUTO) : Sleep {
                override val description: Int = R.string.butler_mascot_animation_sleep_closing_description
            }

            data class Snoring(override val hat: Hat = Hat.AUTO) : Sleep {
                override val description: Int = R.string.butler_mascot_animation_sleep_snoring_description
            }

            data class WakeUp(override val hat: Hat = Hat.AUTO) : Sleep {
                override val description: Int = R.string.butler_mascot_animation_sleep_waking_description
            }
        }
    }
}


@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun ButlerMascotStaticPreview() {
    Column {
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Normal(hat = Hat.AUTO)
        )
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Happy(hat = Hat.NO_HAT)
        )
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Sad(hat = Hat.PARTY)
        )
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Ko(hat = Hat.XMAS)
        )
    }
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun ButlerMascotAnimatedPreview() {
    ButlerMascot(Modifier.size(96.dp), variant = Animated.RandomCycling())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Wink())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Greeting())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Drink())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.MoustacheStroke())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Sleep.EyesClose())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Sleep.Snoring())
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Sleep.WakeUp())
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun ButlerMascotCameoPreview() {
    ButlerMascot(Modifier.size(96.dp), variant = Animated.Cameo())
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun ButlerMascotOccasionHatsPreview() {
    Column {
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Normal(hat = Hat.HALLOWEEN),
        )
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Normal(hat = Hat.ST_PATRICKS),
        )
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Normal(hat = Hat.APRIL_FOOLS),
        )
        ButlerMascot(
            Modifier.size(96.dp),
            variant = Static.Normal(hat = Hat.OKTOBERFEST),
        )
    }
}

@Preview2
@ComposePreviewWrapper(ButlerPreviewWrapper::class)
@Composable
private fun ButlerMascotOccasionDrinksPreview() {
    Column {
        Occasions.Period.entries.forEach { occasion ->
            CompositionLocalProvider(LocalMascotOccasion provides occasion) {
                ButlerMascot(
                    Modifier.size(96.dp),
                    variant = Animated.Drink(standalone = true),
                )
            }
        }
    }
}
