package app.lucy

import app.lucy.data.ForYouLoader
import app.lucy.data.HttpException
import kotlinx.coroutines.runBlocking
import java.util.Collections
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class ForYouLoaderTest {
    private fun video(id: String, title: String) =
        """{"id":"$id","snippet":{"title":"$title","channelTitle":"x","categoryId":"10"},"contentDetails":{"duration":"PT3M"},"status":{"privacyStatus":"public"}}"""

    private fun answer(url: String): String = when {
        "myRating=like" in url && "pageToken" !in url -> """{"nextPageToken":"p2","items":[${video("like0000001", "Band - Liked")}]}"""
        "myRating=like" in url -> """{"items":[${video("like0000002", "Band - Older")}]}"""
        "/subscriptions" in url -> """{"items":[{"snippet":{"resourceId":{"channelId":"UC1"}}},{"snippet":{"resourceId":{"channelId":"UC2"}}}]}"""
        "/channels" in url -> """{"items":[{"contentDetails":{"relatedPlaylists":{"uploads":"UU1"}}},{"contentDetails":{"relatedPlaylists":{"uploads":"UU2"}}}]}"""
        "playlistId=UU1" in url -> """{"items":[{"contentDetails":{"videoId":"old","videoPublishedAt":"2026-01-01T00:00:00Z"}},{"contentDetails":{"videoId":"new","videoPublishedAt":"2026-12-01T00:00:00Z"}}]}"""
        "playlistId=UU2" in url -> throw HttpException(404)
        "&id=new,old" in url -> """{"items":[${video("old", "C - Old")},${video("new", "C - New")}]}"""
        "/search/artist" in url -> """{"data":[{"id":1,"name":"Someone Else"},{"id":2,"name":"Band"}]}"""
        "/artist/2/radio" in url -> """{"data":[{"id":7,"title":"Liked","artist":{"name":"Band"}},{"id":8,"title":"Fresh","artist":{"name":"Neighbour"}}]}"""
        else -> error("Unexpected $url")
    }

    @Test fun `builds the three shelves and keeps the token away from Deezer`() = runBlocking {
        val calls = Collections.synchronizedList(ArrayList<Pair<String, String?>>())
        val songs = ForYouLoader { url, token -> calls += url to token; answer(url) }.load("secret")
        assertEquals(listOf("Fresh"), songs.picks.map { it.title })
        assertEquals(listOf("New", "Old"), songs.uploads.map { it.title })
        assertEquals(listOf("Liked", "Older"), songs.liked.map { it.title })
        for ((url, token) in calls) assertEquals(if ("googleapis" in url) "secret" else null, token, url)
    }

    @Test fun `Deezer being down leaves the YouTube shelves`() = runBlocking {
        val songs = ForYouLoader { url, _ -> if ("deezer" in url) throw HttpException(500) else answer(url) }.load("t")
        assertTrue(songs.picks.isEmpty()); assertEquals(2, songs.uploads.size)
    }

    @Test fun `an expired token is reported, not hidden`() { assertFailsWith<HttpException> { runBlocking { ForYouLoader { _, _ -> throw HttpException(401) }.load("t") } } }
}
