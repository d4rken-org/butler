package eu.darken.butler.common.compose

import android.content.Context
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathNode
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.res.vectorResource
import androidx.test.core.app.ApplicationProvider
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.airbnb.lottie.model.KeyPath
import eu.darken.butler.common.R
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelpers.BaseTest
import testhelpers.TestApplication
import kotlin.math.cos
import kotlin.math.sin

/**
 * Matches of the parsed composition's seasonal hat group inside the bowler group, or of its child
 * named [child]. Lottie drops shape items it can't parse without failing, so a parse alone proves
 * little.
 */
internal fun LottieComposition.hatKeyPaths(child: String? = null): List<KeyPath> {
    val keys = listOfNotNull("**", MascotHat.BOWLER_GROUP, MascotHat.HAT_GROUP, child)
    return LottieDrawable().apply { setComposition(this@hatKeyPaths) }.resolveKeyPath(KeyPath(*keys.toTypedArray()))
}

/**
 * The hat finds the bowler by group and path name, which nothing in the artwork promises. A
 * re-export that renames them would leave him in his bowler; these tests make that loud.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = TestApplication::class, sdk = [34])
class MascotHatSwapTest : BaseTest() {

    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private fun rawJson(resId: Int): String =
        context.resources.openRawResource(resId).bufferedReader().use { it.readText() }

    private fun root(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

    private val JsonObject.name: String? get() = this["nm"]?.jsonPrimitive?.content
    private val JsonObject.type: String? get() = this["ty"]?.jsonPrimitive?.content
    private val JsonObject.items: List<JsonObject> get() = getValue("it").jsonArray.map { it.jsonObject }

    /** Every shape group of every layer, with the list it sits in. */
    private fun groups(json: String): List<Pair<List<JsonObject>, JsonObject>> {
        val out = mutableListOf<Pair<List<JsonObject>, JsonObject>>()
        fun walk(items: List<JsonObject>) {
            items.filter { it.type == "gr" }.forEach { group ->
                out += items to group
                walk(group.items)
            }
        }
        root(json).getValue("layers").jsonArray.forEach { layer ->
            layer.jsonObject["shapes"]?.jsonArray?.let { shapes -> walk(shapes.map { it.jsonObject }) }
        }
        return out
    }

    private fun bowlers(json: String) = groups(json).filter { it.second.name == MascotHat.BOWLER_GROUP }

    /** Drops the bowler group's shapes, so two clips compare equal wherever the swap must not reach. */
    private fun withoutBowlerShapes(json: String): JsonElement {
        fun strip(element: JsonElement): JsonElement = when (element) {
            is JsonObject -> when {
                element.type == "gr" && element.name == MascotHat.BOWLER_GROUP ->
                    JsonObject(element + ("it" to JsonArray(element.items.filter { it.type == "tr" })))

                else -> JsonObject(element.mapValues { strip(it.value) })
            }

            is JsonArray -> JsonArray(element.map { strip(it) })
            else -> element
        }
        return strip(root(json))
    }

    @Test
    fun `every clip carries one bowler group with one path`() {
        CLIPS.forEach { clip ->
            withClue(context.resources.getResourceEntryName(clip)) {
                val bowlers = bowlers(rawJson(clip))
                bowlers.size shouldBe 1
                bowlers.single().second.items.count { it.type == "sh" } shouldBe 1
            }
        }
    }

    @Test
    fun `the swap replaces only the bowler's shapes`() {
        CLIPS.forEach { clip ->
            MascotHat.entries.forEach { hat ->
                withClue("${context.resources.getResourceEntryName(clip)} with $hat") {
                    val original = rawJson(clip)
                    val swapped = MascotHat.swap(original, rawJson(hat.shapes))

                    withoutBowlerShapes(swapped) shouldBe withoutBowlerShapes(original)
                    val bowler = bowlers(swapped).single().second
                    bowler.items.map { it.type } shouldBe listOf("gr", "tr")
                    bowler.items.last() shouldBe bowlers(original).single().second.items.single { it.type == "tr" }
                    val hatGroup = bowler.items.first()
                    hatGroup.name shouldBe MascotHat.HAT_GROUP
                    JsonArray(hatGroup.items.dropLast(1)) shouldBe Json.parseToJsonElement(rawJson(hat.shapes))
                }
            }
        }
    }

    @Test
    fun `in front, only the hat moves above the arm`() {
        MascotHat.HAT_IN_FRONT_CLIPS.forEach { clip ->
            val behind = bowlers(MascotHat.swap(rawJson(clip), rawJson(MascotHat.XMAS.shapes))).single()
            val front = bowlers(MascotHat.swap(rawJson(clip), rawJson(MascotHat.XMAS.shapes), inFront = true)).single()

            front.first.first() shouldBe front.second
            front.first.drop(1) shouldBe behind.first.filterNot { it === behind.second }
        }
    }

    private fun value(property: JsonObject): List<Double> {
        val k = property.getValue("k")
        // Animated transforms start at their rest pose
        val rest = if (property["a"]?.jsonPrimitive?.content == "1") k.jsonArray[0].jsonObject.getValue("s") else k
        return if (rest is JsonArray) rest.map { it.jsonPrimitive.double } else listOf(rest.jsonPrimitive.double)
    }

    private fun transform(tr: JsonObject, x: Double, y: Double): Pair<Double, Double> {
        val p = value(tr.getValue("p").jsonObject)
        val a = value(tr.getValue("a").jsonObject)
        val s = value(tr.getValue("s").jsonObject)
        val r = Math.toRadians(value(tr.getValue("r").jsonObject).single())
        val sx = (x - a[0]) * s[0] / 100
        val sy = (y - a[1]) * s[1] / 100
        return p[0] + sx * cos(r) - sy * sin(r) to p[1] + sx * sin(r) + sy * cos(r)
    }

    /** Bowler-local point to the clip's canvas at its first frame, through the group and its layer. */
    private fun toCanvas(json: String, x: Double, y: Double): Pair<Double, Double> {
        val layer = root(json).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.toString().contains("\"nm\":\"${MascotHat.BOWLER_GROUP}\"") }
        val group = bowlers(json).single().second.items.single { it.type == "tr" }
        val (gx, gy) = transform(group, x, y)
        return transform(layer.getValue("ks").jsonObject, gx, gy)
    }

    @Test
    fun `the hat lands on each clip's bowler at its size`() {
        CLIPS.forEach { clip ->
            withClue(context.resources.getResourceEntryName(clip)) {
                val original = rawJson(clip)
                val vertices = bowlers(original).single().second.items.single { it.type == "sh" }
                    .getValue("ks").jsonObject.getValue("k").jsonObject.getValue("v").jsonArray
                    .map { v -> v.jsonArray.let { it[0].jsonPrimitive.double to it[1].jsonPrimitive.double } }
                val minX = vertices.minOf { it.first }
                val maxX = vertices.maxOf { it.first }
                val midY = (vertices.minOf { it.second } + vertices.maxOf { it.second }) / 2
                val centre = toCanvas(original, (minX + maxX) / 2, midY)
                val width = toCanvas(original, maxX, 0.0).first - toCanvas(original, minX, 0.0).first

                val swapped = MascotHat.swap(original, rawJson(MascotHat.XMAS.shapes))
                val fit = bowlers(swapped).single().second.items.first().items.last()
                fun hatOnCanvas(x: Double, y: Double): Pair<Double, Double> =
                    transform(fit, x, y).let { (lx, ly) -> toCanvas(swapped, lx, ly) }
                val cx = MascotHat.STATIC_BOWLER_CENTER_X
                val cy = MascotHat.STATIC_BOWLER_CENTER_Y
                val half = MascotHat.STATIC_BOWLER_WIDTH / 2

                hatOnCanvas(cx, cy).first shouldBe (centre.first plusOrMinus 0.01)
                hatOnCanvas(cx, cy).second shouldBe (centre.second plusOrMinus 0.01)
                hatOnCanvas(cx + half, cy).first - hatOnCanvas(cx - half, cy).first shouldBe (width plusOrMinus 0.01)
            }
        }
    }

    @Test
    fun `every hat parses into every clip`() {
        CLIPS.forEach { clip ->
            MascotHat.entries.forEach { hat ->
                listOf(false, true).forEach { inFront ->
                    withClue("${context.resources.getResourceEntryName(clip)} with $hat, in front: $inFront") {
                        val result = LottieCompositionFactory.fromJsonStringSync(
                            MascotHat.swap(rawJson(clip), rawJson(hat.shapes), inFront),
                            null,
                        )
                        result.exception shouldBe null
                        val composition = result.value!!
                        composition.hatKeyPaths().size shouldBe 1
                        val parts = Json.parseToJsonElement(rawJson(hat.shapes)).jsonArray.map { it.jsonObject.name!! }
                        parts.shouldNotBeEmpty()
                        parts.forEach { part -> composition.hatKeyPaths(part).size shouldBe 1 }
                    }
                }
            }
        }
    }

    @Test
    fun `only the greeting draws the hat in front of the arm`() {
        MascotHat.HAT_IN_FRONT_CLIPS shouldBe setOf(R.raw.mascot_lottie_greeting)
        CLIPS.forEach { clip ->
            withClue(context.resources.getResourceEntryName(clip)) {
                val (before, bowlerBefore) = bowlers(rawJson(clip)).single()
                val dressed = dressClip(clip, rawJson(clip), null, null, MascotHat.XMAS) { rawJson(it) }
                val (after, bowlerAfter) = bowlers(dressed).single()
                val expected = if (clip == R.raw.mascot_lottie_greeting) 0 else before.indexOf(bowlerBefore)
                after.indexOf(bowlerAfter) shouldBe expected
            }
        }
    }

    @Test
    fun `a drink wears both its prop and the hat`() {
        val clip = R.raw.mascot_lottie_drink_standalone
        val dressed = dressClip(clip, rawJson(clip), null, MascotProp.STEIN, MascotHat.OKTOBERFEST) { rawJson(it) }

        val cup = root(dressed).getValue("layers").jsonArray.map { it.jsonObject }
            .single { it.name == MascotProp.CUP_LAYER }
        cup.getValue("shapes") shouldBe Json.parseToJsonElement(rawJson(MascotProp.STEIN.shapes))
        bowlers(dressed).single().second.items.first().name shouldBe MascotHat.HAT_GROUP
    }

    private fun vector(resId: Int): ImageVector = ImageVector.vectorResource(context.theme, context.resources, resId)

    private fun ImageVector.paths(): List<VectorPath> = root.map { it as VectorPath }

    @Test
    fun `every static drawable carries one bowler path`() {
        STATICS.forEach { resId ->
            withClue(context.resources.getResourceEntryName(resId)) {
                vector(resId).paths().count { it.name == MascotHat.BOWLER_PATH } shouldBe 1
            }
        }
    }

    @Test
    fun `the static bowler box matches the constants the clips are fitted with`() {
        STATICS.forEach { resId ->
            val vertices = vertices(vector(resId).paths().single { it.name == MascotHat.BOWLER_PATH }.pathData)
            val minX = vertices.minOf { it.first }
            val maxX = vertices.maxOf { it.first }
            (minX + maxX) / 2 shouldBe (MascotHat.STATIC_BOWLER_CENTER_X plusOrMinus 0.01)
            (vertices.minOf { it.second } + vertices.maxOf { it.second }) / 2 shouldBe
                (MascotHat.STATIC_BOWLER_CENTER_Y plusOrMinus 0.01)
            maxX - minX shouldBe (MascotHat.STATIC_BOWLER_WIDTH plusOrMinus 0.01)
        }
    }

    /** The on-curve points of a path, which is what the generator and the swap measure. */
    private fun vertices(nodes: List<PathNode>): List<Pair<Double, Double>> {
        var x = 0.0
        var y = 0.0
        val out = mutableListOf<Pair<Double, Double>>()
        nodes.forEach { node ->
            when (node) {
                is PathNode.MoveTo -> node.x.toDouble() to node.y.toDouble()
                is PathNode.RelativeMoveTo -> x + node.dx to y + node.dy
                is PathNode.LineTo -> node.x.toDouble() to node.y.toDouble()
                is PathNode.RelativeLineTo -> x + node.dx to y + node.dy
                is PathNode.CurveTo -> node.x3.toDouble() to node.y3.toDouble()
                is PathNode.RelativeCurveTo -> x + node.dx3 to y + node.dy3
                is PathNode.Close -> return@forEach
                else -> error("Unhandled path node $node")
            }.let { (nx, ny) ->
                x = nx
                y = ny
            }
            out += x to y
        }
        return out
    }

    @Test
    fun `the static hat takes the bowler path's place`() {
        STATICS.forEach { resId ->
            MascotHat.entries.forEach { hat ->
                val original = vector(resId).paths()
                val hatPaths = vector(hat.vector).paths()
                val dressed = vector(resId).withHat(vector(hat.vector)).paths()

                val at = original.indexOfFirst { it.name == MascotHat.BOWLER_PATH }
                dressed.map { it.pathData } shouldBe
                    original.take(at).map { it.pathData } + hatPaths.map { it.pathData } +
                    original.drop(at + 1).map { it.pathData }
            }
        }
    }

    private fun ImageVector.fills(): List<Int> =
        paths().mapNotNull { (it.fill as? SolidColor)?.value?.toArgb()?.and(0xFFFFFF) }

    private fun colorsIn(json: String): Set<Int> =
        Regex(""""c":\s*\{\s*"a":\s*0,\s*"k":\s*\[([0-9.,\s]+)]""")
            .findAll(json)
            .map { match ->
                match.groupValues[1].split(',').take(3)
                    .fold(0) { acc, channel -> (acc shl 8) or Math.round(channel.trim().toFloat() * 255) }
            }
            .toSet()

    @Test
    fun `no outfit reaches the hat's colors in a clip`() {
        MascotHat.entries.forEach { hat ->
            val hatColors = colorsIn(rawJson(hat.shapes))
            hatColors.shouldNotBeEmpty()
            // An outfit that would repaint every hat color, so a repaint after the swap can't go unnoticed
            val outfit = MascotPalette.ramp(0xB4530F, night = false) + hatColors.associateWith { MAGENTA }
            listOf(R.raw.mascot_lottie_hatoff, R.raw.mascot_lottie_greeting).forEach { clip ->
                val dressed = dressClip(clip, rawJson(clip), outfit, null, hat) { rawJson(it) }

                withClue("$hat in ${context.resources.getResourceEntryName(clip)}") {
                    colorsIn(dressed) shouldContainAll hatColors
                }
            }
        }
    }

    @Test
    fun `no outfit reaches the hat's colors in a static drawable`() {
        MascotHat.entries.forEach { hat ->
            val hatColors = vector(hat.vector).fills()
            hatColors.shouldNotBeEmpty()
            val outfit = MascotPalette.ramp(0xB4530F, night = false) + hatColors.associateWith { MAGENTA }
            val dressed = vector(R.drawable.mascot_normal).dressed(outfit, vector(hat.vector))

            withClue(hat) {
                dressed.fills() shouldContainAll hatColors
            }
        }
    }

    @Test
    fun `the outfit still dresses the rest of him`() {
        val dressed = vector(R.drawable.mascot_normal).dressed(
            MascotPalette.ramp(0xB4530F, night = false),
            vector(MascotHat.XMAS.vector),
        )
        dressed.paths().map { (it.fill as? SolidColor)?.value } shouldContainAll listOf(Color(0xFFB4530F))
    }

    companion object {
        private const val MAGENTA = 0xFF00FF

        val CLIPS = listOf(
            R.raw.mascot_lottie_drink,
            R.raw.mascot_lottie_drink_standalone,
            R.raw.mascot_lottie_greeting,
            R.raw.mascot_lottie_hatoff,
            R.raw.mascot_lottie_wink,
            R.raw.mascot_lottie_moustache_stroke,
            R.raw.mascot_lottie_sleep_sleeping,
            R.raw.mascot_lottie_sleep_snoring,
            R.raw.mascot_lottie_sleep_waking,
        )

        val STATICS = listOf(
            R.drawable.mascot_normal,
            R.drawable.mascot_happy,
            R.drawable.mascot_sad,
            R.drawable.mascot_ko,
        )
    }
}
