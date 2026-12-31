package app.lucy.data

import android.content.Context
import android.net.Uri
import app.lucy.audio.PcmReader
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.dsp.BeatTracker
import app.lucy.core.dsp.TrackAnalyzer
import app.lucy.core.isMissing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Listens to a song once, faster than real time, for its waveform and (without tags) its loudness. */
class Analyzer(private val context: Context, private val library: Library, scope: CoroutineScope) {
    private val wanted = Channel<Track>(Channel.UNLIMITED)
    private val seen = ConcurrentHashMap.newKeySet<String>()
    /** Demo songs are not in the saved library, so their waveforms live here. */
    val demoPeaks = MutableStateFlow<Map<String, String>>(emptyMap())

    init {
        scope.launch(Dispatchers.Default) { for (t in wanted) runCatching { analyse(t) } }
    }

    fun want(track: Track) {
        if (track.peaks != null && (track.bpm != null || track.kind == TrackKind.DEMO) || track.isMissing || track.kind == TrackKind.REMOTE && track.uri == null || !seen.add(track.id)) return
        wanted.trySend(track)
    }

    private fun analyse(track: Track) {
        val uri = library.source(track, false) ?: return
        var a: TrackAnalyzer? = null
        var beats: BeatTracker? = null
        PcmReader.decode(context, uri, track.codec) { data, frames, channels, rate ->
            (a ?: TrackAnalyzer(rate, channels, (track.duration * rate).toLong()).also { a = it; beats = BeatTracker(rate, channels) }).add(data, frames)
            beats!!.add(data, frames)
            !Thread.currentThread().isInterrupted
        }
        val done = a ?: return
        if (track.kind == TrackKind.DEMO) demoPeaks.update { it + (track.id to done.peaks()) }
        else {
            val beat = beats?.beat()
            library.change(track.id) { it.copy(peaks = done.peaks(), replayGain = it.replayGain ?: done.replayGain(), bpm = beat?.bpm ?: 0f, beat = beat?.first ?: 0f) }
        }
    }
}

/** Offline copies of free catalogue songs, only where the artist switched downloads on. */
class Downloads(private val library: Library, private val lyrics: LyricsRepo, private val scope: CoroutineScope, private val message: (String) -> Unit) {
    val progress = MutableStateFlow<Map<String, Float>>(emptyMap())
    private val jobs = ConcurrentHashMap<String, Job>()

    fun start(track: Track) {
        val url = track.streamUrl ?: return
        if (!track.downloadable || track.uri != null || jobs[track.id]?.isActive == true) return
        library.save(track)
        progress.update { it + (track.id to 0f) }
        jobs[track.id] = scope.launch(Dispatchers.IO) {
            try {
                val file = File(library.offline, "${track.id}.mp3")
                Http.download(url, file) { f -> progress.update { it + (track.id to f) } }
                val cover = track.coverUrl?.let { art ->
                    val name = "${track.id}.img"
                    runCatching { Http.download(art, File(library.covers, name)) {}; name }.getOrNull()
                }
                library.change(track.id) { it.copy(uri = Uri.fromFile(file).toString(), fileSize = file.length(), coverFile = cover ?: it.coverFile) }
                // Lyrics are kept too when there are any. A song without lyrics is still a finished download.
                runCatching { lyrics.find(track) }.getOrNull()?.let { l -> library.change(track.id) { it.copy(hasLyrics = l.synced) } }
            } catch (e: java.io.IOException) {
                message("Couldn't save ${track.title}. Check the connection and try again.")
            } finally {
                progress.update { it - track.id }
            }
        }
    }

    fun cancel(id: String) { jobs.remove(id)?.cancel() }

    fun removeCopy(track: Track) {
        File(library.offline, "${track.id}.mp3").delete()
        library.change(track.id) { it.copy(uri = null, fileSize = null) }
    }
}
