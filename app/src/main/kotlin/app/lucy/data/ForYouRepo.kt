package app.lucy.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.IOException

sealed interface ForYouState {
    data object SignedOut : ForYouState
    data object Loading : ForYouState
    data class Ready(val songs: ForYouSongs) : ForYouState
    data class Failed(val title: String, val help: String, val signIn: Boolean = false) : ForYouState
}

/** Keeps the "For you" songs in memory only. Nothing from the YouTube account is written to the phone, apart from the fact that it is connected. */
class ForYouRepo(context: Context, private val scope: CoroutineScope) {
    private val prefs = context.getSharedPreferences("google", Context.MODE_PRIVATE)
    private val google = GoogleAccess(context)
    private val loader = ForYouLoader { url, token -> Http.text(url, if (token == null) emptyMap() else mapOf("Authorization" to "Bearer $token")) }
    private var connected: Boolean
        get() = prefs.getBoolean("connected", false)
        set(value) { prefs.edit().putBoolean("connected", value).apply() }
    val state = MutableStateFlow(if (connected) ForYouState.Loading else ForYouState.SignedOut)
    /** Set when Google wants to show its account and permission screen. The interface opens it and clears this. */
    val screen = MutableStateFlow<PendingIntent?>(null)
    private var job: Job? = null
    private var loadedAt = 0L

    /** Called whenever Discover opens. */
    fun refreshIfOld() {
        if (connected && job?.isActive != true && (loadedAt == 0L || System.currentTimeMillis() - loadedAt > MAX_AGE)) start(ask = false)
    }

    fun connect() = start(ask = true)
    fun refresh() = start(ask = false)

    fun screenClosed(data: Intent?) = run {
        // Closing the screen without choosing is not an error, so just go back.
        try { (google.finish(data) as? GoogleAccess.Answer.Token)?.let { t -> connected = true; launch { load(t.value) } } }
        catch (e: ApiException) { fail(e) }
    }

    fun disconnect() {
        job?.cancel()
        connected = false
        loadedAt = 0
        state.value = ForYouState.SignedOut
        scope.launch {
            try {
                val t = (google.authorize() as? GoogleAccess.Answer.Token)?.value ?: return@launch
                Http.post("https://oauth2.googleapis.com/revoke?token=${Http.enc(t)}")
                google.forget(t)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Lucy", "Google did not confirm the sign-out", e) }
        }
    }

    private fun start(ask: Boolean) = launch {
        when (val a = google.authorize()) {
            is GoogleAccess.Answer.Token -> { connected = true; load(a.value) }
            is GoogleAccess.Answer.Ask ->
                if (ask) { state.value = ForYouState.SignedOut; screen.value = a.screen }
                else state.value = ForYouState.Failed("Google needs you to sign in again", "Your access ran out or was removed.", signIn = true)
        }
    }

    private fun launch(work: suspend () -> Unit) {
        job?.cancel()
        state.value = ForYouState.Loading
        job = scope.launch {
            try { work() } catch (e: CancellationException) { throw e } catch (e: Exception) { fail(e) }
        }
    }

    private suspend fun load(token: String) {
        val songs = try { loader.load(token) } catch (e: HttpException) {
            if (e.status != 401) throw e
            // The phone can hold a token that Google has already cancelled. Swap it once.
            google.forget(token)
            val fresh = google.authorize() as? GoogleAccess.Answer.Token
            if (fresh == null) { state.value = ForYouState.Failed("Google needs you to sign in again", "Your access ran out or was removed.", signIn = true); return }
            loader.load(fresh.value)
        }
        loadedAt = System.currentTimeMillis()
        state.value = ForYouState.Ready(songs)
    }

    private fun fail(e: Exception) {
        Log.w("Lucy", "For you did not load", e)
        state.value = when {
            e is ApiException && e.statusCode == CommonStatusCodes.CANCELED -> if (connected) ForYouState.Failed("Sign-in was closed", "Nothing was changed.", signIn = true) else ForYouState.SignedOut
            e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR -> OFFLINE
            e is ApiException -> ForYouState.Failed("Google did not accept the sign-in", "This copy of Lucy has to be registered with your Google account once. The steps are in Lucy's Google sign-in guide. (Code ${e.statusCode})", signIn = true)
            e is HttpException && e.status == 403 -> ForYouState.Failed("YouTube refused the request", "Check that YouTube Data API v3 is turned on in your Google Cloud project. If it is, today's limit is used up and resets overnight.")
            e is HttpException -> ForYouState.Failed("YouTube did not answer", "Try again in a moment. (Code ${e.status})")
            e is IOException -> OFFLINE
            else -> ForYouState.Failed("That didn't work", "Try again in a moment.")
        }
    }

    private companion object {
        const val MAX_AGE = 3 * 3_600_000L
        val OFFLINE = ForYouState.Failed("You're offline", "Your recommended songs come back with the connection.")
    }
}
