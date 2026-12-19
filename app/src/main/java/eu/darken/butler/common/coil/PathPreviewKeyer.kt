package eu.darken.butler.common.coil

import android.content.Context
import android.content.res.Configuration
import androidx.compose.ui.graphics.toArgb
import coil3.key.Keyer
import coil3.request.Options
import coil3.size.Dimension
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.butler.common.files.APathLookup
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.main.core.AppTheme
import java.util.Locale
import javax.inject.Inject

/**
 * Cache keyer for APathLookup that includes theme state.
 * Ensures text previews are cached separately per theme to avoid showing
 * stale bitmaps with wrong theme colors after theme changes.
 */
class PathPreviewKeyer @Inject constructor(
    @ApplicationContext private val context: Context,
    private val appTheme: AppTheme,
) : Keyer<APathLookup<*>> {

    override fun key(data: APathLookup<*>, options: Options): String = key(data, options, appTheme.current)

    fun key(data: APathLookup<*>, options: Options, themeState: ThemeState): String {
        val sizeWidth = (options.size.width as? Dimension.Pixels)?.px ?: 0
        val sizeHeight = (options.size.height as? Dimension.Pixels)?.px ?: 0

        // Include path, theme, request size, plus file size + mtime so a replaced file at the same
        // path invalidates its cached (generated) preview.
        // Format: "path-preview-<path-hash>-<mode>[-day|-night]-<style>-<color>-<seedRgb>-<palette>-<w>x<h>-<bytes>-<mtimeMs>"
        return buildString {
            append("path-preview-")
            append(data.path.hashCode())
            append("-")
            append(themeState.mode.name.lowercase())
            // SYSTEM renders light or dark depending on the device, so the key has to say which.
            if (themeState.mode == ThemeMode.SYSTEM) {
                val night = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
                    Configuration.UI_MODE_NIGHT_YES
                append(if (night) "-night" else "-day")
            }
            append("-")
            append(themeState.style.name.lowercase())
            append("-")
            append(themeState.color.name.lowercase())
            append("-")
            // The color name alone collapses every custom seed and palette onto one key.
            append("%06x".format(Locale.ROOT, themeState.themeSeed.seed.toArgb() and 0xFFFFFF))
            append("-")
            append(themeState.themeSeed.palette.name.lowercase())
            append("-")
            append(sizeWidth)
            append("x")
            append(sizeHeight)
            append("-")
            append(data.size ?: -1L)
            append("-")
            append(data.modifiedAt?.toEpochMilliseconds() ?: -1L)
        }
    }
}
