package app.lucy.core

import app.lucy.core.net.*
import kotlin.test.*

class TextTest {
    @Test fun `parses lrc`() {
        val l = parseLrc("\uFEFF[ti:Song]\n[offset:+500]\n[00:12.50][01:02.5]Again\n[00:01.250]First <00:01.50>word\n[00:20]", "x")!!
        assertTrue(l.synced)
        assertEquals(listOf(0.75, 12.0, 19.5, 62.0), l.lines.map { it.time })
        assertEquals("First word", l.lines[0].text)
        assertFalse(parseLrc("one\n\ntwo\n", "x")!!.synced)
        assertNull(parseLrc("[ar:Nobody]\n\n", "x"))
    }

    @Test fun `active line and timing`() {
        val lines = listOf(LyricLine(1.0, "a"), LyricLine(3.0, "b"), LyricLine(5.0, "c"))
        assertEquals(listOf(-1, 0, 0, 1, 2), listOf(0.5, 1.0, 2.9, 3.0, 99.0).map { activeLine(lines, it) })
        // With 200 ms of Bluetooth delay a line lights up 200 ms later on the clock.
        val bt = LyricTiming(latencyMs = 200)
        assertEquals(0, activeLine(lines, bt.lyricTime(3.1))); assertEquals(1, activeLine(lines, bt.lyricTime(3.21)))
        // Tapping a line in a clip makes it active at once and it stays in step.
        val clip = LyricTiming(nudgeMs = 250, latencyMs = 160).aligned(3.0, 12.0)
        assertEquals(1, activeLine(lines, clip.lyricTime(12.0))); assertEquals(2, activeLine(lines, clip.lyricTime(14.0)))
        assertEquals(1, activeLine(lines, bt.lyricTime(bt.seekFor(3.0))))
    }

    @Test fun `cleans youtube titles`() {
        for ((raw, want) in mapOf(
            "Artist - Song [Official 4K Video]" to "Artist - Song", "Artist - Song (Lyrics)" to "Artist - Song",
            "Artist - Song (Official Music Video) [HD]" to "Artist - Song", "Artist - Song Official Video" to "Artist - Song",
            "Artist - Song (feat. Other)" to "Artist - Song (feat. Other)", "Artist - Song | Official Audio" to "Artist - Song",
            "Artist - Song (2011 Remaster)" to "Artist - Song", "Artist - Song (Live at Home)" to "Artist - Song (Live at Home)",
            "Video Killed the Radio Star" to "Video Killed the Radio Star", "Lyrics to Go" to "Lyrics to Go",
        )) assertEquals(want, cleanTitle(raw))
        assertEquals(SongName("Some Band", "Song"), splitArtistTitle("Song (Official Audio)", "SomeBandVEVO"))
        assertEquals(SongName("Some Band", "Song"), splitArtistTitle("Song", "Some Band - Topic"))
        assertEquals(SongName("A", "B"), splitArtistTitle("A – “B” (Visualizer)"))
    }

    @Test fun `reads video ids`() {
        for (u in listOf("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=30", "youtu.be/dQw4w9WgXcQ?si=x", "https://music.youtube.com/watch?list=a&v=dQw4w9WgXcQ", "https://m.youtube.com/shorts/dQw4w9WgXcQ", "dQw4w9WgXcQ"))
            assertEquals("dQw4w9WgXcQ", parseVideoId(u))
        for (u in listOf("https://evil.com/watch?v=dQw4w9WgXcQ", "hello", "https://youtube.com/@channel", "")) assertNull(parseVideoId(u))
    }

    @Test fun `ranks the studio version first`() {
        val live = VideoCandidate("a", "Band - Song (Live)", "Band", 200); val hour = VideoCandidate("b", "Band - Song 1 hour", "x", 3600)
        val topic = VideoCandidate("c", "Song", "Band - Topic", 201); val video = VideoCandidate("d", "Band - Song (Official Video)", "BandVEVO", 260)
        assertEquals(listOf("c", "d"), rankCandidates(listOf(live, hour, topic, video), SongName("Band", "Song"), 200.0).take(2).map { it.videoId }.sorted())
    }

    @Test fun `natural order, shuffle and m3u`() {
        assertEquals(listOf("1 a", "02 b", "10 c"), listOf("10 c", "02 b", "1 a").sortedWith(NATURAL))
        val s = shuffleAround((1..20).toList(), 4)
        assertEquals(5, s[0]); assertEquals((1..20).toSet(), s.toSet()); assertEquals(20, s.size)
        val t = Track("1", TrackKind.LOCAL, "T", "A", duration = 61.4, fileName = "Dir/01 T.flac")
        assertEquals("#EXTM3U\n#PLAYLIST:P\n#EXTINF:61,A - T\nDir/01 T.flac\n", toM3u8(Playlist("p", "P", listOf("1", "gone"), 0)) { id -> t.takeIf { id == "1" } })
        assertEquals("FLAC 24/44.1", quality(t.copy(codec = "FLAC", lossless = true, sampleRate = 44100, bitDepth = 24)))
        assertEquals("1:00:01", formatTime(3601.2))
    }

