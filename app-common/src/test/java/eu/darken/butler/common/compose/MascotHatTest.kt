package eu.darken.butler.common.compose

import eu.darken.butler.common.Occasions.Period
import eu.darken.butler.common.compose.ButlerMascotMode.Hat
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class MascotHatTest : BaseTest() {

    @Test
    fun `every occasion has its own hat`() {
        resolveHat(Hat.AUTO, Period.HALLOWEEN) shouldBe MascotHat.HALLOWEEN
        resolveHat(Hat.AUTO, Period.ST_PATRICKS) shouldBe MascotHat.ST_PATRICKS
        resolveHat(Hat.AUTO, Period.APRIL_FOOLS) shouldBe MascotHat.APRIL_FOOLS
        resolveHat(Hat.AUTO, Period.OKTOBERFEST) shouldBe MascotHat.OKTOBERFEST
        resolveHat(Hat.AUTO, Period.XMAS) shouldBe MascotHat.XMAS
        resolveHat(Hat.AUTO, Period.NEW_YEAR) shouldBe MascotHat.PARTY

        val occasions = Period.entries.filter { it != Period.NONE }
        occasions.mapNotNull { resolveHat(Hat.AUTO, it) }.toSet() shouldBe MascotHat.entries.toSet()
    }

    @Test
    fun `no occasion means the bowler`() {
        resolveHat(Hat.AUTO, Period.NONE).shouldBeNull()
    }

    @Test
    fun `an explicit hat ignores the occasion`() {
        Period.entries.forEach { occasion ->
            resolveHat(Hat.XMAS, occasion) shouldBe MascotHat.XMAS
            resolveHat(Hat.PARTY, occasion) shouldBe MascotHat.PARTY
            resolveHat(Hat.NO_HAT, occasion).shouldBeNull()
        }
    }
}
