package app.lucy.data

import app.lucy.core.Listening
import app.lucy.core.Mix
import app.lucy.core.dailyMixes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File
import java.time.LocalDate

@Serializable
data class DayMixes(val day: String = "", val mixes: List<Mix> = emptyList(), /** Songs there were to choose from. */ val from: Int = 0)

/** Makes the mixes once a day and keeps them until the next, whatever is played meanwhile. */
class Mixes(folder: File, private val library: Library, private val listening: JsonStore<Listening>, scope: CoroutineScope) {
    val store = JsonStore(File(folder, "mixes.json"), DayMixes.serializer(), DayMixes(), scope)

    init {
        // A library that has just been filled should not have to wait for tomorrow.
        scope.launch { library.store.state.map { it.tracks.size }.distinctUntilChanged().collect { look() } }
    }

    fun today(): List<Mix> { look(); return store.value.mixes }

    /** Cheap when there is nothing to do. */
    @Synchronized fun look() {
        val today = LocalDate.now()
        val tracks = library.store.value.tracks
        val old = store.value
        if (old.day == today.toString() && (old.from >= 60 || tracks.size < old.from + 12)) return
        store.update { DayMixes(today.toString(), dailyMixes(tracks, listening.value, today, System.currentTimeMillis()), tracks.size) }
    }
}
