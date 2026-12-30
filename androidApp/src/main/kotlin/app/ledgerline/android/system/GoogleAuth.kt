package app.ledgerline.android.system

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialException
import app.ledgerline.capture.core.GmailTokenProvider
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

/**
 * Read-only Gmail access for the capture module's Gmail sync, through Google Identity Services'
 * AuthorizationClient (scope gmail.readonly, nothing else). The token lives in Play services; this
 * class never stores it. Off unless the build has a Google client id AND the owner turned Gmail on.
 *
 * First use needs consent: [consentIntent] gives the PendingIntent the activity launches; after that
 * the background worker gets tokens silently. CI-only file (play-services-auth).
 */
class GmailAuth(
    private val context: Context,
    private val configured: Boolean,
    private val enabled: () -> Boolean,
) : GmailTokenProvider {
    private val client = Identity.getAuthorizationClient(context)
    @Volatile var needsConsent: Boolean = false
        private set

    private fun request() = AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(GMAIL_READONLY))).build()

    override suspend fun accessToken(): String? {
        if (!configured || !enabled()) return null
        return try {
            val r = client.authorize(request()).await()
            if (r.hasResolution()) { needsConsent = true; null } else { needsConsent = false; r.accessToken }
        } catch (e: Exception) {
            null
        }
    }

    override suspend fun invalidate(token: String) {
        withContext(Dispatchers.IO) { runCatching { GoogleAuthUtil.clearToken(context, token) } }
    }

    /** The consent screen to show, or null when access is already granted (or the feature is off). */
    suspend fun consentIntent(): PendingIntent? {
        if (!configured) return null
        val r = client.authorize(request()).await()
        return if (r.hasResolution()) r.pendingIntent else null
    }

    /** Reads the consent screen's result; true when Gmail read access was granted. */
    fun onConsentResult(data: Intent?): Boolean = try {
        val r: AuthorizationResult = client.getAuthorizationResultFromIntent(data)
        needsConsent = r.accessToken == null
        r.accessToken != null
    } catch (e: Exception) {
        false
    }

    companion object {
        const val GMAIL_READONLY = "https://www.googleapis.com/auth/gmail.readonly"
    }
}

/**
 * Google sign-in for the sharing server: Credential Manager returns a Google ID token for the
 * server's web client id, which the server exchanges for its own session. CI-only file.
 */
class GoogleIdTokens(private val serverClientId: String) {
    val configured: Boolean get() = serverClientId.isNotBlank()

    sealed interface Result {
        data class Token(val idToken: String) : Result
        data class Failed(val reason: String) : Result
    }

    suspend fun signIn(activity: Activity): Result {
        if (!configured) return Result.Failed("Sharing sign-in isn't set up in this build")
        val option = GetGoogleIdOption.Builder()
            .setServerClientId(serverClientId)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(true)
            .build()
        return try {
            val res = CredentialManager.create(activity).getCredential(activity, GetCredentialRequest.Builder().addCredentialOption(option).build())
            val c = res.credential
            if (c is CustomCredential && c.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
                Result.Token(GoogleIdTokenCredential.createFrom(c.data).idToken)
            } else Result.Failed("No Google account was picked")
        } catch (e: GetCredentialException) {
            Result.Failed(e.message ?: "Sign-in was cancelled")
        }
    }
}
