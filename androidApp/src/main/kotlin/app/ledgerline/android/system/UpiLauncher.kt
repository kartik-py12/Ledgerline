package app.ledgerline.android.system

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri

/**
 * Opens a settle-up `upi://pay?...` link (built by the sharing server) in the owner's own UPI app.
 * Ledgerline never moves money and never talks to a UPI app itself: the UPI app shows the payee and
 * amount and the owner approves there with their UPI PIN.
 */
object UpiLauncher {
    sealed interface Result {
        data object Opened : Result
        data object NoUpiApp : Result
        data class Refused(val reason: String) : Result
    }

    fun open(activity: Activity, upiUrl: String, chooserTitle: String = "Pay with"): Result {
        app.ledgerline.android.logic.UpiLink.problem(upiUrl)?.let { return Result.Refused(it) }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(upiUrl))
        return try {
            // Always a chooser: the owner picks the UPI app; we never pick one for them.
            activity.startActivity(Intent.createChooser(intent, chooserTitle))
            Result.Opened
        } catch (e: ActivityNotFoundException) {
            Result.NoUpiApp
        }
    }
}
