package app.lucy.data

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import app.lucy.core.SpotifyTaste
import app.lucy.core.net.SpotifyExport
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream

sealed interface ForYouState {
    data object SignedOut : ForYouState
    data object Loading : ForYouState
    data class Ready(val songs: ForYouSongs) : ForYouState
    data class Failed(val title: String, val help: String, val signIn: Boolean = false) : ForYouState
}

/**
 * Keeps the "For you" songs in memory only. Nothing from the YouTube account is written to the phone, apart from the
 * fact that it is connected. The likes and dislikes from the owner's Spotify download are stored here on the phone.
 */
class ForYouRepo(private val context: Context, private val scope: CoroutineScope, private val message: (String) -> Unit) {
    private val prefs = context.getSharedPreferences("google", Context.MODE_PRIVATE)
    val youtube = MutableStateFlow(prefs.getBoolean("connected", false))
    private val google = GoogleAccess(context)
    private val loader = ForYouLoader { url, token -> Http.text(url, if (token == null) emptyMap() else mapOf("Authorization" to "Bearer $token")) }
    private var connected: Boolean
        get() = youtube.value
        set(value) { youtube.value = value; prefs.edit().putBoolean("connected", value).apply() }
    val spotify = JsonStore(File(context.filesDir, "spotify.json"), SpotifyTaste.serializer(), SpotifyTaste(), scope)
    val state = MutableStateFlow(if (connected || !spotify.value.isEmpty) ForYouState.Loading else ForYouState.SignedOut)
    /** Set when Google wants to show its account and permission screen. The interface opens it and clears this. */
    val screen = MutableStateFlow<PendingIntent?>(null)
    private var job: Job? = null
    private var loadedAt = 0L

    /** Called whenever Discover or Sync opens. */
    fun refreshIfOld() {
        if ((connected || !spotify.value.isEmpty) && job?.isActive != true && (loadedAt == 0L || System.currentTimeMillis() - loadedAt > MAX_AGE)) start(ask = false)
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
        if (spotify.value.isEmpty) state.value = ForYouState.SignedOut else refresh()
        scope.launch {
            try {
                val t = (google.authorize() as? GoogleAccess.Answer.Token)?.value ?: return@launch
                Http.post("https://oauth2.googleapis.com/revoke?token=${Http.enc(t)}")
                google.forget(t)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { Log.w("Lucy", "Google did not confirm the sign-out", e) }
        }
    }

    /** Takes the ZIP that Spotify sends, or the one file inside it that matters. */
    fun importSpotify(uri: Uri) = scope.launch {
        val taste = try { withContext(Dispatchers.IO) { readSpotify(uri) } } catch (e: IOException) { null } catch (e: SerializationException) { null } catch (e: SecurityException) { null }
        if (taste == null) return@launch message("That isn't Spotify's account data. Pick the ZIP from Spotify, or YourLibrary.json.")
        if (taste.isEmpty) return@launch message("There are no likes or dislikes in that file")
        spotify.update { taste.copy(addedAt = System.currentTimeMillis()) }
        message("${taste.liked.size} likes and ${taste.bannedTracks.size + taste.bannedArtists.size} dislikes added from Spotify")
        refresh()
    }

    fun removeSpotify() {
        spotify.update { SpotifyTaste() }
        if (connected) refresh() else { job?.cancel(); loadedAt = 0; state.value = ForYouState.SignedOut }
    }

    private fun readSpotify(uri: Uri): SpotifyTaste? {
        val input = context.contentResolver.openInputStream(uri)?.buffered() ?: return null
        return input.use {
            it.mark(2)
            val zip = it.read() == 'P'.code && it.read() == 'K'.code
            it.reset()
            if (!zip) return SpotifyExport.parse(it.limited())
            val z = ZipInputStream(it)
            generateSequence { z.nextEntry }.firstOrNull { e -> e.name.substringAfterLast('/') == SpotifyExport.FILE } ?: return null
            SpotifyExport.parse(z.limited())
        }
    }

    /** Stops at 60 MB, so a wrong or hostile file cannot fill the memory. */
    private fun InputStream.limited(): String {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(65_536)
        while (true) {
            val n = read(buffer)
            if (n < 0) return out.toString("UTF-8")
            out.write(buffer, 0, n)
            if (out.size() > 60_000_000) throw IOException("The file is too large")
        }
    }

    private fun start(ask: Boolean) = launch {
        if (!ask && !connected) return@launch load(null)
        when (val a = google.authorize()) {
            is GoogleAccess.Answer.Token -> { connected = true; load(a.value) }
            is GoogleAccess.Answer.Ask ->
                if (ask) { screen.value = a.screen; if (spotify.value.isEmpty) state.value = ForYouState.SignedOut else load(null) }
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

    private suspend fun load(token: String?) {
        val songs = try { loader.load(token, spotify.value) } catch (e: HttpException) {
            if (e.status != 401 || token == null) throw e
            // The phone can hold a token that Google has already cancelled. Swap it once.
            google.forget(token)
            val fresh = google.authorize() as? GoogleAccess.Answer.Token
            if (fresh == null) { state.value = ForYouState.Failed("Google needs you to sign in again", "Your access ran out or was removed.", signIn = true); return }
            loader.load(fresh.value, spotify.value)
        }
        loadedAt = System.currentTimeMillis()
        state.value = ForYouState.Ready(songs)
    }

    private fun fail(e: Exception) {
        Log.w("Lucy", "For you did not load", e)
        // Closing Google's screen is not an error.
        if (!connected && spotify.value.isEmpty && e is ApiException && e.statusCode == CommonStatusCodes.CANCELED) { state.value = ForYouState.SignedOut; return }
        val failed = when {
            e is ApiException && e.statusCode == CommonStatusCodes.CANCELED -> ForYouState.Failed("Sign-in was closed", "Nothing was changed.", signIn = true)
            e is ApiException && e.statusCode == CommonStatusCodes.NETWORK_ERROR -> OFFLINE
            e is ApiException -> ForYouState.Failed("Google did not accept the sign-in", "This copy of Lucy has to be registered with your Google account once. The steps are under Connections in the Sync tab. (Code ${e.statusCode})", signIn = true)
            e is HttpException && e.status == 403 -> ForYouState.Failed("YouTube refused the request", "Check that YouTube Data API v3 is turned on in your Google Cloud project. If it is, today's limit is used up and resets overnight.")
            e is HttpException -> ForYouState.Failed("YouTube did not answer", "Try again in a moment. (Code ${e.status})")
            e is IOException -> OFFLINE
            else -> ForYouState.Failed("That didn't work", "Try again in a moment.")
        }
        // A refused YouTube sign-in must not hide songs that come from Spotify likes.
        if (!connected && e is ApiException && !spotify.value.isEmpty) { message("${failed.title}. ${failed.help}"); refresh() } else state.value = failed
    }

    private companion object {
        const val MAX_AGE = 3 * 3_600_000L
        val OFFLINE = ForYouState.Failed("You're offline", "Your recommended songs come back with the connection.")
    }
}
