package app.lucy.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.io.IOException

/** Lyrics in another language, line by line, from Google Translate. Each song is asked for once and then kept, so it also works offline. */
class Translator(private val folder: File, private val post: suspend (String, Map<String, String>) -> String) {
    private val turn = Mutex()

    /** Each line with its translation. Lines that stay the same are left out. Throws when Google can't be reached. */
    suspend fun translate(trackId: String, lines: List<String>, to: String): Map<String, String> = withContext(Dispatchers.IO) {
        val wanted = lines.map { it.trim() }.filter { l -> l.any(Char::isLetter) }.distinct()
        if (wanted.isEmpty() || to !in LANGUAGES) return@withContext emptyMap()
        turn.withLock {
            val file = File(folder, "$trackId.$to.json")
            val known = try { if (file.exists()) AppJson.decodeFromString(KEPT, file.readText()) else emptyMap() } catch (_: IllegalArgumentException) { emptyMap() }
            val missing = wanted.filter { it !in known }
            val all = if (missing.isEmpty()) known else (known.filterKeys { it in wanted } + ask(missing, to)).also { m -> try { file.writeText(AppJson.encodeToString(KEPT, m)) } catch (_: IOException) {} }
            all.filter { (from, new) -> new.isNotBlank() && !new.equals(from, ignoreCase = true) }
        }
    }

    private suspend fun ask(lines: List<String>, to: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        var part = ArrayList<String>()
        suspend fun send() { if (part.isNotEmpty()) { out += whole(part, to); part = ArrayList() } }
        for (l in lines) { if (part.sumOf { it.length + 1 } + l.length > MOST) send(); part += l }
        send()
        return out
    }

    /** Google keeps line breaks, and with them which line is which. Should that fail once, halves are tried, down to a single line. */
    private suspend fun whole(lines: List<String>, to: String): Map<String, String> {
        val answer = parse(post(URL, mapOf("client" to "gtx", "sl" to "auto", "tl" to to, "dt" to "t", "q" to lines.joinToString("\n"))))
        val back = answer.split('\n').map { it.trim() }
        if (back.size == lines.size) return lines.zip(back).toMap()
        if (lines.size == 1) return mapOf(lines[0] to back.joinToString(" "))
        val half = lines.size / 2
        return whole(lines.take(half), to) + whole(lines.drop(half), to)
    }

    companion object {
        val LANGUAGES = linkedMapOf("en" to "English", "hi" to "Hindi", "ne" to "Nepali")
        private const val URL = "https://translate.googleapis.com/translate_a/single"
        private const val MOST = 1500
        private val KEPT = MapSerializer(String.serializer(), String.serializer())

        fun parse(body: String): String = try {
            ((Json.parseToJsonElement(body) as JsonArray)[0] as JsonArray).joinToString("") { ((it as JsonArray)[0] as? JsonPrimitive)?.contentOrNull.orEmpty() }
        } catch (e: RuntimeException) { throw IOException("Google Translate sent something else", e) }
    }
}
