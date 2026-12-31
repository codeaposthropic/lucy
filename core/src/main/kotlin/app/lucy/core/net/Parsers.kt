package app.lucy.core.net

import app.lucy.core.LyricLine
import app.lucy.core.Lyrics
import app.lucy.core.Track
import app.lucy.core.TrackKind
import app.lucy.core.VideoCandidate
import app.lucy.core.parseLrc
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlin.math.abs

/** Turns service responses into models. No network here, so every shape can be tested from fixtures. */

internal val JSON = Json { ignoreUnknownKeys = true; isLenient = true }

internal fun JsonElement?.obj() = this as? JsonObject
internal fun JsonElement?.arr() = this as? JsonArray
internal fun JsonElement?.str() = (this as? JsonPrimitive)?.contentOrNull
internal fun JsonElement?.num() = (this as? JsonPrimitive)?.doubleOrNull
internal fun JsonElement?.at(vararg path: String): JsonElement? = path.fold(this) { e, k -> e.obj()?.get(k) }

object ITunes {
    fun parse(body: String): List<Track> = JSON.parseToJsonElement(body).at("results").arr().orEmpty().mapNotNull { item ->
        val o = item.obj() ?: return@mapNotNull null
        val id = o["trackId"].num()?.toLong() ?: return@mapNotNull null
        val preview = o["previewUrl"].str() ?: return@mapNotNull null
        Track(
            id = "r$id", kind = TrackKind.REMOTE,
            title = o["trackName"].str() ?: return@mapNotNull null,
            artist = o["artistName"].str().orEmpty(),
            album = o["collectionName"].str().orEmpty(),
            trackNo = o["trackNumber"].num()?.toInt(), discNo = o["discNumber"].num()?.toInt(),
            year = o["releaseDate"].str()?.take(4)?.toIntOrNull(),
            genre = o["primaryGenreName"].str(),
            duration = (o["trackTimeMillis"].num() ?: 0.0) / 1000,
            codec = "AAC", coverUrl = o["artworkUrl100"].str()?.let(::cover600), previewUrl = preview,
        )
    }

    /** Apple's artwork addresses carry the size, so the 600 px square is a rename away. */
    fun cover600(url: String) = url.replace(Regex("""/\d+x\d+(bb)?(-\d+)?\.(jpg|png|webp)$"""), "/600x600bb.jpg")
}

/** Audius: free full songs. Anonymous reads are allowed by its published API description. */
object Audius {
    const val BASE = "https://api.audius.co/v1"

    fun parse(body: String): List<Track> = JSON.parseToJsonElement(body).at("data").arr().orEmpty().mapNotNull { e ->
        fun flag(k: String, default: Boolean) = (e.at(k) as? JsonPrimitive)?.booleanOrNull ?: default
        val id = e.at("id").str() ?: return@mapNotNull null
        // Only what anyone may hear in full: nothing hidden, deleted, paid or token-gated.
        if (!flag("is_streamable", true) || flag("is_stream_gated", false) || flag("is_delete", false) || flag("is_unlisted", false)) return@mapNotNull null
        if ((e.at("access", "stream") as? JsonPrimitive)?.booleanOrNull == false) return@mapNotNull null
        val art = e.at("artwork")
        Track(
            id = "a$id", kind = TrackKind.REMOTE,
            title = e.at("title").str()?.trim() ?: return@mapNotNull null,
            artist = e.at("user", "name").str().orEmpty().trim(),
            album = e.at("album_backlink", "playlist_name").str().orEmpty(),
            year = e.at("release_date").str()?.let { Regex("\\d{4}").find(it)?.value?.toInt() },
            genre = e.at("genre").str(), duration = e.at("duration").num() ?: 0.0, codec = "MP3",
            coverUrl = art.at("480x480").str() ?: art.at("1000x1000").str() ?: art.at("150x150").str(),
            streamUrl = "$BASE/tracks/$id/stream",
            downloadable = flag("is_downloadable", false) && !flag("is_download_gated", false),
            pageUrl = e.at("permalink").str()?.let { if (it.startsWith("/")) "https://audius.co$it" else it },
        )
    }
}

/**
 * The Internet Archive's netlabels: albums their labels gave away under Creative Commons.
 * Only that collection is read, because anyone may upload to the open ones and claim a licence.
 */
