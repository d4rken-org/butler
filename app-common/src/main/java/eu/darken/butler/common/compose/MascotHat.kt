package eu.darken.butler.common.compose

import androidx.annotation.DrawableRes
import androidx.annotation.RawRes
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorPath
import eu.darken.butler.common.R
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * Seasonal hats that take the bowler's place, in the static drawables and in every clip.
 *
 * Both forms come from `tools/mascot-hats/generate.py` and sit where the static bowler sits on the
 * 512 canvas: [vector] replaces the drawables' `bowler` path, [shapes] replace the clips' bowler group.
 */
internal enum class MascotHat(@DrawableRes val vector: Int, @RawRes val shapes: Int) {
    PARTY(R.drawable.mascot_bowler_hat_party, R.raw.mascot_bowler_hat_party),
    XMAS(R.drawable.mascot_bowler_hat_xmas, R.raw.mascot_bowler_hat_xmas),
    HALLOWEEN(R.drawable.mascot_bowler_hat_halloween, R.raw.mascot_bowler_hat_halloween),
    ST_PATRICKS(R.drawable.mascot_bowler_hat_stpatricks, R.raw.mascot_bowler_hat_stpatricks),
    APRIL_FOOLS(R.drawable.mascot_bowler_hat_aprilfools, R.raw.mascot_bowler_hat_aprilfools),
    OKTOBERFEST(R.drawable.mascot_bowler_hat_oktoberfest, R.raw.mascot_bowler_hat_oktoberfest),
    ;

    companion object {
        const val BOWLER_GROUP = "Group 16"
        const val BOWLER_PATH = "bowler"
        const val HAT_GROUP = "seasonal hat"

        /**
         * Clips that draw the seasonal hat above its siblings, the arm among them, so the raised hand
         * holds it from behind. The hat-off clip keeps the hand in front, gripping the brim.
         */
        val HAT_IN_FRONT_CLIPS = setOf(R.raw.mascot_lottie_greeting)

        // Vertex box of the static drawables' bowler path, pinned by MascotHatSwapTest
        internal const val STATIC_BOWLER_CENTER_X = 173.295
        internal const val STATIC_BOWLER_CENTER_Y = 94.29
        internal const val STATIC_BOWLER_WIDTH = 103.61

        /**
         * Replaces the bowler group's shapes in [clip] with [shapes], keeping the group's own
         * transform, which carries the bowler's motion. The clips draw the bowler in its own local
         * space and at their own scale, so the hat is fitted to the bowler's vertex box there.
         * [inFront] moves the hat above its siblings, the arm among them.
         */
        fun swap(clip: String, shapes: String, inFront: Boolean = false): String {
            val root = Json.parseToJsonElement(clip).jsonObject
            val hat = Json.parseToJsonElement(shapes).jsonArray
            val layers = root.getValue("layers").jsonArray.map { element ->
                val layer = element.jsonObject
                val items = layer["shapes"]?.jsonArray ?: return@map layer
                JsonObject(layer + ("shapes" to swapIn(items, hat, inFront)))
            }
            return JsonObject(root + ("layers" to JsonArray(layers))).toString()
        }

        private val JsonObject.type: String? get() = this["ty"]?.jsonPrimitive?.content

        private val JsonObject.isBowler: Boolean
            get() = type == "gr" && this["nm"]?.jsonPrimitive?.content == BOWLER_GROUP

        private fun swapIn(items: JsonArray, hat: JsonArray, inFront: Boolean): JsonArray {
            val swapped = items.map { element ->
                val item = element.jsonObject
                when {
                    item.type != "gr" -> item
                    item.isBowler -> wearHat(item, hat)
                    else -> JsonObject(item + ("it" to swapIn(item.getValue("it").jsonArray, hat, inFront)))
                }
            }
            // Lottie paints a group's items last to first, so the first one ends up on top
            val ordered = if (inFront) swapped.sortedByDescending { it.isBowler } else swapped
            return JsonArray(ordered)
        }

        private fun wearHat(bowler: JsonObject, hat: JsonArray): JsonObject {
            val items = bowler.getValue("it").jsonArray.map { it.jsonObject }
            val vertices = items.single { it.type == "sh" }
                .getValue("ks").jsonObject.getValue("k").jsonObject.getValue("v").jsonArray
                .map { vertex -> vertex.jsonArray.let { it[0].jsonPrimitive.double to it[1].jsonPrimitive.double } }
            val minX = vertices.minOf { it.first }
            val maxX = vertices.maxOf { it.first }
            val minY = vertices.minOf { it.second }
            val maxY = vertices.maxOf { it.second }
            val scale = (maxX - minX) / STATIC_BOWLER_WIDTH * 100
            val fit = buildJsonObject {
                put("ty", "tr")
                put("p", point((minX + maxX) / 2, (minY + maxY) / 2))
                put("a", point(STATIC_BOWLER_CENTER_X, STATIC_BOWLER_CENTER_Y))
                put("s", point(scale, scale))
                put("r", buildJsonObject { put("a", 0); put("k", 0) })
                put("o", buildJsonObject { put("a", 0); put("k", 100) })
            }
            val hatGroup = buildJsonObject {
                put("ty", "gr")
                put("nm", HAT_GROUP)
                put("it", JsonArray(hat + fit))
            }
            val kept = items.filter { it.type == "tr" }
            return JsonObject(bowler + ("it" to JsonArray(listOf(hatGroup) + kept)))
        }

        private fun point(x: Double, y: Double) = buildJsonObject {
            put("a", 0)
            put("k", buildJsonArray { add(JsonPrimitive(x)); add(JsonPrimitive(y)) })
        }
    }
}

/** Rebuilds the vector with [hat]'s paths where the bowler path was, carrying every other path over. */
internal fun ImageVector.withHat(hat: ImageVector): ImageVector {
    val builder = ImageVector.Builder(
        name = name,
        defaultWidth = defaultWidth,
        defaultHeight = defaultHeight,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        tintColor = tintColor,
        tintBlendMode = tintBlendMode,
        autoMirror = autoMirror,
    )
    root.forEach { node ->
        val path = node as? VectorPath ?: error("$name carries a group")
        when (path.name) {
            MascotHat.BOWLER_PATH -> hat.root.forEach { hatNode ->
                builder.addCopy(hatNode as? VectorPath ?: error("${hat.name} carries a group"))
            }
            else -> builder.addCopy(path)
        }
    }
    return builder.build()
}
