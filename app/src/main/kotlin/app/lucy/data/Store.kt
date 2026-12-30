package app.lucy.data

import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import java.io.File

val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; coerceInputValues = true }

/** State kept in memory and mirrored to one JSON file. Writes are atomic, so a crash never leaves half a file. */
@OptIn(FlowPreview::class)
class JsonStore<T : Any>(private val file: File, private val serializer: KSerializer<T>, default: T, scope: CoroutineScope) {
    private val flow = MutableStateFlow(load() ?: default)
    val state: StateFlow<T> = flow
    val value get() = flow.value

    init {
        scope.launch(Dispatchers.IO) { flow.drop(1).debounce(400).collect { write(it) } }
    }

    fun update(change: (T) -> T) = flow.update(change)

    @Synchronized fun write(value: T = this.value) {
        val target = AtomicFile(file)
        val out = target.startWrite()
        try {
            out.write(AppJson.encodeToString(serializer, value).toByteArray())
            target.finishWrite(out)
        } catch (e: Exception) {
            target.failWrite(out)
            Log.e("Lucy", "Could not save ${file.name}", e)
        }
    }

    private fun load(): T? {
        if (!file.exists()) return null
        return try {
            AppJson.decodeFromString(serializer, AtomicFile(file).readFully().decodeToString())
        } catch (e: Exception) {
            // Keep the damaged file for recovery instead of overwriting it.
            file.copyTo(File(file.path + ".damaged"), overwrite = true)
            Log.e("Lucy", "Could not read ${file.name}", e)
            null
        }
    }
}
