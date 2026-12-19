package eu.darken.butler.upgrade.core.billing

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import com.android.billingclient.api.BillingClient
import eu.darken.butler.R
import eu.darken.butler.common.ca.toCaString
import eu.darken.butler.common.debug.logging.Logging.Priority.*
import eu.darken.butler.common.debug.logging.log
import eu.darken.butler.common.debug.logging.logTag
import eu.darken.butler.common.error.HasLocalizedError
import eu.darken.butler.common.error.LocalizedError
import eu.darken.butler.common.error.LocalizedErrorContext
import eu.darken.butler.upgrade.core.billing.client.BillingClientException

open class GplayServiceUnavailableException(cause: Throwable) :
    BillingException("Google Play services are unavailable.", cause), HasLocalizedError {

    override fun getLocalizedError(context: LocalizedErrorContext): LocalizedError {
        val activity = context.activity
        return LocalizedError(
            throwable = this,
            label = R.string.upgrades_gplay_unavailable_error_title.toCaString(),
            description = R.string.upgrades_gplay_unavailable_error_description.toCaString(),
            fixActionLabel = activity?.let { "Google Play".toCaString() },
            fixAction = activity?.let {
                {
                    val intent = Intent().apply {
                        action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                        data = Uri.fromParts("package", GPLAY_PKG, null)
                    }

                    try {
                        activity.startActivity(intent)
                    } catch (e: ActivityNotFoundException) {
                        onLaunchFailed(e)
                        throw e
                    } catch (e: SecurityException) {
                        // Play can be installed but unreachable: disabled app, work/restricted profile or a
                        // ROM that guards the settings screen. The launch is denied, not unresolvable.
                        onLaunchFailed(e)
                        throw e
                    }
                }
            },
            // The failure is not presented here: it propagates to the dialog/card, which renders this
            // inline. A Toast caps at 2 lines and clipped this message, so the container was the
            // defect, not the wording.
            fixActionErrorMessage = R.string.upgrades_gplay_not_installed_message.toCaString(),
        )
    }

    private fun onLaunchFailed(e: Exception) {
        log(TAG, ERROR) { "Can't launch settings intent for Google Play: $e" }
    }

    companion object {
        private const val GPLAY_PKG = "com.android.vending"
    }
}

/**
 * Play reported BILLING_UNAVAILABLE: billing can't work on this device or account (no Play Store,
 * no account, unsupported country). Definitive, unlike a disconnected or busy service.
 */
class GplayBillingUnavailableException(cause: Throwable) : GplayServiceUnavailableException(cause)

/** BILLING_UNAVAILABLE anywhere in the cause chain, raw or already mapped. */
internal fun Throwable.isBillingUnavailable(): Boolean = generateSequence(this) { it.cause }.any {
    it is GplayBillingUnavailableException ||
        (it is BillingClientException && it.result.responseCode == BillingClient.BillingResponseCode.BILLING_UNAVAILABLE)
}

private val TAG = logTag("Upgrade", "Gplay", "ServiceUnavailable")