    @Test fun `accent is always readable`() {
        for (r in 0..255 step 15) for (g in 0..255 step 15) for (b in 0..255 step 15) {
            val rgb = (r shl 16) or (g shl 8) or b
            fun mix(a: Int, c: Int) = listOf(16, 8, 0).sumOf { k -> ((a shr k and 255) * 0.55 + (c shr k and 255) * 0.45).toInt() shl k }
            // The line being sung, the lines around it and the small grey text, on a background from the same cover.
            val dark = ArtColor.backdrop(rgb, false); val page = ArtColor.backdrop(rgb, true)
            assertTrue(ArtColor.contrast(mix(0xF3F2EF, ArtColor.clamp(rgb)), dark) >= 7 && ArtColor.contrast(0xABAAB2, dark) >= 4.5 && ArtColor.contrast(0x7F7E89, dark) >= 3, "%06x".format(rgb))
            assertTrue(ArtColor.contrast(mix(0x17161A, ArtColor.onLight(ArtColor.clamp(rgb))), page) >= 6 && ArtColor.contrast(0x4C4A52, page) >= 4.5 && ArtColor.contrast(0x6A6871, page) >= 4, "%06x".format(rgb))
        }
        for (rgb in listOf(0x000000, 0xFFFFFF, 0x0000FF, 0xFF0000, 0x102030, 0x00FF00, 0x7F7F7F)) assertTrue(ArtColor.contrast(ArtColor.clamp(rgb), ArtColor.BASE) >= 7, "%06x".format(rgb))
        val sleeve = IntArray(1000) { if (it < 80) 0xFFD03010.toInt() else 0xFF101010.toInt() }
        assertEquals(ArtColor.toHsl(0xD03010)[0], ArtColor.toHsl(ArtColor.extract(sleeve)!!)[0], 3.0)
        assertNull(ArtColor.extract(IntArray(10)))
    }

    @Test fun `tombstones and atomic jobs`() {
        val link = SyncLink("v", "r", "c", "t", "a", "track", addedAt = 1, checkedAt = 1)
        assertNull(link.applying(Lookup.Failed(0, "offline"), 2).tombstone)
        assertNull(link.applying(Lookup.Failed(503, "busy"), 2).tombstone)
        val dead = link.applying(Lookup.Failed(404, "Video removed"), 2)
        assertEquals("track", dead.matchedTrackId); assertEquals(2, dead.applying(Lookup.Failed(404, "x"), 9).tombstone!!.at)
        assertNull(dead.applying(Lookup.Found("r", "c"), 3).tombstone)
        var j = SyncJob("1", "a.flac", 100)
        val seen = mutableListOf<String>()
        while (j.stage != JobStage.COMMITTED) { assertEquals("a.flac.part", j.path); seen += j.stage.name; j = j.step(60) }
        assertEquals(listOf("QUEUED", "WRITING", "WRITING", "VERIFYING"), seen); assertEquals("a.flac", j.path)
        assertEquals(JobStage.FAILED, SyncJob("1", "a", 1, 1, JobStage.VERIFYING).step(1, corrupt = true).stage)
    }