object Archive {
    const val BASE = "https://archive.org"
    private const val WHERE = "mediatype:audio AND collection:netlabels AND format:\"VBR MP3\" AND licenseurl:*creativecommons.org* AND NOT access-restricted-item:true"

    /** The query for the search page. Words are quoted, so nothing typed can act as an operator. */
    fun query(term: String?, subject: String?): String {
        val words = term.orEmpty().split(Regex("""[^\p{L}\p{N}\p{M}]+""")).filter { it.isNotEmpty() }.map { "\"$it\"" }
        return (listOf(WHERE) + words + listOfNotNull(subject?.let { "subject:\"$it\"" })).joinToString(" AND ")
    }

    fun parseSearch(body: String): List<String> = JSON.parseToJsonElement(body).at("response", "docs").arr().orEmpty().mapNotNull { it.at("identifier").str() }

    /** Creative Commons licences and public domain marks. Every one of them allows a personal copy. */
    fun mayKeep(licence: String?) = licence != null && Regex("""https?://(www\.)?creativecommons\.org/(licenses|publicdomain)/.+""", RegexOption.IGNORE_CASE).matches(licence.trim())

    /** The MP3s of one album. Empty when the album or a file may not be kept. */
    fun parseItem(body: String): List<Track> {
        val root = JSON.parseToJsonElement(body)
        val meta = root.at("metadata")
        val id = meta.at("identifier").str() ?: return emptyList()
        if (!mayKeep(first(meta.at("licenseurl"))) || first(meta.at("access-restricted-item")) == "true") return emptyList()
        val album = first(meta.at("title")).orEmpty().trim()
        val by = first(meta.at("creator")).orEmpty().trim()
        val all = root.at("files").arr().orEmpty().filter { f -> f.at("private").str() != "true" && f.at("name").str()?.endsWith(".mp3", ignoreCase = true) == true }
        // The same song is often there in several qualities. A copy names the file it was made from.
        return all.groupBy { f -> (f.at("original").str() ?: f.at("name").str()!!).substringBeforeLast('.').removeSuffix("_vbr").removeSuffix("_64kb") }.values.mapNotNull { same ->
            val f = same.maxBy { rank(it.at("format").str()) }
            val name = f.at("name").str()!!
            // Radio shows and whole mixes are not songs.
            val duration = seconds(f.at("length").str())?.takeIf { it <= 20 * 60 } ?: return@mapNotNull null
            val about = same.firstOrNull { it.at("title").str() != null } ?: f
            val artist = about.at("artist").str()?.trim()?.ifEmpty { null } ?: about.at("creator").str()?.trim()?.ifEmpty { null } ?: by
            Track(
                id = "ia-$id-${Integer.toHexString(name.hashCode())}", kind = TrackKind.REMOTE,
                title = clean(about.at("title").str()?.trim()?.ifEmpty { null } ?: name.substringAfterLast('/').substringBeforeLast('.').replace('_', ' '), artist),
                artist = artist,
                album = album,
                trackNo = about.at("track").str()?.substringBefore('/')?.trim()?.toIntOrNull(),
                year = (first(meta.at("date")) ?: first(meta.at("year")))?.let { Regex("\\d{4}").find(it)?.value?.toInt() },
                duration = duration, codec = "MP3",
                coverUrl = "$BASE/services/img/$id",
                streamUrl = "$BASE/download/$id/${path(name)}",
                downloadable = true, pageUrl = "$BASE/details/$id",
            )
        }.sortedBy { it.trackNo ?: Int.MAX_VALUE }
    }

    /**
     * One list from several albums. For a search, songs that match by name come first. Without one,
     * at most [each] songs per album, so a long album does not fill the list.
     */
    fun mix(albums: List<List<Track>>, term: String?, each: Int = 3, limit: Int = 40): List<Track> {
        val words = term.orEmpty().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val songs = if (words.isEmpty()) albums.flatMap { it.take(each) } else {
            fun hits(text: String) = words.count { it in text.lowercase() }
            albums.flatten().sortedByDescending { t -> hits(t.title) * 2 + hits(t.artist) * 2 + hits(t.album) }
        }
        return songs.distinctBy { it.id }.take(limit)
    }

    /** A field is a string, or a list when it was filled in more than once. */
    private fun first(e: JsonElement?) = e.str() ?: e.arr()?.firstOrNull().str()

