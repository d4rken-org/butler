package eu.darken.butler.common.coil.fetchers

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.createBitmap
import androidx.core.graphics.withTranslation
import coil3.request.Options
import coil3.size.Dimension
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.asLog
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.files.APathLookup
import eu.darken.butler.common.files.GatewaySwitch
import eu.darken.butler.common.files.MimeInfo
import eu.darken.butler.common.files.preview.PreviewBudget
import eu.darken.butler.common.files.text.TextDecoder
import eu.darken.butler.common.theming.ThemeColorProvider
import eu.darken.butler.common.theming.ThemeMode
import eu.darken.butler.common.theming.ThemeState
import eu.darken.butler.main.core.AppTheme
import okio.buffer
import okio.use
import javax.inject.Inject

/**
 * Generates bitmap previews of text files for display in file explorers.
 * Creates a rendered preview showing the first few lines of text content.
 */
class TextPreviewGenerator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val gatewaySwitch: GatewaySwitch,
    private val appTheme: AppTheme,
) {

    private class ThemeColors(val themeState: ThemeState, val isDark: Boolean, val background: Int, val text: Int)

    @Volatile private var lastColors: ThemeColors? = null

    private fun colorsFor(themeState: ThemeState): ThemeColors {
        val isDark = when (themeState.mode) {
            ThemeMode.SYSTEM -> (context.resources.configuration.uiMode and
                Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
            ThemeMode.DARK -> true
            ThemeMode.LIGHT -> false
        }
        lastColors?.takeIf { it.themeState == themeState && it.isDark == isDark }?.let { return it }

        val colorScheme = ThemeColorProvider.getColorScheme(
            seed = themeState.themeSeed,
            style = themeState.style,
            dark = isDark,
        )
        return ThemeColors(themeState, isDark, colorScheme.background.toArgb(), colorScheme.onBackground.toArgb())
            .also { lastColors = it }
    }

    /** [MimeInfo] owns the table, so a thumbnail never disagrees with the rest of the app. */
    fun isTextPreviewable(mimeType: String): Boolean = MimeInfo(mimeType).isText

    companion object {
        private val TAG = logTag("Coil", "Fetcher", "Path", "Text")
    }

    /**
     * Generate a bitmap preview of a text file.
     *
     * @param lookup The file to preview
     * @param options Coil request options containing target size (optional)
     * @param themeState the theme the preview is cached under, so key and colors can't disagree
     * @return Bitmap containing rendered text preview
     */
    suspend fun generate(
        lookup: APathLookup<*>,
        options: Options? = null,
        themeState: ThemeState = appTheme.current,
    ): Bitmap? {
        log(TAG) { "Generating text preview for: ${lookup.path}" }

        // Extract dimensions from Coil options if available
        val (width, height) = extractDimensions(options)
        log(TAG) { "Target dimensions: ${width}×${height}px" }

        val textContent = readTextContent(lookup) ?: return null

        val colors = colorsFor(themeState)
        return renderTextToBitmap(textContent, width, height, colors.background, colors.text)
    }

    private fun extractDimensions(options: Options?): Pair<Int, Int> {
        if (options == null) return 512 to 512

        // Clamp via PreviewBudget so a Size.ORIGINAL / oversized request can't allocate an unbounded
        // bitmap (undefined stays at the previous 512 default).
        val width = (options.size.width as? Dimension.Pixels)?.px ?: 0
        val height = (options.size.height as? Dimension.Pixels)?.px ?: 0
        return PreviewBudget.resolveEdge(width, default = 512) to PreviewBudget.resolveEdge(height, default = 512)
    }

    internal suspend fun readTextContent(lookup: APathLookup<*>, maxBytes: Int = 4096): String? = try {
        gatewaySwitch.file(lookup.lookedUp, readWrite = false).use { handle ->
            handle.source().buffer().use { source ->
                val buffer = ByteArray(maxBytes)
                var filled = 0
                while (filled < maxBytes) {
                    val read = source.read(buffer, filled, maxBytes - filled)
                    if (read == -1) break
                    filled += read
                }
                val truncated = filled == maxBytes && !source.exhausted()

                when (val result = TextDecoder.decode(buffer.copyOf(filled), truncated)) {
                    is TextDecoder.Result.Decoded -> {
                        val lines = result.text.lines()
                        val maxLines = 50
                        if (lines.size > maxLines) {
                            lines.take(maxLines).joinToString("\n") + "\n..."
                        } else {
                            result.text
                        }
                    }

                    TextDecoder.Result.Binary -> null
                }
            }
        }
    } catch (e: Exception) {
        log(TAG, WARN) { "Failed to read text content: ${e.asLog()}" }
        null
    }

    private fun renderTextToBitmap(
        text: String,
        width: Int,
        height: Int,
        backgroundColor: Int,
        textColor: Int
    ): Bitmap {
        val bitmap = createBitmap(width, height)
        val canvas = Canvas(bitmap)

        // Draw background with theme color
        canvas.drawColor(backgroundColor)

        // Setup text paint with theme color
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            color = textColor
            textSize = 6 * context.resources.displayMetrics.scaledDensity
            typeface = Typeface.MONOSPACE
            isAntiAlias = true
        }

        // Calculate usable area with padding
        val paddingPx = 2 * context.resources.displayMetrics.density
        val textWidth = width - (paddingPx * 2).toInt()
        val textHeight = height - (paddingPx * 2).toInt()

        // Create static layout for multiline text
        val staticLayout = StaticLayout.Builder.obtain(
            text,
            0,
            text.length.coerceAtMost(4000),
            textPaint,
            textWidth
        )
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setLineSpacing(0f, 1.1f)
            .setIncludePad(true)
            .build()

        // Draw text with padding offset
        canvas.withTranslation(paddingPx, paddingPx) {
            // Clip to prevent text overflow
            clipRect(0f, 0f, textWidth.toFloat(), textHeight.toFloat())

            staticLayout.draw(this)
        }

        log(TAG) { "Generated text preview bitmap: ${width}×${height}px, ${text.length} chars" }

        return bitmap
    }

}