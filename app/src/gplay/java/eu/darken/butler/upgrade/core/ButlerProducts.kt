package eu.darken.butler.upgrade.core

import eu.darken.entitlement.EntitlementConfig
import eu.darken.entitlement.Offer
import eu.darken.entitlement.ProProduct
import eu.darken.entitlement.ProductType

/** Every Play product that grants Pro. */
object ButlerProducts {
    val SUB_BASE_OFFER = Offer(basePlanId = "upgrade-pro-baseplan")
    val SUB_TRIAL_OFFER = Offer(basePlanId = "upgrade-pro-baseplan", offerId = "upgrade-pro-baseplan-trial")

    val SUBSCRIPTION = ProProduct(
        id = "upgrade.pro",
        type = ProductType.SUBSCRIPTION,
        offers = listOf(SUB_BASE_OFFER, SUB_TRIAL_OFFER),
    )

    val IAP = ProProduct(
        id = "eu.darken.butler.iap.upgrade.pro",
        type = ProductType.ONE_TIME,
    )

    val CONFIG = EntitlementConfig(products = listOf(SUBSCRIPTION, IAP))
}
