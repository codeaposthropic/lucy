package app.lucy.core

import app.lucy.core.net.*
import kotlin.test.*

class TasteTest {
    private fun t(artist: String, title: String) = Track("$artist$title", TrackKind.REMOTE, title, artist)

    @Test fun `keeps only full music videos`() {
        fun item(id: String, cat: String = "10", len: String = "PT3M20S", privacy: String = "public") =
            """{"id":"$id","snippet":{"title":"Band - Song $id (Official Video)","channelTitle":"BandVEVO","categoryId":"$cat","publishedAt":"2026-05-01T00:00:00Z","thumbnails":{"medium":{"url":"https://i/$id.jpg"}}},"contentDetails":{"duration":"$len"},"status":{"privacyStatus":"$privacy"}}"""
        val p = YouTubeAccount.parseSongs("""{"nextPageToken":"N","items":[${item("aaaaaaaaaaa")},${item("game", cat = "20")},${item("short", len = "PT30S")},${item("mix", len = "PT2H")},${item("gone", privacy = "private")}]}""")
        val s = p.songs.single()
        assertEquals("N", p.next); assertEquals("yaaaaaaaaaaa", s.id); assertEquals("Band", s.artist); assertEquals("Song aaaaaaaaaaa", s.title); assertEquals(200.0, s.duration)
        assertEquals("aaaaaaaaaaa", parseVideoId(s.pageUrl!!)); assertFalse(s.isFull)
    }

    @Test fun `seeds mix favourites with recent likes`() {
        val liked = listOf(t("New", "1"), t("Fresh feat. Guest", "1")) + List(5) { t("Old love", "$it") } + List(3) { t("Second", "$it") } + t("Once", "1")
        assertEquals(listOf("Old love", "Second", "New", "Fresh"), seedArtists(liked, 4))
        assertEquals(emptyList(), seedArtists(emptyList()))
    }

    @Test fun `blend skips known songs, doubles and artist floods`() {
        val a = listOf(t("A", "Known (Remastered)"), t("A", "1"), t("A", "2"), t("A", "3"), t("A", "4"))
        val b = listOf(t("B", "x"), t("B", "x (Live)"), t("A", "1"))
        assertEquals(listOf("Bx", "A1", "A2", "A3"), blend(listOf(a, b), listOf(t("A", "Known"))).map { it.id })
        assertEquals(1, blend(listOf(a), emptyList(), limit = 1).size)
    }

    @Test fun `reads spotify's data download`() {
        val s = SpotifyExport.parse("""{"tracks":[{"artist":"A","album":"L","track":"One","uri":"spotify:track:abc"},{"artist":"A"}],"albums":[],"bannedTracks":[{"artist":"B","album":"","track":"Two","uri":"spotify:track:def"}],"bannedArtists":[{"name":"Bad Band","uri":"spotify:artist:x"}]}""")!!
        assertEquals("sabc", s.liked.single().id); assertEquals("One", s.liked.single().title)
        assertEquals("Two", s.bannedTracks.single().title); assertEquals(listOf("Bad Band"), s.bannedArtists)
        assertNull(SpotifyExport.parse("""{"username":"someone"}""")); assertNull(SpotifyExport.parse("[]"))
        assertEquals(listOf("A1"), blend(listOf(listOf(t("Bad Band feat. A", "9"), t("A", "1"))), emptyList(), banned = setOf("bad band")).map { it.id })
    }

    @Test fun `reads deezer`() {
        assertEquals(listOf(27L to "Daft Punk"), Deezer.parseArtists("""{"data":[{"id":27,"name":"Daft Punk"},{"name":"no id"}]}"""))
        val d = Deezer.parseTracks("""{"data":[{"id":3135556,"title":"T","duration":224,"artist":{"name":"A"},"album":{"title":"L","cover_xl":"https://c/1000.jpg"}}]}""").single()
        assertEquals("d3135556", d.id); assertEquals(224.0, d.duration); assertNull(d.previewUrl)
        // Deezer reports a used-up quota as a normal answer with an error inside.
        assertEquals(emptyList(), Deezer.parseTracks("""{"error":{"type":"Exception","message":"Quota limit exceeded","code":4}}"""))
    }
}
