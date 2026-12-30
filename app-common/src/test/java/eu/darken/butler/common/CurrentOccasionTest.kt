package eu.darken.butler.common

import eu.darken.butler.common.Occasions.Period
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class CurrentOccasionTest : BaseTest() {

    @Test
    fun `override parsing trims and ignores case`() {
        parseOccasionOverride("HALLOWEEN") shouldBe Period.HALLOWEEN
        parseOccasionOverride("  halloween\n") shouldBe Period.HALLOWEEN
        parseOccasionOverride("new_year") shouldBe Period.NEW_YEAR
    }

    @Test
    fun `NONE forces no occasion`() {
        parseOccasionOverride("none") shouldBe Period.NONE
    }

    @Test
    fun `missing, empty or unknown content follows the calendar`() {
        parseOccasionOverride(null) shouldBe null
        parseOccasionOverride("") shouldBe null
        parseOccasionOverride(" \n") shouldBe null
        parseOccasionOverride("easter") shouldBe null
        parseOccasionOverride("HALLOWEEN XMAS") shouldBe null
    }
}
