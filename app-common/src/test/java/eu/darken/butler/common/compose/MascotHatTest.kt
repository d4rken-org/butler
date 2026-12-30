package eu.darken.butler.common.compose

import eu.darken.butler.common.Occasions.Period
import eu.darken.butler.common.R
import eu.darken.butler.common.compose.ButlerMascotMode.Hat
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class MascotHatTest : BaseTest() {

    @Test
    fun `every occasion has its own hat`() {
        resolveHat(Hat.AUTO, Period.HALLOWEEN) shouldBe R.drawable.mascot_hat_halloween
        resolveHat(Hat.AUTO, Period.ST_PATRICKS) shouldBe R.drawable.mascot_hat_stpatricks
        resolveHat(Hat.AUTO, Period.APRIL_FOOLS) shouldBe R.drawable.mascot_hat_aprilfools
        resolveHat(Hat.AUTO, Period.OKTOBERFEST) shouldBe R.drawable.mascot_hat_oktoberfest
        resolveHat(Hat.AUTO, Period.XMAS) shouldBe R.drawable.mascot_hat_xmas
        resolveHat(Hat.AUTO, Period.NEW_YEAR) shouldBe R.drawable.mascot_hat_party

        val occasions = Period.entries.filter { it != Period.NONE }
        occasions.mapNotNull { resolveHat(Hat.AUTO, it) }.toSet().size shouldBe occasions.size
    }

    @Test
    fun `no occasion means no hat`() {
        resolveHat(Hat.AUTO, Period.NONE).shouldBeNull()
    }

    @Test
    fun `an explicit hat ignores the occasion`() {
        Period.entries.forEach { occasion ->
            resolveHat(Hat.XMAS, occasion) shouldBe R.drawable.mascot_hat_xmas
            resolveHat(Hat.PARTY, occasion) shouldBe R.drawable.mascot_hat_party
            resolveHat(Hat.NO_HAT, occasion).shouldBeNull()
        }
    }
}
