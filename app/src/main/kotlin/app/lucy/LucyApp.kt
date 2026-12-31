package app.lucy

import android.app.Application
import app.lucy.audio.AudioBus
import app.lucy.audio.OutputWatcher
import app.lucy.core.LyricTiming
import app.lucy.data.Analyzer
import app.lucy.data.BackgroundWork
import app.lucy.data.Catalog
import app.lucy.data.CoverFinder
import app.lucy.data.Downloads
import app.lucy.data.DuplicateFinder
import app.lucy.data.ForYouRepo
import app.lucy.data.Http
import app.lucy.data.Importer
import app.lucy.data.JsonStore
import app.lucy.data.Library
import app.lucy.data.NewSongs
import app.lucy.data.LyricsFinder
import app.lucy.data.PcSync
import app.lucy.data.LyricsRepo
import app.lucy.data.LyricsSearch
import app.lucy.data.QueueState
import app.lucy.data.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import java.io.File

/** Owns everything that must outlive a screen. Built once per process, shared by the service and the interface. */
class LucyApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var library: Library private set
    lateinit var settings: JsonStore<Settings> private set
    lateinit var queue: JsonStore<QueueState> private set
    lateinit var lyrics: LyricsRepo private set
    lateinit var catalog: Catalog private set
    lateinit var bus: AudioBus private set
    lateinit var importer: Importer private set
    lateinit var newSongs: NewSongs private set
    lateinit var analyzer: Analyzer private set
    lateinit var downloads: Downloads private set
    lateinit var forYou: ForYouRepo private set
    lateinit var covers: CoverFinder private set
    lateinit var lyricsFinder: LyricsFinder private set
    lateinit var background: BackgroundWork private set
    lateinit var duplicates: DuplicateFinder private set
    lateinit var pc: PcSync private set
    lateinit var output: OutputWatcher private set

    /** Short notes for the user, shown at the bottom of the screen. */
    val messages = MutableSharedFlow<String>(extraBufferCapacity = 8)
    fun message(text: String) { messages.tryEmit(text) }

    override fun onCreate() {
        super.onCreate()
        library = Library(this, scope)
        settings = JsonStore(File(filesDir, "settings.json"), Settings.serializer(), Settings(), scope)
        if (!settings.value.exactClock) settings.update { it.copy(exactClock = true, nudges = emptyMap()) }
        queue = JsonStore(File(filesDir, "queue.json"), QueueState.serializer(), QueueState(), scope)
        Http.youtube.keepIn(File(filesDir, "pace"))
        catalog = Catalog { settings.value.youtubeKey }
        lyrics = LyricsRepo(library.lyrics, LyricsSearch({ catalog.songs(it, null) }, catalog::musicVideos, { url, json -> Http.text(url, if (json != null) mapOf("User-Agent" to Http.DESKTOP) else emptyMap(), json = json) }, File(filesDir, "visitor"))) { id ->
            settings.update { it.copy(nudges = it.nudges - id) }
        }
        bus = AudioBus(library::find)
        importer = Importer(this, library, lyrics, scope)
        newSongs = NewSongs(this, settings, library, importer, scope)
        analyzer = Analyzer(this, library, scope)
        downloads = Downloads(library, lyrics, scope, ::message)
        forYou = ForYouRepo(this, scope, ::message)
        covers = CoverFinder(this, library, catalog, settings, importer, scope)
        lyricsFinder = LyricsFinder(library, lyrics, settings, covers, importer, scope)
        background = BackgroundWork(this, library, settings, covers, scope)
        duplicates = DuplicateFinder(this, library, settings, importer, scope, ::message)
        pc = PcSync(this, library, importer, scope, ::message)
        bus.apply(settings.value)
        scope.launch { settings.state.collect(bus::apply) }
        output = OutputWatcher(this) { if (settings.value.followOutput) useProfile(it.profileId) }
        if (settings.value.followOutput) useProfile(output.current.profileId)
    }

    fun useProfile(id: String) = settings.update { if (it.activeProfile == id) it else it.copy(activeProfile = id) }

    /** How the clock maps to lyrics for a media id, with the active output's delay counted in. */
    fun timing(mediaId: String): LyricTiming {
        val s = settings.value
        val id = mediaId.removePrefix(AudioBus.CLIP)
        val clip = if (mediaId.startsWith(AudioBus.CLIP)) s.clipStarts[id] ?: 0.0 else 0.0
        return LyricTiming(s.nudges[id] ?: 0, s.profile.latencyMs, clip)
    }
}
