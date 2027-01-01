package testhelpers.entitlement

import eu.darken.entitlement.Entitlement
import eu.darken.entitlement.EntitlementView
import eu.darken.entitlement.FreeBasis
import eu.darken.entitlement.ProBasis
import eu.darken.entitlement.ProDecision
import eu.darken.entitlement.Source
import eu.darken.entitlement.testing.FakeProDisplay
import eu.darken.entitlement.testing.FakeProGate

/** Views and decisions for tests of code that reads `ProDisplay` or asks `ProGate`. */
object TestEntitlement {

    fun proView(
        upgradedAtMs: Long? = null,
        source: Source = Source.PLAY,
    ) = EntitlementView(
        entitlement = Entitlement.Pro(ProBasis.Confirmed(listOf("test.pro"))),
        settled = true,
        historyKnown = true,
        upgradedAtMs = upgradedAtMs,
        source = source,
    )

    fun freeView(
        settled: Boolean = true,
        source: Source = Source.PLAY,
    ) = EntitlementView(
        entitlement = Entitlement.Free(FreeBasis.NoHistory),
        settled = settled,
        historyKnown = true,
        source = source,
    )

    /** Before the store's first answer: not Pro, nothing settled. */
    fun loadingView(source: Source = Source.PLAY) = EntitlementView(
        entitlement = Entitlement.Free(FreeBasis.Loading),
        settled = false,
        historyKnown = false,
        source = source,
    )

    fun view(pro: Boolean): EntitlementView = if (pro) proView() else freeView()

    fun granted() = ProDecision.Granted(proView())
    fun denied() = ProDecision.Denied(freeView())
    fun unresolved() = ProDecision.Unresolved(loadingView())

    fun decision(pro: Boolean): ProDecision = if (pro) granted() else denied()

    fun gate(pro: Boolean) = FakeProGate(decision(pro))
    fun gate(decision: ProDecision) = FakeProGate(decision)

    fun display(pro: Boolean) = FakeProDisplay(view(pro))
    fun display(view: EntitlementView) = FakeProDisplay(view)
}