    @Test fun `a search finds who and what was typed`() {
        fun a(name: String, note: String = "", id: String = name) = Artist(id, name, note)
        assertTrue(sameName("me suicide sheep", "MrSuicideSheep")); assertTrue(sameName("jamsy", "Jamesy")); assertTrue(!sameName("jamesy", "Jesse James")); assertTrue(!sameName("adele", "")); assertTrue(!sameName("sza", "sia"))
        assertEquals(2.38e6, a("x", "2.38M monthly audience").audience, 1.0); assertEquals(446.0, a("x", "446 subscribers").audience)
        // Namesakes by audience; a loosely related artist only when YouTube puts it first; a channel only when it is new.
        val music = listOf(a("Casual", "224 subscribers", "small"), a("Casual", "4.2M subscribers", "big"), a("Other", "9M subscribers"))
        assertEquals(listOf("big", "small", "radio"), pickArtists("casual", music, listOf(a("Casual", "1 subscriber", "copy"), a("Casual Radio", "5K subscribers", "radio"), a("Casual Tiny", "5 subscribers", "tiny"))).map { it.id })
        assertEquals(listOf("Singer"), pickArtists("some song", listOf(a("Singer"), a("Producer")), emptyList()).map { it.name })
        assertEquals(listOf("Singer", "Producer"), pickArtists("song producer singer", listOf(a("Singer"), a("Producer")), emptyList()).map { it.name })
        fun v(title: String, by: String, s: Int = 200) = VideoCandidate("$title|$by", title, by, s)
        assertEquals("Band", searchedArtist("band", listOf(a("Band")), listOf(v("Tune", "Band")))?.name); assertNull(searchedArtist("band tune", listOf(a("Band")), listOf(v("Tune", "Band"))))
        // "Hello" by a star, not by whoever is called Hello.
        assertNull(searchedArtist("hello", listOf(a("Hello", "20 subscribers")), listOf(v("Hello", "Star"))))

        fun apple(title: String, artist: String, s: Double = 200.0) = Track("r$title", TrackKind.REMOTE, title, artist, duration = s, previewUrl = "clip")
        // Apple lends its clip instead of listing a song twice, and what it guesses is left out.
        val songs = mergeSongs("band tune", listOf(v("Other", "Band").asSong(), v("Tune", "Band & Guest").asSong()), listOf(apple("Wrong", "Nobody"), apple("Tune", "Band", 203.0), apple("Tune Two", "Band")))
        assertEquals(listOf("Tune", "Tune Two", "Other"), songs.map { it.title }); assertEquals(listOf("clip", "clip", null), songs.map { it.previewUrl })
        assertNull(mergeSongs("tune", listOf(v("Tune (Live)", "Band").asSong()), listOf(apple("Tune", "Band")))[0].previewUrl)
        val videos = onlyVideos(listOf(v("Band - Tune (Official Video)", "Uploads").asUpload("Uploads"), v("New Kid - First Try", "Uploads").asUpload("Uploads")), songs)
        fun Track.both() = "$artist|$title"
        assertEquals("New Kid|First Try", videos.single().both()); assertEquals("Band|Tune", v("Tune - Band", "Band").asUpload("Band").both())
        assertEquals(listOf("Band|Tune", "Band|Tune", "Label|Tune - Film"), listOf("Band - Tune", "Tune - Band", "Tune - Film").map { v(it, "Label").asVideo(listOf(a("Band"))).both() })
        assertTrue(Found(emptyList(), songs, emptyList()).fits("bands tune")); assertTrue(!Found(emptyList(), songs, emptyList()).fits("asdkjh")); assertTrue(Found(emptyList(), songs, emptyList()).fits("सुशान्त"))
        assertTrue(names("Beyonce - Halo lyrics", apple("Halo", "Beyoncé"))); assertTrue(!names("jamesy", apple("ALL GOLD", "Trinidad James"))); assertTrue(!names("", songs[0]))
    }

