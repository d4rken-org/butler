package eu.darken.butler.upgrade.core.billing

import eu.darken.entitlement.play.BillingFailure

/** The library's classification of a Play failure, as the cause of the app's error types. Carries no token. */
class BillingFailureException(val failure: BillingFailure) : Exception("Google Play failure: $failure")

/** The app's error presentation for a [BillingFailure]. */
fun BillingFailure.toAppError(): BillingException {
    val cause = BillingFailureException(this)
    return when (this) {
        BillingFailure.Unavailable -> GplayBillingUnavailableException(cause)
        BillingFailure.ServiceUnavailable, BillingFailure.Timeout -> GplayServiceUnavailableException(cause)
        BillingFailure.Network -> NetworkBillingException(cause)
        BillingFailure.OwnershipMismatch -> ItemAlreadyOwnedBillingException(cause)
        is BillingFailure.OfferUnavailable -> OfferUnavailableBillingException(product, offer)
        is BillingFailure.DeveloperError -> BillingException("Google Play error $code: $debugMessage", cause)
        is BillingFailure.Internal -> InternalBillingException(cause)
    }
}
