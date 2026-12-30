package eu.darken.butler.common

import eu.darken.butler.common.Occasions.Period
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import kotlin.random.Random

class SlogansTest : BaseTest() {

    private fun drawn(occasion: Period): Set<Int> {
        val random = Random(42)
        return List(200) { Slogans.randomRes(occasion, random) }.toSet()
    }

    @Test
    fun `outside an occasion only general slogans are drawn`() {
        drawn(Period.NONE) shouldBe setOf(
            R.string.slogan_general_message_0,
            R.string.slogan_general_message_1,
            R.string.slogan_general_message_2,
            R.string.slogan_general_message_3,
            R.string.slogan_general_message_4,
            R.string.slogan_general_message_5,
            R.string.slogan_general_message_6,
            R.string.slogan_general_message_7,
            R.string.slogan_general_message_8,
            R.string.slogan_general_message_9,
        )
    }

    @Test
    fun `during an occasion only its own slogans are drawn`() {
        drawn(Period.HALLOWEEN) shouldBe setOf(
            R.string.slogan_halloween_message_0,
            R.string.slogan_halloween_message_1,
        )
        drawn(Period.ST_PATRICKS) shouldBe setOf(
            R.string.slogan_stpatricks_message_0,
            R.string.slogan_stpatricks_message_1,
        )
        drawn(Period.APRIL_FOOLS) shouldBe setOf(
            R.string.slogan_aprilfools_message_0,
            R.string.slogan_aprilfools_message_1,
        )
        drawn(Period.OKTOBERFEST) shouldBe setOf(
            R.string.slogan_oktoberfest_message_0,
            R.string.slogan_oktoberfest_message_1,
        )
        drawn(Period.XMAS) shouldBe setOf(
            R.string.slogan_xmas_message_0,
            R.string.slogan_xmas_message_1,
        )
        drawn(Period.NEW_YEAR) shouldBe setOf(R.string.slogan_newyear_message_0)
    }
}
