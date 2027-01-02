package eu.darken.butler.upgrade.core.billing

import eu.darken.butler.R
import eu.darken.butler.common.ca.toCaString
import eu.darken.butler.common.error.HasLocalizedError
import eu.darken.butler.common.error.LocalizedError
import eu.darken.butler.common.error.LocalizedErrorContext
import eu.darken.entitlement.Offer
import eu.darken.entitlement.ProProduct

/**
 * Play can't sell us this product/offer right now: it was omitted from the product-details response,
 * came back ambiguous (duplicate rows), or is reported as unavailable.
 *
 * This is a merchandising state (region, account eligibility, a withheld or revoked offer), NOT a
 * defect on our side, so it stays off the bug-report path and surfaces as user-facing copy.
 */
class OfferUnavailableBillingException(
    val product: ProProduct,
    val offer: Offer?,
) : BillingException(
    "Google Play has no usable offer for ${product.id} (offer=${offer?.let { "${it.basePlanId}/${it.offerId}" }})",
), HasLocalizedError {

    override fun getLocalizedError(context: LocalizedErrorContext): LocalizedError = LocalizedError(
        throwable = this,
        label = R.string.upgrades_gplay_offer_unavailable_title.toCaString(),
        description = R.string.upgrades_gplay_offer_unavailable_description.toCaString(),
    )
}