    private fun rank(format: String?) = when { format == null -> 0; "64Kbps" in format -> 1; "128Kbps" in format -> 2; "VBR" in format -> 3; else -> 4 }

    /** "245.31" or "4:05". */
    private fun seconds(s: String?): Double? = (s?.toDoubleOrNull() ?: YouTube.parseClock(s)?.toDouble())?.takeIf { it > 0 }

    /** Drops the track number and the artist that many labels put in front: "01 - Band - Song", "1-19 - Song", "01.Song". "24 Hours" stays. */
    private fun clean(title: String, artist: String): String {
        val name = title.replace(Regex("""^(\d{1,2}[-.])?(0\d[ ._-]+|\d{1,3}(\.| *[-_]) *)(?=\S)"""), "").trim()
        return (if (artist.isNotEmpty() && name.startsWith("$artist - ", ignoreCase = true)) name.drop(artist.length + 3).trim() else name).ifEmpty { title }
    }

    private fun path(name: String) = name.split('/').joinToString("/") { java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
}

object LrcLib {
    fun parseOne(body: String): Lyrics? = lyrics(JSON.parseToJsonElement(body))

    /** Search results, closest duration first, synced before plain. */
    fun parseSearch(body: String, duration: Double): Lyrics? {
        val items = JSON.parseToJsonElement(body).arr().orEmpty()
        fun off(e: JsonElement) = if (duration > 0) abs((e.at("duration").num() ?: 1e6) - duration) else 0.0
        val sorted = items.sortedWith(
            compareBy<JsonElement> { it.at("syncedLyrics").str().isNullOrBlank() }.thenBy { off(it) > 2 }
                // Among versions that fit, one in letters the reader knows.
                .thenBy { e -> (e.at("syncedLyrics").str() ?: e.at("plainLyrics").str()).orEmpty().any { it in '\u0600'..'\u06FF' } }.thenBy(::off),
        )
        return sorted.firstNotNullOfOrNull(::lyrics)
    }

    private fun lyrics(o: JsonElement): Lyrics? {
        val text = o.at("syncedLyrics").str()?.takeIf { it.isNotBlank() } ?: o.at("plainLyrics").str() ?: return null
        return parseLrc(text, "LRCLIB", o.at("duration").num())
    }
}

/** YouTube Music's song search: like YouTube's, but every result carries its album's square cover. */
object YouTubeMusic {
    const val URL = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
    /** Songs only, no videos, artists or playlists. */
    private const val SONGS = "EgWKAQIIAWoKEAkQBRAKEAMQBA=="
    private const val VIDEOS = "EgWKAQIQAWoKEAkQChAFEAMQBA=="

    fun request(query: String, videos: Boolean = false) =
        """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20261215.01.00","hl":"en"}},"query":${JsonPrimitive(query)},"params":"${if (videos) VIDEOS else SONGS}"}"""

    fun parse(body: String): List<VideoCandidate> {
        val out = LinkedHashMap<String, VideoCandidate>()
        fun visit(e: JsonElement) {
            when (e) {
                is JsonObject -> {
                    e["musicResponsiveListItemRenderer"].obj()?.let { r -> song(r)?.let { out.putIfAbsent(it.videoId, it) } }
                    for ((k, v) in e) if (k != "musicResponsiveListItemRenderer") visit(v)
                }
                is JsonArray -> e.forEach(::visit)
                else -> {}
            }
        }
        visit(JSON.parseToJsonElement(body))
        return out.values.toList()
    }

    private fun song(r: JsonObject): VideoCandidate? {
        val columns = r["flexColumns"].arr().orEmpty().map { c -> c.at("musicResponsiveListItemFlexColumnRenderer", "text", "runs").arr().orEmpty().joinToString("") { it.at("text").str().orEmpty() } }
        // "Artist & Artist • Album • 3:54"
        val facts = columns.getOrNull(1)?.split(" • ") ?: return null
        val duration = YouTube.parseClock(facts.last()) ?: return null
        val art = r["thumbnail"].at("musicThumbnailRenderer", "thumbnail", "thumbnails").arr()?.lastOrNull().at("url").str() ?: return null
        // Some answers only name the video in the link behind the title.
        val id = r["playlistItemData"].at("videoId").str() ?: first(r) { it["watchEndpoint"].at("videoId").str() } ?: return null
        return VideoCandidate(id, columns[0], facts[0], duration, sized(art, 600), facts.getOrNull(facts.size - 2).orEmpty().takeIf { facts.size > 2 }.orEmpty())
    }

