package app.lucy.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.ClearTokenRequest
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Read-only access to the owner's YouTube account, through Google's own sign-in on the phone.
 * Lucy never sees a password, and Google Play services keeps the tokens; none are stored here.
 */
class GoogleAccess(context: Context) {
    sealed interface Answer {
        data class Token(val value: String) : Answer
        /** Google wants to show its own screen first. */
        data class Ask(val screen: PendingIntent) : Answer
    }

    private val client = Identity.getAuthorizationClient(context)

    /** Throws ApiException when Google refuses, for example because this copy of Lucy is not registered. */
    suspend fun authorize(): Answer = read(client.authorize(AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(READ_YOUTUBE))).build()).await())

    fun finish(data: Intent?): Answer = read(client.getAuthorizationResultFromIntent(data))

    suspend fun forget(token: String) { client.clearToken(ClearTokenRequest.builder().setToken(token).build()).await() }

    private fun read(r: AuthorizationResult): Answer {
        r.pendingIntent?.takeIf { r.hasResolution() }?.let { return Answer.Ask(it) }
        return Answer.Token(r.accessToken ?: throw IllegalStateException("Google sent no access token"))
    }

    private companion object { const val READ_YOUTUBE = "https://www.googleapis.com/auth/youtube.readonly" }
}

private suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { c ->
    addOnSuccessListener { c.resume(it) }
    addOnFailureListener { c.resumeWithException(it) }
    addOnCanceledListener { c.cancel() }
}
