package eu.darken.butler.upgrade.core

import dagger.Lazy
import eu.darken.butler.main.core.CurriculumVitae
import eu.darken.entitlement.ProState
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class GplayEntitlementHooksTest : BaseTest() {

    private val written = mutableListOf<CurriculumVitae.ProState>()

    @Test
    fun `rapid transitions reach the history in the order the library reported them`() = runTest {
        // The first write is slow: separate launches would let the later ones overtake it.
        val firstWriteMayFinish = CompletableDeferred<Unit>()
        val cv = mockk<CurriculumVitae>().apply {
            coEvery { updateProState(any()) } coAnswers {
                val state = firstArg<CurriculumVitae.ProState>()
                if (written.isEmpty()) firstWriteMayFinish.await()
                written += state
            }
        }
        val hooks = GplayEntitlementHooks(backgroundScope, Lazy { cv })

        hooks.onProStateChanged(ProState.PURCHASED)
        hooks.onProStateChanged(ProState.GRACE)
        hooks.onProStateChanged(ProState.PURCHASED)
        runCurrent()
        firstWriteMayFinish.complete(Unit)
        runCurrent()

        written shouldBe listOf(
            CurriculumVitae.ProState.PURCHASED,
            CurriculumVitae.ProState.GRACE,
            CurriculumVitae.ProState.PURCHASED,
        )
    }

    @Test
    fun `a failed history write doesn't stop the next one`() = runTest {
        val cv = mockk<CurriculumVitae>().apply {
            coEvery { updateProState(CurriculumVitae.ProState.GRACE) } throws IllegalStateException("disk full")
            coEvery { updateProState(CurriculumVitae.ProState.FREE) } coAnswers { written += firstArg<CurriculumVitae.ProState>() }
        }
        val hooks = GplayEntitlementHooks(backgroundScope, Lazy { cv })

        hooks.onProStateChanged(ProState.GRACE)
        hooks.onProStateChanged(ProState.FREE)
        runCurrent()

        written shouldBe listOf(CurriculumVitae.ProState.FREE)
    }
}
