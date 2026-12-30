package eu.darken.butler.common

import androidx.annotation.StringRes
import eu.darken.butler.common.ca.CaString
import eu.darken.butler.common.ca.toCaString
import kotlin.random.Random

object Slogans {
    private val general = listOf(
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

    private val xmas = listOf(
        R.string.slogan_xmas_message_0,
        R.string.slogan_xmas_message_1,
    )

    private val newYear = listOf(
        R.string.slogan_newyear_message_0,
    )

    private val halloween = listOf(
        R.string.slogan_halloween_message_0,
        R.string.slogan_halloween_message_1,
    )

    private val stPatricks = listOf(
        R.string.slogan_stpatricks_message_0,
        R.string.slogan_stpatricks_message_1,
    )

    private val aprilFools = listOf(
        R.string.slogan_aprilfools_message_0,
        R.string.slogan_aprilfools_message_1,
    )

    private val oktoberfest = listOf(
        R.string.slogan_oktoberfest_message_0,
        R.string.slogan_oktoberfest_message_1,
    )

    fun random(occasion: Occasions.Period): CaString = randomRes(occasion, Random).toCaString()

    @StringRes
    internal fun randomRes(occasion: Occasions.Period, random: Random): Int = when (occasion) {
        Occasions.Period.HALLOWEEN -> halloween
        Occasions.Period.ST_PATRICKS -> stPatricks
        Occasions.Period.APRIL_FOOLS -> aprilFools
        Occasions.Period.OKTOBERFEST -> oktoberfest
        Occasions.Period.XMAS -> xmas
        Occasions.Period.NEW_YEAR -> newYear
        Occasions.Period.NONE -> general
    }.random(random)

    /**
     * Stable counterpart of [random] for compose previews and screenshot rendering, which must
     * produce the same image on every run and on every day of the year.
     */
    val fixed: CaString
        get() = general.first().toCaString()
}
