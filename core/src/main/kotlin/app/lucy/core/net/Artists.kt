package app.lucy.core.net

import app.lucy.core.Artist
import app.lucy.core.VideoCandidate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Artists and channels on YouTube: finding them, and what is on their pages. */
object YouTubeArtists {
    const val SEARCH = "https://www.youtube.com/youtubei/v1/search?prettyPrint=false"
    const val BROWSE = "https://www.youtube.com/youtubei/v1/browse?prettyPrint=false"
    private const val ARTISTS = "EgWKAQIgAWoKEAkQBRAKEAMQBA=="
    /** The "Videos" tab of a channel, newest first. */
    private const val VIDEOS = "EgZ2aWRlb3PyBgQKAjoA"
    private const val MUSIC = """{"clientName":"WEB_REMIX","clientVersion":"1.20261215.01.00","hl":"en"}"""
    private const val WEB = """{"clientName":"WEB","clientVersion":"2.20261215.01.00","hl":"en"}"""

    private fun body(client: String, vararg fields: Pair<String, String>) =
        """{"context":{"client":$client},${fields.joinToString(",") { (k, v) -> "\"$k\":${JsonPrimitive(v)}" }}}"""

    fun artistsRequest(query: String) = body(MUSIC, "query" to query, "params" to ARTISTS)
    /** Ordinary YouTube: every upload and channel, also those that YouTube Music does not know. */
    fun allRequest(query: String) = body(WEB, "query" to query)
    fun pageRequest(id: String) = body(MUSIC, "browseId" to id)
    fun uploadsRequest(channel: String) = body(WEB, "browseId" to channel, "params" to VIDEOS)
    fun moreRequest(token: String) = body(WEB, "continuation" to token)

    fun parseArtists(body: String): List<Artist> = all(JSON.parseToJsonElement(body), "musicResponsiveListItemRenderer").mapNotNull { r ->
        val columns = r["flexColumns"].arr().orEmpty().map { runs(it.at("musicResponsiveListItemFlexColumnRenderer", "text")) }
        Artist(channel(r) ?: return@mapNotNull null, columns.firstOrNull() ?: return@mapNotNull null, columns.getOrNull(1).orEmpty().substringAfter(" • ", ""), picture(r["thumbnail"]))
    }.distinctBy { it.id }

    /** The channels among ordinary search results. */
    fun parseChannels(body: String): List<Artist> = all(JSON.parseToJsonElement(body), "channelRenderer").mapNotNull { r ->
        val counts = listOf("videoCountText", "subscriberCountText").map { r[it].at("simpleText").str() ?: runs(r[it]) }
        Artist(r["channelId"].str() ?: return@mapNotNull null, r["title"].at("simpleText").str() ?: return@mapNotNull null, counts.firstOrNull { "subscriber" in it }.orEmpty(), picture(r["thumbnail"]))
    }.distinctBy { it.id }

    fun parseVideos(body: String): List<VideoCandidate> = YouTube.parseResults(JSON.parseToJsonElement(body))

    /** @property list the playlist with all songs, when there are more than [songs] */
    class Page(val artist: Artist, val channel: String, val songs: List<VideoCandidate>, val list: String?, val similar: List<Artist>)

    fun parsePage(body: String, id: String): Page {
        val root = JSON.parseToJsonElement(body)
        val header = root.at("header").obj()?.values?.firstOrNull()
        val button = header.at("subscriptionButton", "subscribeButtonRenderer")
        val shelf = all(root, "musicShelfRenderer").firstOrNull()
        val fans = runs(header.at("subscriptionButton", "subscribeButtonRenderer", "subscriberCountText"))
        return Page(
            Artist(id, runs(header.at("title")), if (fans.isEmpty()) "" else "$fans subscribers", picture(header.at("thumbnail") ?: header.at("foregroundThumbnail"))),
            // Songs belong to a page that YouTube makes for the artist, videos to the channel they run themselves.
            button.at("channelId").str() ?: id,
            shelf?.let(::rows).orEmpty(), shelf?.get("bottomEndpoint").at("browseEndpoint", "browseId").str()?.takeIf { it.startsWith("VL") },
            all(root, "musicTwoRowItemRenderer").mapNotNull { r ->
                val to = r["navigationEndpoint"].at("browseEndpoint")
                val who = to.at("browseId").str()?.takeIf { it.startsWith("UC") } ?: return@mapNotNull null
                Artist(who, runs(r["title"]), runs(r["subtitle"]), picture(r["thumbnailRenderer"]))
            }.distinctBy { it.id },
        )
    }

    /** Songs in a list, where artist, plays, album and length each have their own column. */
    fun parseSongList(body: String): List<VideoCandidate> = rows(JSON.parseToJsonElement(body))

    private fun rows(e: JsonElement): List<VideoCandidate> = all(e, "musicResponsiveListItemRenderer").mapNotNull { r ->
        val c = r["flexColumns"].arr().orEmpty().map { runs(it.at("musicResponsiveListItemFlexColumnRenderer", "text")) }
        val length = r["fixedColumns"].arr()?.firstOrNull().let { runs(it.at("musicResponsiveListItemFixedColumnRenderer", "text")) }
        val art = picture(r["thumbnail"])
        VideoCandidate(r["playlistItemData"].at("videoId").str() ?: return@mapNotNull null, c.getOrNull(0) ?: return@mapNotNull null, c.getOrNull(1).orEmpty(), YouTube.parseClock(length) ?: 0, art, c.getOrNull(3).orEmpty())
    }.distinctBy { it.videoId }

    /** Asks for the uploads after these. The page has more tokens after this one, for its side panels. */
    fun parseMore(body: String): String? = all(JSON.parseToJsonElement(body), "continuationItemRenderer").firstOrNull()?.get("continuationEndpoint").at("continuationCommand", "token").str()

    private fun channel(r: JsonObject) = r["navigationEndpoint"].at("browseEndpoint", "browseId").str()?.takeIf { it.startsWith("UC") }

    private fun runs(e: JsonElement?) = e.at("runs").arr().orEmpty().joinToString("") { it.at("text").str().orEmpty() }

    private fun picture(e: JsonElement?): String? {
        val url = e?.let { all(it, "thumbnails", ::last) }?.firstOrNull()?.at("url").str() ?: return null
        return YouTubeMusic.sized(if (url.startsWith("//")) "https:$url" else url, 400)
    }

    private fun last(e: JsonElement) = e.arr()?.lastOrNull().obj()

    /** Every value called [name], in reading order. What is inside one is not searched again. */
    private fun all(e: JsonElement, name: String, read: (JsonElement) -> JsonObject? = { it.obj() }): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        fun visit(e: JsonElement) {
            when (e) {
                is JsonObject -> for ((k, v) in e) if (k == name) read(v)?.let(out::add) else visit(v)
                is JsonArray -> e.forEach(::visit)
                else -> {}
            }
        }
        visit(e)
        return out
    }
}
