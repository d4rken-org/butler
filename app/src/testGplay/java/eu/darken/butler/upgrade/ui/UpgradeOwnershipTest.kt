package eu.darken.butler.upgrade.ui

import eu.darken.butler.upgrade.core.ButlerProducts
import eu.darken.entitlement.OwnedPurchase
import eu.darken.entitlement.PendingPayment
import io.kotest.matchers.booleans.shouldBeFalse
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest
import testhelpers.entitlement.TestEntitlement

class UpgradeOwnershipTest : BaseTest() {

    private fun product(skuId: String) = ButlerProducts.CONFIG.products.firstOrNull { it.id == skuId }

    private fun owned(skuId: String, autoRenewing: Boolean = false) = OwnedPurchase(
        productIds = listOf(skuId),
        product = product(skuId),
        purchaseTimeMs = 1234L,
        autoRenewing = autoRenewing,
        acknowledged = true,
    )

    private fun pending(skuId: String) = PendingPayment(productIds = listOf(skuId), product = product(skuId))

    private fun info(vararg purchases: OwnedPurchase) = TestEntitlement.freeView().copy(owned = purchases.toList())

    @Test
    fun `no purchases means no ownership`() {
        val ownership = info().toOwnership()

        ownership.hasIap.shouldBeFalse()
        ownership.subscription.shouldBeNull()
        ownership.ownsAnything.shouldBeFalse()
    }

    @Test
    fun `one-time purchase maps to iap ownership`() {
        val ownership = info(owned("eu.darken.butler.iap.upgrade.pro")).toOwnership()

        ownership.hasIap.shouldBeTrue()
        ownership.subscription.shouldBeNull()
        ownership.ownsAnything.shouldBeTrue()
    }

    @Test
    fun `renewing subscription maps to renewing ownership`() {
        val ownership = info(owned("upgrade.pro", autoRenewing = true)).toOwnership()

        ownership.hasIap.shouldBeFalse()
        ownership.subscription.shouldNotBeNull().isAutoRenewing.shouldBeTrue()
    }

    @Test
    fun `cancelled but still running subscription maps to non-renewing ownership`() {
        val ownership = info(owned("upgrade.pro", autoRenewing = false)).toOwnership()

        ownership.subscription.shouldNotBeNull().isAutoRenewing.shouldBeFalse()
    }

    @Test
    fun `owning both products is represented as both`() {
        val ownership = info(
            owned("eu.darken.butler.iap.upgrade.pro"),
            owned("upgrade.pro", autoRenewing = false),
        ).toOwnership()

        ownership.hasIap.shouldBeTrue()
        ownership.subscription.shouldNotBeNull().isAutoRenewing.shouldBeFalse()
    }

    @Test
    fun `multiple subscription records stay renewing if any record still renews`() {
        // A retained purchase event can coexist with fresher query-cache data for the same sub;
        // display must err on the renewing side — the purchase gate re-verifies freshly anyway.
        val ownership = info(
            owned("upgrade.pro", autoRenewing = false),
            owned("upgrade.pro", autoRenewing = true),
        ).toOwnership()

        ownership.subscription.shouldNotBeNull().isAutoRenewing.shouldBeTrue()
    }

    @Test
    fun `unknown products do not create ownership`() {
        val ownership = info(owned("some.unknown.sku")).toOwnership()

        ownership.ownsAnything shouldBe false
    }

    private fun pendingInfo(vararg pending: PendingPayment) = TestEntitlement.freeView().copy(pending = pending.toList())

    @Test
    fun `a pending payment sets the pending flag`() {
        pendingInfo(pending("eu.darken.butler.iap.upgrade.pro")).toPendingFlag().shouldBeTrue()
        pendingInfo(pending("upgrade.pro")).toPendingFlag().shouldBeTrue()
    }

    @Test
    fun `no pending payment leaves the flag off`() {
        info(owned("eu.darken.butler.iap.upgrade.pro")).toPendingFlag().shouldBeFalse()
        pendingInfo().toPendingFlag().shouldBeFalse()
    }

    @Test
    fun `an unknown pending product does not set the flag`() {
        // Nothing to explain and nothing to lock: a product this app doesn't sell isn't the Pro
        // upgrade the user is waiting for.
        pendingInfo(pending("some.unknown.sku")).toPendingFlag().shouldBeFalse()
    }

    @Test
    fun `a pending payment is not ownership`() {
        val ownership = pendingInfo(pending("eu.darken.butler.iap.upgrade.pro")).toOwnership()

        ownership.hasIap.shouldBeFalse()
        ownership.subscription.shouldBeNull()
        ownership.ownsAnything.shouldBeFalse()
    }
}