    // Lyrics take two steps: the song's page names its lyrics page, and that page has the lines.
    const val NEXT = "https://www.youtube.com/youtubei/v1/next?prettyPrint=false"
    const val BROWSE = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"

    fun songRequest(videoId: String) =
        """{"context":{"client":{"clientName":"WEB_REMIX","clientVersion":"1.20261215.01.00","hl":"en"}},"videoId":${JsonPrimitive(videoId)},"isAudioOnly":true}"""

    /** The website only gets the words. The times come with the answer meant for phones. */
    fun lyricsRequest(page: String, visitor: String? = null) =
        """{"context":{"client":{"clientName":"ANDROID_MUSIC","clientVersion":"7.21.50","hl":"en"${visitor?.let { ""","visitorData":${JsonPrimitive(it)}""" }.orEmpty()}}},"browseId":${JsonPrimitive(page)}}"""

    /** YouTube's own name for an anonymous visitor. The same visitor keeps getting the same kind of answers. */
    fun parseVisitor(body: String): String? = JSON.parseToJsonElement(body).at("responseContext", "visitorData").str()

    /** Null when the song has no lyrics tab. */
    fun parseLyricsPage(body: String): String? = first(JSON.parseToJsonElement(body)) { o -> o["browseEndpoint"].at("browseId").str()?.takeIf { it.startsWith("MPLY") } }

    /** [duration] is the length of the recording these lyrics belong to. */
    fun parseLyrics(body: String, duration: Double): Lyrics? {
        val root = JSON.parseToJsonElement(body)
        val timed = first(root) { it["timedLyricsData"].arr() }.orEmpty()
        class Line(val text: String, val start: Double?, val end: Double?)
        val lines = timed.map { l ->
            fun time(k: String) = l.at("cueRange", k).num()?.div(1000)
            Line(l.at("lyricLine").str().orEmpty().trim().trim('♪', '♫').trim(), time("startTimeMilliseconds"), time("endTimeMilliseconds"))
        }
        if (lines.none { it.text.isNotEmpty() }) {
            val words = first(root) { it["musicDescriptionShelfRenderer"].at("description", "runs").arr() }?.joinToString("") { it.at("text").str().orEmpty() }
            return words?.let { parseLrc(it, SOURCE, duration) }?.copy(synced = false)
        }
        // Some songs only have their words here, without a single time.
        if (lines.any { it.start == null }) return Lyrics(false, lines.map { LyricLine(0.0, it.text) }, SOURCE, duration)
        val sorted = lines.sortedBy { it.start }
        val out = ArrayList<LyricLine>()
        for ((i, l) in sorted.withIndex()) {
            out += LyricLine(l.start!!, l.text)
            // A long break between two lines is shown as one, instead of leaving the last line lit.
            val next = sorted.getOrNull(i + 1)?.start ?: duration
            if (l.text.isNotEmpty() && l.end != null && l.end > l.start && next - l.end > 4) out += LyricLine(l.end, "")
        }
        return Lyrics(true, out, SOURCE, duration)
    }

    private const val SOURCE = "YouTube Music"

    private fun <T : Any> first(e: JsonElement, pick: (JsonObject) -> T?): T? = when (e) {
        is JsonObject -> pick(e) ?: e.values.firstNotNullOfOrNull { first(it, pick) }
        is JsonArray -> e.firstNotNullOfOrNull { first(it, pick) }
        else -> null
    }

    /** The size is part of Google's picture addresses: "...=w120-h120-l90-rj". */
    fun sized(url: String, side: Int) = url.replace(Regex("""=w\d+-h\d+"""), "=w$side-h$side")
}

object YouTube {
    const val MAX_CANDIDATES = 6

    /** Reads the results embedded in the desktop search page. */
    fun parseSearchPage(html: String): List<VideoCandidate> {
        val json = extractObject(html, "ytInitialData") ?: return emptyList()
        return parseResults(JSON.parseToJsonElement(json), 20)
    }

