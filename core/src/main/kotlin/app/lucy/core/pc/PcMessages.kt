package app.lucy.core.pc

import app.lucy.core.Track
import app.lucy.core.quality
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URLDecoder

/** What the phone and Lucy on the PC say to each other. The other side is in pc/phones.go. */
internal val PcJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }

/** A PC this phone was paired with. */
@Serializable
data class Pc(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    /** SHA-256 of its certificate. Nobody else can pose as this PC. */
    val print: String,
    val token: String,
)

@Serializable
data class PhoneSong(
    val id: String, val title: String, val artist: String, val album: String, val seconds: Double, val quality: String,
    val liked: Boolean, val cover: String, val fromPc: Boolean,
)

@Serializable
data class PhonePlaylist(val id: String, val name: String, val songs: List<String>)

@Serializable
data class PhoneLibrary(
    val songs: List<PhoneSong>,
    val playlists: List<PhonePlaylist>,
    /** Taken out by the user. The PC does not send them again by itself. */
    val gone: List<String> = emptyList(),
    /** Duplicates that were taken out, with the song that was kept. */
    val same: Map<String, String> = emptyMap(),
)

fun Track.forPc() = PhoneSong(id, title, artist, album, duration, quality(this), liked, coverFile.orEmpty(), fromPc)

/** Each command says how things should be, so carrying one out twice does no harm. */
@Serializable
data class PcCommand(
    val id: String, val `do`: String, val song: String = "", val title: String = "", val artist: String = "", val album: String = "",
    val on: Boolean = false, val playlist: String = "", val name: String = "", val songs: List<String> = emptyList(),
)

@Serializable
data class PcSong(val id: String, val name: String, val size: Long, val folder: String = "", val lyrics: Boolean = false, val art: Boolean = false)

/** How a song or a command went. [note] tells the user on the PC why it failed. */
@Serializable
data class PcDone(val id: String, val ok: Boolean = true, val note: String = "")

@Serializable
internal data class PcAsk(val hash: String, val library: PhoneLibrary? = null, val done: List<PcDone> = emptyList())

@Serializable
internal data class PcReply(
    val rev: Long = 0, val needLibrary: Boolean = false, val commands: List<PcCommand> = emptyList(), val songs: List<PcSong> = emptyList(),
    val covers: List<String> = emptyList(), val left: Int = 0,
)

/** What the QR code on the PC holds, or what the user typed. */
data class PairLink(val code: String, val id: String? = null, val hosts: List<String> = emptyList(), val port: Int = PC_PORT)

const val PC_PORT = 47801
const val PC_FIND_PORT = 47800

/** Reads the text of the QR code. Null when it is some other code. */
fun parsePairLink(text: String): PairLink? {
    if (!text.startsWith("lucy-pc:1?")) return null
    val parts = text.substringAfter('?').split('&').associate { it.substringBefore('=') to runCatching { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("") }
    val code = cleanCode(parts["c"].orEmpty()) ?: return null
    return PairLink(code, parts["i"], parts["h"].orEmpty().split(',').filter { it.isNotBlank() }, parts["p"]?.toIntOrNull() ?: PC_PORT)
}

/** The code as the PC knows it, however it was typed. Null when it can't be one. */
fun cleanCode(typed: String): String? =
    typed.uppercase().filter { it.isLetterOrDigit() }.replace('O', '0').replace('I', '1').replace('L', '1').takeIf { it.length == 10 && it.all { c -> c in '0'..'9' || c in 'A'..'Z' } }

/** An address the user copied from the PC's window. */
fun parseAddress(typed: String): Pair<String, Int>? = Regex("""^\s*(\d{1,3}(?:\.\d{1,3}){3})(?::(\d{1,5}))?\s*$""").find(typed)?.let { it.groupValues[1] to (it.groupValues[2].toIntOrNull() ?: PC_PORT) }
