package eu.darken.butler.common

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

object Occasions {
    enum class Period {
        HALLOWEEN,
        ST_PATRICKS,
        APRIL_FOOLS,
        OKTOBERFEST,
        XMAS,
        NEW_YEAR,
        NONE,
    }

    /** The first Saturday on or after Sep 16: Sep 21 2024, Sep 16 2028, Sep 22 2029. */
    private fun getOktoberfestStart(year: Int): LocalDate =
        LocalDate.of(year, 9, 16).with(TemporalAdjusters.nextOrSame(DayOfWeek.SATURDAY))

    private fun isInOktoberfestRange(today: LocalDate): Boolean {
        val start = getOktoberfestStart(today.year)
        val end = start.plusDays(2)
        return today in start..end
    }

    fun current(today: LocalDate = LocalDate.now()): Period {
        val month = today.monthValue
        val day = today.dayOfMonth
        return when {
            month == 10 && day in 24..31 -> Period.HALLOWEEN
            month == 3 && day == 17 -> Period.ST_PATRICKS
            month == 4 && day == 1 -> Period.APRIL_FOOLS
            isInOktoberfestRange(today) -> Period.OKTOBERFEST
            month == 12 && day in 21..27 -> Period.XMAS
            (month == 12 && day >= 28) || (month == 1 && day == 1) -> Period.NEW_YEAR
            else -> Period.NONE
        }
    }
}
