package eu.darken.butler.upgrade.core.billing

import eu.darken.butler.upgrade.core.ButlerProducts
import eu.darken.entitlement.play.BillingFailure
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import org.junit.jupiter.api.Test
import testhelpers.BaseTest

class BillingFailureErrorsTest : BaseTest() {

    @Test
    fun `every failure maps to its error type, carrying the failure as its cause`() {
        val expected = mapOf(
            BillingFailure.Unavailable to GplayBillingUnavailableException::class,
            BillingFailure.ServiceUnavailable to GplayServiceUnavailableException::class,
            BillingFailure.Timeout to GplayServiceUnavailableException::class,
            BillingFailure.Network to NetworkBillingException::class,
            BillingFailure.OwnershipMismatch to ItemAlreadyOwnedBillingException::class,
            BillingFailure.Internal(6, "boom") to InternalBillingException::class,
        )
        for ((failure, type) in expected) {
            val error = failure.toAppError()
            error::class shouldBe type
            error.cause.shouldBeInstanceOf<BillingFailureException>().failure shouldBe failure
        }
    }

    @Test
    fun `an unavailable offer names its product and offer`() {
        val error = BillingFailure.OfferUnavailable(ButlerProducts.SUBSCRIPTION, ButlerProducts.SUB_TRIAL_OFFER)
            .toAppError()
            .shouldBeInstanceOf<OfferUnavailableBillingException>()

        error.product shouldBe ButlerProducts.SUBSCRIPTION
        error.offer shouldBe ButlerProducts.SUB_TRIAL_OFFER
    }

    @Test
    fun `a developer error keeps Play's code and message`() {
        val error = BillingFailure.DeveloperError(5, "Invalid offer token").toAppError()

        error::class shouldBe BillingException::class
        error.message!! shouldContain "5"
        error.message!! shouldContain "Invalid offer token"
    }
}
