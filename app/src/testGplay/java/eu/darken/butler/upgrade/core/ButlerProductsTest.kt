package eu.darken.butler.upgrade.core

import eu.darken.entitlement.Offer
import eu.darken.entitlement.ProProduct
import eu.darken.entitlement.ProductType
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

// The ids Play Console knows the products by: a typo here silently removes them from sale.
class ButlerProductsTest : BaseTest() {

    @Test
    fun `the configured products are exactly the ones on Play`() {
        ButlerProducts.CONFIG.products shouldBe listOf(
            ProProduct(
                id = "upgrade.pro",
                type = ProductType.SUBSCRIPTION,
                offers = listOf(
                    Offer(basePlanId = "upgrade-pro-baseplan", offerId = null),
                    Offer(basePlanId = "upgrade-pro-baseplan", offerId = "upgrade-pro-baseplan-trial"),
                ),
            ),
            ProProduct(id = "eu.darken.butler.iap.upgrade.pro", type = ProductType.ONE_TIME),
        )
    }

    @Test
    fun `grace windows and deadlines are the ones Butler used`() {
        ButlerProducts.CONFIG.graceSubscriptionMs shouldBe 7 * 24 * 60 * 60 * 1000L
        ButlerProducts.CONFIG.graceOneTimeMs shouldBe 30 * 24 * 60 * 60 * 1000L
        ButlerProducts.CONFIG.decisionDeadlineMs shouldBe 2_000L
        ButlerProducts.CONFIG.firstFrameTimeoutMs shouldBe 500L
        ButlerProducts.CONFIG.periodicAckSweep shouldBe false
    }
}
