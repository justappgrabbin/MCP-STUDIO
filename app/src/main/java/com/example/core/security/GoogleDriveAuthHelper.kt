package com.example.core.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.activity.result.IntentSenderRequest
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope

/**
 * Acquires Google Drive OAuth2 access tokens on Android using Play Services Identity AuthorizationClient.
 * Requests least-privilege scopes provisioned in the OAuth project:
 * - drive.readonly (browse/read/export user's Drive docs, specs, and files)
 * - drive.file (create/sync MCP Studio project briefs back to Drive)
 */
object GoogleDriveAuthHelper {

    val DRIVE_SCOPES: List<Scope> = listOf(
        Scope("https://www.googleapis.com/auth/drive.readonly"),
        Scope("https://www.googleapis.com/auth/drive.file")
    )

    private fun Context.findActivity(): Activity? {
        var current: Context? = this
        while (current is ContextWrapper) {
            if (current is Activity) return current
            current = current.baseContext
        }
        return null
    }

    fun requestDriveAuthorization(
        context: Context,
        onTokenAcquired: (accessToken: String) -> Unit,
        onResolutionRequired: (IntentSenderRequest) -> Unit,
        onError: (String) -> Unit
    ) {
        val client = context.findActivity()?.let { Identity.getAuthorizationClient(it) }
            ?: Identity.getAuthorizationClient(context)

        val request = AuthorizationRequest.builder()
            .setRequestedScopes(DRIVE_SCOPES)
            .build()

        client.authorize(request)
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pendingIntent = result.pendingIntent
                    if (pendingIntent != null) {
                        onResolutionRequired(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
                    } else {
                        onError("Google Drive authorization required consent, but no resolution intent was returned.")
                    }
                } else {
                    val token = result.accessToken.orEmpty()
                    if (token.isNotBlank()) {
                        onTokenAcquired(token)
                    } else {
                        onError("Google Drive returned an empty OAuth access token.")
                    }
                }
            }
            .addOnFailureListener { err ->
                onError(err.message ?: "Google Drive OAuth authorization failed.")
            }
    }

    fun parseAuthorizationResult(
        context: Context,
        data: Intent?
    ): Result<String> = runCatching {
        val client = context.findActivity()?.let { Identity.getAuthorizationClient(it) }
            ?: Identity.getAuthorizationClient(context)
        val result: AuthorizationResult = client.getAuthorizationResultFromIntent(data)
        val token = result.accessToken.orEmpty()
        require(token.isNotBlank()) { "Google Drive consent completed without an access token." }
        token
    }
}