    @Test fun `reads artist pages and channels`() {
        fun runs(s: String) = """{"runs":[{"text":"$s"}]}"""
        fun flex(s: String) = """{"musicResponsiveListItemFlexColumnRenderer":{"text":${runs(s)}}}"""
        val art = """{"x":{"thumbnail":{"thumbnails":[{"url":"https://x/a=w60-h60-l90-rj"},{"url":"https://x/a=w120-h120-l90-rj"}]}}}"""
        fun go(id: String) = """"navigationEndpoint":{"browseEndpoint":{"browseId":"$id"}}"""
        val people = """[{"musicResponsiveListItemRenderer":{${go("UC1")},"thumbnail":$art,"flexColumns":[${flex("Band")},${flex("Artist • 2M monthly audience")}]}},{"musicResponsiveListItemRenderer":{${go("MPRE1")},"flexColumns":[${flex("An album")}]}}]"""
        assertEquals(listOf(Artist("UC1", "Band", "2M monthly audience", "https://x/a=w400-h400-l90-rj")), YouTubeArtists.parseArtists(people))
        val song = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"v1"},"thumbnail":$art,"flexColumns":[${flex("Song")},${flex("Band")},${flex("12M plays")},${flex("Album")}],"fixedColumns":[{"musicResponsiveListItemFixedColumnRenderer":{"text":${runs("2:44")}}}]}}"""
        val page = YouTubeArtists.parsePage("""{"header":{"h":{"title":${runs("Band")},"subscriptionButton":{"subscribeButtonRenderer":{"channelId":"UCown","subscriberCountText":${runs("93K")}}}}},
          "contents":[{"musicShelfRenderer":{"contents":[$song],"bottomEndpoint":{"browseEndpoint":{"browseId":"VLall"}}}},{"musicTwoRowItemRenderer":{"title":${runs("Alike")},"subtitle":${runs("1M monthly audience")},${go("UC2")},"thumbnailRenderer":$art}},{"musicTwoRowItemRenderer":{"title":${runs("Album")},${go("MPRE2")}}}]}""", "UC1")
        assertEquals("Band|93K subscribers|UCown|VLall", listOf(page.artist.name, page.artist.note, page.channel, page.list).joinToString("|")); assertEquals(listOf("Alike"), page.similar.map { it.name })
        assertEquals(VideoCandidate("v1", "Song", "Band", 164, "https://x/a=w400-h400-l90-rj", "Album"), page.songs.single())
        assertEquals(listOf(Artist("UC3", "KEXP", "4M subscribers")), YouTubeArtists.parseChannels("""{"channelRenderer":{"channelId":"UC3","title":{"simpleText":"KEXP"},"subscriberCountText":{"simpleText":"@kexp"},"videoCountText":{"simpleText":"4M subscribers"}}}"""))
        assertEquals("next", YouTubeArtists.parseMore("""{"a":{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next"}}}},"panels":[{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"wrong"}}}}]}"""))
        assertTrue("\"query\":\"a \\\"b\\\"\"" in YouTubeArtists.allRequest("a \"b\""))
    }

    @Test fun `audius keeps only songs anyone may hear`() {
        val body = """{"data":[{"id":"D7KyD","title":" Song ","duration":180,"is_downloadable":true,"is_download_gated":false,"is_streamable":true,"permalink":"/dj/song","user":{"name":"DJ"},"artwork":{"480x480":"https://x/480.jpg"},"access":{"stream":true,"download":true}},
          {"id":"b","title":"Paid","is_stream_gated":true},{"id":"c","title":"Gated file","is_downloadable":true,"is_download_gated":true},{"id":"d","title":"Hidden","is_unlisted":true},{"id":"e","title":"No access","access":{"stream":false}}]}"""
        val t = Audius.parse(body)
        assertEquals(listOf("Song", "Gated file"), t.map { it.title }); assertEquals(listOf(true, false), t.map { it.downloadable })
        assertEquals("https://api.audius.co/v1/tracks/D7KyD/stream", t[0].streamUrl); assertTrue(t[0].isFull)
    }

    @Test fun `internet archive gives only songs that may be kept`() {
        fun item(licence: String, extra: String = "") = """{"metadata":{"identifier":"label-01","title":"Album","creator":["Band","Label"],"date":"2009-03-01","licenseurl":"$licence"$extra},"files":[
          {"name":"02 Second #2.mp3","source":"original","format":"VBR MP3","length":"3:05","title":"Second","track":"2/2"},
          {"name":"01_first.flac","source":"original","format":"Flac","length":"61.5","title":"First"},
          {"name":"01_first_64kb.mp3","source":"derivative","original":"01_first.flac","format":"64Kbps MP3","length":"61.5"},
          {"name":"01_first.mp3","source":"derivative","original":"01_first.flac","format":"VBR MP3","length":"61.5","title":"First","artist":"Guest","track":"1"},
          {"name":"secret.mp3","format":"VBR MP3","length":"10","private":"true"},{"name":"broken.mp3","format":"VBR MP3"},{"name":"cover.jpg","format":"JPEG"}]}"""
        val cc = "http://creativecommons.org/licenses/by-nc-nd/3.0/"
        val t = Archive.parseItem(item(cc))
        assertEquals(listOf("First", "Second"), t.map { it.title }); assertEquals(listOf("Guest", "Band"), t.map { it.artist }); assertEquals(listOf(61.5, 185.0), t.map { it.duration })
        assertEquals("https://archive.org/download/label-01/02%20Second%20%232.mp3", t[1].streamUrl); assertEquals(2009, t[0].year)
        assertTrue(t.all { it.downloadable && it.isFull }); assertEquals(2, t.map { it.id }.toSet().size)
        for (body in listOf(item("https://example.com/all-rights-reserved"), item("https://evil.com/?creativecommons.org/licenses/by/3.0/"), item(cc, ""","access-restricted-item":"true""""), "[]", "{}")) assertEquals(emptyList(), Archive.parseItem(body))
        assertTrue(Archive.query("a OR b) \"", null).endsWith("""AND "a" AND "OR" AND "b"""")); assertTrue(Archive.query(null, "hip hop").endsWith("""AND subject:"hip hop""""))
        fun title(t: String) = Archive.parseItem("""{"metadata":{"identifier":"i","creator":"Band","licenseurl":"$cc"},"files":[{"name":"a.mp3","length":"9","title":"$t"},{"name":"show.mp3","length":"7200"}]}""").single().title
        for ((raw, want) in listOf("01 - Band - Song" to "Song", "1-19 - Song" to "Song", "1.01 - Song" to "Song", "01.Song" to "Song", "01 Song" to "Song", "24 Hours" to "24 Hours", "1999" to "1999", "7" to "7")) assertEquals(want, title(raw))
        assertEquals(listOf("x", "y"), Archive.parseSearch("""{"response":{"docs":[{"identifier":"x"},{"identifier":"y"}]}}"""))
        assertEquals("Second", Archive.mix(listOf(t), "second")[0].title); assertEquals(1, Archive.mix(listOf(t), null, each = 1).size)
    }

    @Test fun `service responses`() {
        val it = ITunes.parse("""{"results":[{"trackId":5,"trackName":"T","artistName":"A","collectionName":"C","trackTimeMillis":200000,"artworkUrl100":"https://is1-ssl.mzstatic.com/image/x/source/100x100bb.jpg","previewUrl":"https://p/a.m4a","releaseDate":"2001-02-03T00:00:00Z"},{"trackId":6,"trackName":"no preview"}]}""")
        assertEquals("https://is1-ssl.mzstatic.com/image/x/source/600x600bb.jpg", it.single().coverUrl); assertEquals(200.0, it.single().duration)
        val l = LrcLib.parseSearch("""[{"duration":100,"plainLyrics":"p","syncedLyrics":null},{"duration":240,"syncedLyrics":"[00:01.00]far"},{"duration":201,"syncedLyrics":"[00:01.00]near"}]""", 200.0)
        assertEquals("near", l!!.lines[0].text)
        val html = """<script>var ytInitialData = {"a":{"x":"}\"{"},"c":[{"videoRenderer":{"videoId":"aaaaaaaaaaa","title":{"runs":[{"text":"One "},{"text":"Two"}]},"ownerText":{"runs":[{"text":"Chan"}]},"lengthText":{"simpleText":"3:21"}}},
          {"videoRenderer":{"videoId":"liveliveliv","title":{"simpleText":"Live"}}},{"adSlotRenderer":{"videoRenderer":{"videoId":"adadadadada","title":{"simpleText":"Ad"},"lengthText":{"simpleText":"0:10"}}}},
          {"lockupViewModel":{"contentId":"bbbbbbbbbbb","contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentImage":{"thumbnailViewModel":{"overlays":[{"badge":{"text":"1:02:03"}}]}},"metadata":{"lockupMetadataViewModel":{"title":{"content":"New"},"metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Chan2"}}]}]}}}}}}]};</script>"""
        assertEquals(listOf(VideoCandidate("aaaaaaaaaaa", "One Two", "Chan", 201), VideoCandidate("bbbbbbbbbbb", "New", "Chan2", 3723)), YouTube.parseSearchPage(html))
        assertEquals(emptyList(), YouTube.parseSearchPage("<html>consent</html>"))
    }

    private fun file(title: String, artist: String = "Unknown artist", duration: Double = 200.0) = Track("x", TrackKind.LOCAL, title, artist, duration = duration)

    @Test fun `reads song names out of messy files`() {
        for ((track, want) in listOf(
            file("Band_-_Song_(Official_Video)") to SongName("Band", "Song"),
            file("y2mate.com - Band - Song (320 kbps)") to SongName("Band", "Song"),
            file("Song (Lyrics)", "BandVEVO") to SongName("Band", "Song"),
            file("Band - Song [Official Audio] [dQw4w9WgXcQ]") to SongName("Band", "Song"),
            file("Song - Live", "Band") to SongName("Band", "Song - Live"),
            file("Band - Song", "Band") to SongName("Band", "Song"),
            file("1999", "Prince") to SongName("Prince", "1999"),
            file("Music", "Madonna") to SongName("Madonna", "Music"),
        )) assertEquals(want, coverName(track), track.title)
        for (t in listOf(file("AUD-20240101-WA0003"), file("Track 03", "Prince"), file("Recording 12"), file("***"))) assertNull(coverName(t), t.title)
        assertEquals("dQw4w9WgXcQ", videoIdInName("Band - Song [dQw4w9WgXcQ].mp3"))
        for (n in listOf("Song [Performance].mp3", "Song.mp3", "Song (dQw4w9WgXcQ) x.mp3", null)) assertNull(videoIdInName(n))
    }

    @Test fun `takes a cover only from the same song`() {
        fun v(title: String, channel: String, duration: Int = 200) = VideoCandidate("$title/$channel", title, channel, duration)
        fun pick(want: SongName, vararg c: VideoCandidate, duration: Double = 200.0) = pickCover(c.toList(), want, duration)?.title
        val want = SongName("Band", "Song")
        assertEquals("Band - Song (Official Video)", pick(want, v("Band - Other Tune", "Band"), v("Band - Song (Official Video)", "BandVEVO", 235)))
        assertEquals("Song", pick(want, v("Band - Song (Official Video)", "Uploads", 235), v("Song", "Band - Topic")))
        // Right words, wrong recording or wrong person.
        assertNull(pick(want, v("Band - Song (Karaoke)", "Sing"), v("Band - Song (Live)", "Band"), v("Song", "Somebody Else"), v("Band - Song 1 hour", "Loops", 3600), v("Band interview", "Band")))
        // Named the other way round, a guest, an accent, an apostrophe, a script without spaces.
        assertEquals("Band - Song", pick(SongName("Song", "Band"), v("Band - Song", "x")))
        assertEquals("Band ft. Guest - Song", pick(SongName("Band, Guest", "Song (feat. Guest)"), v("Band ft. Guest - Song", "x")))
        assertEquals("Beyoncé - Don’t Stop", pick(SongName("Beyonce", "Dont Stop"), v("Beyoncé - Don’t Stop", "x")))
        assertEquals("歌手「夜に駆ける」MV", pick(SongName("歌手", "夜に駆ける"), v("歌手「夜に駆ける」MV", "x")))
        // Without an artist the length has to agree.
        assertNull(pick(SongName("", "Song"), v("Someone - Song", "x", 220))); assertEquals("Someone - Song", pick(SongName("", "Song"), v("Someone - Song", "x", 203)))
    }

    @Test fun `reads songs and album art from youtube music`() {
        fun item(title: String, facts: String) = """{"musicResponsiveListItemRenderer":{"playlistItemData":{"videoId":"$title"},"thumbnail":{"musicThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"https://x/a=w60-h60-l90-rj"},{"url":"https://x/a=w120-h120-l90-rj"}]}}},
          "flexColumns":[{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[{"text":"$title"}]}}},{"musicResponsiveListItemFlexColumnRenderer":{"text":{"runs":[$facts]}}}]}}"""
        val body = """{"contents":[${item("Song", """{"text":"Band"},{"text":" & "},{"text":"Guest"},{"text":" • "},{"text":"Album"},{"text":" • "},{"text":"3:21"}""")},${item("Artist page", """{"text":"Artist"}""")}]}"""
        assertEquals(listOf(VideoCandidate("Song", "Song", "Band & Guest", 201, "https://x/a=w600-h600-l90-rj", "Album")), YouTubeMusic.parse(body))
        assertEquals("Song", pickCover(YouTubeMusic.parse(body), SongName("Band", "Song"), 200.0)?.title)
        // The file's own album beats a single that ranks higher.
        val single = VideoCandidate("s", "Song", "Band", 200, "s", "Song"); val album = VideoCandidate("a", "Song", "Band", 203, "a", "Big Album (Deluxe)")
        assertEquals("a", pickCover(listOf(single, album), SongName("Band", "Song"), 200.0, "Big Album")?.videoId); assertEquals("s", pickCover(listOf(single, album), SongName("Band", "Song"), 200.0)?.videoId)
        val linked = body.replace(""""playlistItemData":{"videoId":"Song"}""", """"overlay":{"playNavigationEndpoint":{"watchEndpoint":{"videoId":"Song"}}}""")
        assertEquals("Song", YouTubeMusic.parse(linked).single().videoId)
        assertTrue("\"query\":\"a \\\"b\\\"\"" in YouTubeMusic.request("a \"b\""))
    }

    @Test fun `finds the song in a file named after a video`() {
        fun rip(artist: String, title: String, name: String, seconds: Double) = file(title, artist, seconds).copy(fileName = "$name.mp3")
        val stem = "Mere Mehboob Mere Sanam - 4K HDR Video  Udit Narayan, Alka Yagnik  Shahrukh Khan, Juhi Chawla"
        val swapped = rip("Mere Mehboob Mere Sanam", "4K HDR Video  Udit Narayan, Alka Yagnik  Shahrukh Khan, Juhi Chawla", stem, 327.0)
        val film = VideoCandidate("film", "Mere Mehboob Mere Sanam", "Udit Narayan, Alka Yagnik", 420, "art", "Meri Kalam Se"); val cover = VideoCandidate("cover", "Mere mehboob mere sanam", "Zeeshans", 217, "art")
        assertEquals("film", pickByName(listOf(cover, film), swapped)?.videoId)
        assertEquals("film", pickByName(listOf(film), swapped.copy(artist = "Unknown artist", title = "Mere Mehboob Mere Sanam 4K HDR Video Udit Narayan Alka Yagnik", fileName = null))?.videoId)
        assertNull(pickByName(listOf(cover), swapped))
        assertTrue(coverQueries(swapped).none { "4K" in it }, coverQueries(swapped).toString())
        // Only the film and its actors are named.
        val dilSe = VideoCandidate("dilse", "Chaiyya Chaiyya", "Sukhwinder Singh & Sapna Awasthi", 407, "art", "Dil Se (Original Motion Picture Soundtrack)")
        val chaiyya = rip("Unknown artist", "Chaiyya Chaiyya Dil Se.. Shah Rukh Khan Malaika Arora Khan", "Chaiyya Chaiyya Dil Se.. Shah Rukh Khan Malaika Arora Khan", 381.0)
        assertEquals("dilse", pickByName(listOf(dilSe), chaiyya)?.videoId); assertNull(pickByName(listOf(dilSe.copy(album = "Best of")), chaiyya))
        assertEquals("Sukhwinder Singh & Sapna Awasthi", rightNames(chaiyya, dilSe)?.artist)
        // Long searches are answered unreliably.
        assertTrue("Harrdy Sandhu Bijlee Bijlee" in coverQueries(rip("Harrdy Sandhu", "Bijlee Bijlee ft Palak Tiwari Jaani B Praak", "Harrdy Sandhu - Bijlee Bijlee ft Palak Tiwari Jaani B Praak", 170.0)))
        // Another song by the same singer whose title is only part of the name.
        assertNull(pickByName(listOf(VideoCandidate("x", "Shape", "Ed Sheeran", 230, "art"), VideoCandidate("y", "Ed Sheeran", "Ed Sheeran", 234, "art")), rip("Ed Sheeran", "Shape of You", "Ed Sheeran - Shape of You", 234.0)))
        assertEquals(emptyList(), coverQueries(rip("Unknown artist", "AUD-20240101-WA0003", "AUD-20240101-WA0003", 60.0)))
        val upload = VideoCandidate("up", "Mere Mehboob Mere Sanam - 4K HDR Video | Udit Narayan, Alka Yagnik | Shahrukh Khan, Juhi Chawla", "x", 327)
        assertEquals("up", pickUpload(listOf(film, upload), swapped)?.videoId); assertNull(pickUpload(listOf(upload.copy(duration = 340)), swapped))
    }

    @Test fun `puts swapped names right`() {
        fun song(title: String, artist: String) = VideoCandidate("v", title, artist, 180, "art")
        val mai = song("Banjaara Mai Tera", "Banjaare & Roni")
        assertEquals(SongName("Banjaare", "Banjaara Mai Tera"), rightNames(file("Banjaare (Official Video)", "Banjaara Mai Tera", 178.0), mai))
        assertEquals("Mere Mehboob Mere Sanam", rightNames(file("4K HDR Video Udit Narayan, Alka Yagnik", "Mere Mehboob Mere Sanam", 327.0), song("Mere Mehboob Mere Sanam", "Udit Narayan, Alka Yagnik"))?.title)
        assertEquals(SongName("Swaroop Raj Acharya", "Bal Garera"), rightNames(file("Bal Garera by Swaroop Raj Acharya", "Unknown artist", 396.0), song("Bal Garera", "Swaroop Raj Acharya")))
        assertEquals(SongName("sombr", "back to friends"), rightNames(file("back to friends (official audio)", "sombr", 200.0), song("back to friends", "sombr")))
        // The file never says who sings it, or names the film or the uploader.
        assertEquals(SongName("Banjaare & Roni", "Banjaara Mai Tera"), rightNames(file("Banjaara Mai Tera", "Unknown artist", 178.0), mai))
        assertEquals("Vishal Mishra", rightNames(file("Kaise Hua", "T Series", 230.0), song("Kaise Hua", "Vishal Mishra"))?.artist)
        assertEquals(SongName("Sachet-Parampara", "Bekhayali"), rightNames(file("Bekhayali Full Song Kabir Singh Sachet Parampara", "Unknown artist", 371.0), song("Bekhayali (Arijit Singh Version) [From \"Kabir Singh\"]", "Arijit Singh & Sachet-Parampara")))
        // Fine as they are.
        assertNull(rightNames(file("Back In Black", "AC DC", 255.0), song("Back In Black", "AC/DC")))
        assertEquals(SongName("Vishal Mishra", "Kaise Hua (Live)"), rightNames(file("Kaise Hua (Live)", "T Series", 230.0), song("Kaise Hua", "Vishal Mishra")))
        assertEquals("Tujhe Sochta Hoon", rightNames(file("Music Video Jannat 2", "KK Tujhe Sochta Hoon", 303.0), song("Tujhe Sochta Hoon", "Pritam, KK"))?.title)
        // Not on YouTube Music, but its singer is.
        val others = listOf(song("Timi Nai Hau", "Nabin K. Bhattarai"), song("Something", "Nepali"))
        assertEquals(SongName("Nabin K. Bhattarai", "Timi Hau Lakhau Ko Dhadkan"), namesFromFile(file("Timi Hau Lakhau Ko Dhadkan Nabin K Bhattarai Superhit Nepali", "Unknown artist", 210.0), others))
        assertEquals(SongName("Nabin K. Bhattarai", "Ali Ali"), namesFromFile(file("Nabin K Bhattarai Ali Ali (Official Music Video)", "Unknown artist", 210.0), others))
        assertEquals(SongName("Nabin K. Bhattarai", "Ali Ali"), namesFromFile(file("Nabin K Bhattarai (Official Video)", "Ali Ali", 210.0), others))
        assertNull(namesFromFile(file("Ali Ali", "Nabin K Bhattarai", 210.0), others)); assertNull(namesFromFile(file("basantaa", "Unknown artist", 210.0), others))
        assertNull(rightNames(file("Banjaara Mai Tera", "Banjaare", 178.0), mai))
        assertNull(rightNames(file("Baby", "Baby", 178.0), song("Baby", "Baby")))
    }

    @Test fun `reads timed lyrics from youtube music`() {
        fun line(text: String, from: Int, to: Int) = """{"lyricLine":"$text","cueRange":{"startTimeMilliseconds":"$from","endTimeMilliseconds":"$to"}}"""
        fun page(vararg lines: String) = """{"contents":{"x":[{"timedLyricsData":[${lines.joinToString(",")}]}]}}"""
        val l = YouTubeMusic.parseLyrics(page(line("♪", 0, 1500), line("One", 1500, 4000), line("Two", 4000, 6000), line("Three", 20000, 22000)), 23.0)!!
        assertTrue(l.synced); assertEquals(23.0, l.duration)
        assertEquals(listOf(0.0 to "", 1.5 to "One", 4.0 to "Two", 6.0 to "", 20.0 to "Three"), l.lines.map { it.time to it.text })
        // Words without times, in either shape, are never passed off as synced.
        val bare = YouTubeMusic.parseLyrics(page("""{"lyricLine":"One"}""", """{"lyricLine":"Two"}"""), 23.0)!!
        assertEquals(false, bare.synced); assertEquals(listOf("One", "Two"), bare.lines.map { it.text })
        assertEquals(false, YouTubeMusic.parseLyrics("""{"a":{"musicDescriptionShelfRenderer":{"description":{"runs":[{"text":"One\nTwo"}]}}}}""", 23.0)!!.synced)
        assertNull(YouTubeMusic.parseLyrics("""{"contents":{"messageRenderer":{}}}""", 23.0))
        assertEquals("MPLYt_1", YouTubeMusic.parseLyricsPage("""{"tabs":[{"browseEndpoint":{"browseId":"MPTR"}},{"endpoint":{"browseEndpoint":{"browseId":"MPLYt_1"}}}]}""")); assertNull(YouTubeMusic.parseLyricsPage("{}"))
    }

    @Test fun `saved lyrics keep their origin and length`() {
        val l = Lyrics(true, listOf(LyricLine(1.5, "One"), LyricLine(61.25, "")), "YouTube Music", 200.0)
        assertEquals(l, parseSavedLrc(l.toLrc()))
        val words = l.copy(synced = false, lines = listOf(LyricLine(0.0, "One"), LyricLine(0.0, "Two")))
        assertEquals(words, parseSavedLrc(words.toLrc()))
        assertEquals(SAVED, parseSavedLrc("[00:01.00]x")!!.source)
    }

    @Test fun `lines lyrics up with a file of another length`() {
        val l = Lyrics(true, listOf(LyricLine(30.0, "One")), "x", 200.0)
        assertTrue(l.needsLiningUp(230.0)); assertEquals(false, l.needsLiningUp(201.5)); assertEquals(false, l.copy(duration = null).needsLiningUp(230.0)); assertEquals(false, l.needsLiningUp(0.0))
        // A 25 second intro, heard through headphones that lag.
        val t = LyricTiming(latencyMs = 200); val nudged = t.copy(nudgeMs = t.nudgeFor(30.0, 55.0))
        assertEquals(0, activeLine(l.lines, nudged.lyricTime(55.0))); assertEquals(-1, activeLine(l.lines, nudged.lyricTime(54.9)))
        assertEquals(55.0, nudged.seekFor(30.0), 0.02)
    }

    @Test fun `prefers the cut of a song that is as long as the file`() {
        fun v(id: String, title: String, artist: String, d: Int) = VideoCandidate(id, title, artist, d)
        val song = v("album", "Song", "Band & Guest", 420)
        val found = listOf(song, v("film", "Song (From \"Film\")", "Guest", 326), v("other", "Song", "Else", 327), v("live", "Song (Live)", "Band", 327), v("tune", "Tune", "Band", 327), v("video", "Band - Song (Official Music Video)", "Band", 440))
        assertEquals(listOf("film", "album", "video"), cutsOf(song, found, 327.0).map { it.videoId }); assertEquals("video", cutsOf(song, found, 440.0)[0].videoId)
    }

    @Test fun `writes punjabi and urdu lyrics in hindi letters`() {
        for ((from, to) in listOf(
            "ਦੱਸ ਪੁੱਤ ਤੇਰਾ head down ਕਾਸਤੋ" to "दस्स पुत्त तेरा head down कासतो", "ਤੂੰ ਵੀ ਮੈਨੂੰ, ਰੱਖ" to "तूं वी मैनूं, रक्ख", "ਉਂਗਲ਼ਾਂ ਜ਼ੇਹਰ ਸ਼ਾਮ" to "उंगलां ज़ेहर शाम",
            "ગોતી લો તમે" to "गोती लो तमे",
            "قسمت میں میری چین سے جینا لکھ دے" to "क़िस्मत में मेरी चैन से जीना लिख दे", "عشقِ من، کیا؟" to "इश्क़-ए मन, क्या?", "ایسے کیسے، میری جاناں؟" to "ऐसे कैसे, मेरी जानां?",
            "آواز ٹھنڈی، ٹوٹے گا" to "आवाज़ ठंडी, टूटेगा", "میں نے دل میں رکھا" to "मैंने दिल में रखा",
            "جادو کیا؟" to "जादू किया?", "تیرے پیار 'چ" to "तेरे प्यार 'च",
        )) assertEquals(java.text.Normalizer.normalize(to, java.text.Normalizer.Form.NFC), java.text.Normalizer.normalize(toDevanagari(from), java.text.Normalizer.Form.NFC))
        fun l(t: String) = Lyrics(true, listOf(LyricLine(1.0, t)), "x", 9.0)
        // Only the letters change. Arabic songs, Nepali, English and Korean stay as they are.
        assertEquals(1.0, l("میں ہے").readable().lines[0].time)
        for (t in listOf("حبيبي يا نور العين", "ए, चन्द्रमा, मेरी", "Nice to meet you", "사랑해")) assertEquals(t, l(t).readable().lines[0].text)
    }

    @Test fun `prefers lyrics in known letters among those that fit`() {
        val body = """[{"duration":200,"syncedLyrics":"[00:01.00]میں ہے"},{"duration":201,"syncedLyrics":"[00:01.00]Main hai"},{"duration":240,"syncedLyrics":"[00:01.00]far"}]"""
        assertEquals("Main hai", LrcLib.parseSearch(body, 200.0)!!.lines[0].text)
    }
}
