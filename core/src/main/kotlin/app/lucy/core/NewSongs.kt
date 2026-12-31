package app.lucy.core

import kotlinx.serialization.Serializable

/** What Lucy remembers between two looks for new songs. */
@Serializable
data class Watch(
    /** Milliseconds. Songs that reached the phone before this were there for an earlier import, so they were left out on purpose. 0 until the first look. */
    val since: Long = 0,
    /** Imported folders that have been looked through before. */
    val folders: Set<String> = emptySet(),
    /** Files that are not coming in: refused ones, and what a folder already held at the first look. */
    val seen: Set<String> = emptySet(),
)

/** An audio file found on the phone. */
data class PhoneFile(
    val id: String,
    val uri: String,
    val path: String,
    /** Milliseconds. */
    val modified: Long,
    /** When Android first listed it, in milliseconds. Null for a file from a [folder], where nobody keeps that. */
    val added: Long? = null,
    val folder: String? = null,
)

class NewFiles(val add: List<PhoneFile>, val watch: Watch, /** Something is still being copied. Look again shortly. */ val unfinished: Boolean)

/** Shorter than this is almost always a message tone or a game sound. */
const val SHORTEST_SONG = 20.0
const val SETTLE_MS = 10_000L

private val NOT_MUSIC = setOf(
    "ringtones", "ringtone", "notifications", "notification", "alarms", "podcasts", "audiobooks",
    "recordings", "recording", "recorder", "voicerecorder", "soundrecorder", "voicerecordings", "soundrecordings", "voicenotes", "voicememos",
    "call", "calls", "callrecordings", "callrecording", "callrecorder", "phonerecord", "whatsappvoicenotes", "whatsappbusinessvoicenotes", "telegramvoice",
)
/** The names messengers and recorders give to what someone said, not sang. */
private val SPOKEN = Regex("""^(ptt-\d{8}-wa\d+|aud-\d{8}-wa\d+\.(opus|m4a|aac|ogg)|(voice|recording|rec|call|audio)[ _-]?\d[\d _.-]*\.\w+$|(voice|call) ?record.*|whatsapp ptt.*|new recording.*)""", RegexOption.IGNORE_CASE)

/** By where it is and what it is called. Android's own "is music" also says yes to voice notes in most folders. */
fun notMusic(path: String): Boolean {
    val parts = path.split('/').filter { it.isNotEmpty() }
    return parts.dropLast(1).any { p -> p.startsWith(".") || p.lowercase().filter { it.isLetterOrDigit() } in NOT_MUSIC } || SPOKEN.containsMatchIn(parts.lastOrNull().orEmpty())
}

/** The last time the whole phone was imported, or else the last import of any kind. */
private fun lastImport(tracks: List<Track>): Long? {
    val local = tracks.filter { it.kind == TrackKind.LOCAL }
    return (local.filter { it.uri.orEmpty().startsWith("content://media/") }.ifEmpty { local }).maxOfOrNull { it.addedAt }
}

/** Decides which of the [files] on the phone are new. [removed] are the songs that were taken out of the library. */
fun newFiles(files: List<PhoneFile>, tracks: List<Track>, removed: Set<String>, watch: Watch, now: Long): NewFiles {
    val since = watch.since.takeIf { it > 0 } ?: lastImport(tracks) ?: now
    val ids = tracks.mapTo(HashSet()) { it.id }
    val uris = tracks.mapNotNullTo(HashSet()) { it.uri }
    val open = files.filter { it.id !in ids && it.uri !in uris && it.id !in removed && it.id !in watch.seen && !notMusic(it.path) }
    val (fresh, old) = open.partition { f -> if (f.added != null) f.added > since else f.folder in watch.folders || f.modified > since }
    // Listed by Android as new wins over a folder that cannot tell.
    val wanted = fresh.distinctBy { it.id }
    val wantedIds = wanted.mapTo(HashSet()) { it.id }
    val (copying, ready) = wanted.partition { now - it.modified in 0 until SETTLE_MS }
    return NewFiles(
        ready,
        Watch(since, watch.folders + files.mapNotNull { it.folder }, watch.seen + old.filter { it.folder != null && it.id !in wantedIds }.map { it.id }),
        copying.isNotEmpty(),
    )
}
