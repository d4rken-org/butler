package eu.darken.butler.common.compose

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.airbnb.lottie.compose.LottieAnimation
import eu.darken.butler.common.Occasions
import eu.darken.butler.common.R
import eu.darken.butler.common.debug.logging.Logging.Priority.WARN
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.theming.ButlerTheme
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemeState

/**
 * Shows one mascot pose for screenshots, see tools/mascot-hats/capture.sh. Clips load through
 * rememberButlerComposition, as ButlerMascot does, and hold one frame.
 */
class MascotCaptureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val clipName = intent.getStringExtra("clip") ?: "static"
        val occasionName = intent.getStringExtra("occasion") ?: Occasions.Period.NONE.name
        val occasion = Occasions.Period.entries.firstOrNull { it.name == occasionName }
        val frame = intent.getFloatExtra("frame", 0f)
        if (clipName !in CLIPS || occasion == null || !frame.isFinite()) {
            log(TAG, WARN) { "Can't show clip=$clipName occasion=$occasionName frame=$frame" }
            finish()
            return
        }
        val resId = CLIPS.getValue(clipName)
        val size = intent.getIntExtra("size", 320).coerceIn(16, 1024)
        val mode = if (intent.getBooleanExtra("dark", false)) ThemeMode.DARK else ThemeMode.LIGHT
        setContent {
            ButlerTheme(ThemeState(mode = mode)) {
                Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), Alignment.Center) {
                    CompositionLocalProvider(LocalMascotOccasion provides occasion) {
                        val modifier = Modifier.size(size.dp)
                        when (resId) {
                            null -> ButlerMascot(modifier)
                            else -> {
                                val hat = resolveHat(ButlerMascotMode.Hat.AUTO, occasion)
                                val composition = rememberButlerComposition(resId, hat)
                                if (composition != null) {
                                    LottieAnimation(
                                        composition = composition,
                                        progress = { composition.getProgressForFrame(frame) },
                                        modifier = modifier,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        private val TAG = logTag("Mascot", "Capture")

        // null shows the static drawable
        private val CLIPS: Map<String, Int?> = mapOf(
            "static" to null,
            "drink" to R.raw.mascot_lottie_drink,
            "standalone" to R.raw.mascot_lottie_drink_standalone,
            "hatoff" to R.raw.mascot_lottie_hatoff,
            "greeting" to R.raw.mascot_lottie_greeting,
            "wink" to R.raw.mascot_lottie_wink,
            "moustache" to R.raw.mascot_lottie_moustache_stroke,
            "sleeping" to R.raw.mascot_lottie_sleep_sleeping,
            "snoring" to R.raw.mascot_lottie_sleep_snoring,
            "waking" to R.raw.mascot_lottie_sleep_waking,
        )
    }
}