    /** The videos in search results or on a channel's page, in both of the layouts YouTube uses. */
    internal fun parseResults(root: JsonElement, limit: Int = 60): List<VideoCandidate> {
        val out = LinkedHashMap<String, VideoCandidate>()
        fun visit(e: JsonElement) {
            if (out.size >= limit) return
            when (e) {
                is JsonObject -> {
                    e["videoRenderer"].obj()?.let { r -> candidate(r)?.let { out.putIfAbsent(it.videoId, it) } }
                    e["lockupViewModel"].obj()?.let { r -> lockup(r)?.let { out.putIfAbsent(it.videoId, it) } }
                    for ((k, v) in e) if (k != "videoRenderer" && k != "lockupViewModel" && k != "adSlotRenderer") visit(v)
                }
                is JsonArray -> e.forEach(::visit)
                else -> {}
            }
        }
        visit(root)
        return out.values.toList()
    }

    private fun text(e: JsonElement?) = e.at("simpleText").str() ?: e.at("content").str() ?: e.at("runs").arr()?.joinToString("") { it.at("text").str().orEmpty() }

    private fun candidate(r: JsonObject): VideoCandidate? {
        val id = r["videoId"].str() ?: return null
        // Live streams have no length and can never start at 0:00.
        val duration = parseClock(text(r["lengthText"])) ?: return null
        return VideoCandidate(id, text(r["title"]) ?: return null, text(r["ownerText"]) ?: text(r["longBylineText"]).orEmpty(), duration)
    }

    /** The newer card layout: same facts, different nesting. */
    private fun lockup(r: JsonObject): VideoCandidate? {
        if (r["contentType"].str()?.contains("VIDEO") != true) return null
        val id = r["contentId"].str() ?: return null
        val meta = r["metadata"].at("lockupMetadataViewModel")
        val title = text(meta.at("title")) ?: return null
        val channel = meta.at("metadata", "contentMetadataViewModel", "metadataRows").arr()?.firstOrNull()
            .at("metadataParts").arr()?.firstOrNull().let { text(it.at("text")) }.orEmpty()
        val duration = findClock(r["contentImage"] ?: return null) ?: return null
        return VideoCandidate(id, title, channel, duration)
    }

    private fun findClock(e: JsonElement): Int? = when (e) {
        is JsonPrimitive -> if (e.isString) parseClock(e.content) else null
        is JsonArray -> e.firstNotNullOfOrNull(::findClock)
        is JsonObject -> e.values.firstNotNullOfOrNull(::findClock)
    }

    fun parseClock(s: String?): Int? {
        if (s == null || !Regex("""\d{1,2}(:\d{2}){1,2}""").matches(s.trim())) return null
        return s.trim().split(':').fold(0) { a, p -> a * 60 + p.toInt() }
    }

    /** Finds `name = {...}` and returns the balanced object. */
    private fun extractObject(html: String, name: String): String? {
        var from = 0
        while (true) {
            val at = html.indexOf(name, from).takeIf { it >= 0 } ?: return null
            from = at + name.length
            val open = html.indexOf('{', at)
            if (open < 0 || open - at > 40 || '=' !in html.substring(at, open)) continue
            var depth = 0
            var quoted = false
            var i = open
            while (i < html.length) {
                val c = html[i]
                if (quoted) { if (c == '\\') i++ else if (c == '"') quoted = false }
                else when (c) { '"' -> quoted = true; '{' -> depth++; '}' -> if (--depth == 0) return html.substring(open, i + 1) }
                i++
            }
            return null
        }
    }

    // Data API v3, used when the user adds a key.
    fun parseApiSearch(body: String): List<String> = JSON.parseToJsonElement(body).at("items").arr().orEmpty().mapNotNull { it.at("id", "videoId").str() }

    fun parseApiVideos(body: String): List<VideoCandidate> = JSON.parseToJsonElement(body).at("items").arr().orEmpty().mapNotNull {
        VideoCandidate(
            it.at("id").str() ?: return@mapNotNull null, it.at("snippet", "title").str().orEmpty(), it.at("snippet", "channelTitle").str().orEmpty(),
            runCatching { java.time.Duration.parse(it.at("contentDetails", "duration").str()).seconds.toInt() }.getOrDefault(0),
        )
    }

    fun parseOEmbed(body: String): Pair<String, String>? = JSON.parseToJsonElement(body).let { (it.at("title").str() ?: return null) to it.at("author_name").str().orEmpty() }
}
