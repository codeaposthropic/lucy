package app.lucy.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** @property retryAfter seconds the server asked to wait */
class HttpException(val status: Int, val retryAfter: Long? = null) : IOException("The server answered $status")

/** The few requests Lucy makes. No cookies are kept. Only "For you" sends anything about the user: a Google token to YouTube, and artist names to Deezer. Lyrics go to Google when a translation is asked for. */
object Http {
    private const val AGENT = "Lucy/1.0 (Android music player)"
    const val DESKTOP = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"

    fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")

    private fun open(url: String, headers: Map<String, String>): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("User-Agent", AGENT)
            headers.forEach(::setRequestProperty)
        }

    /** A POST without a body, for the one service that insists on it. */
    suspend fun post(url: String) = withContext(Dispatchers.IO) {
        val c = open(url, mapOf("Content-Type" to "application/x-www-form-urlencoded"))
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.outputStream.close()
            if (c.responseCode !in 200..299) throw HttpException(c.responseCode)
        } finally {
            c.disconnect()
        }
    }

    /** Sends a form. For texts that are too long for an address. */
    suspend fun form(url: String, fields: Map<String, String>): String =
        load(url, mapOf("Content-Type" to "application/x-www-form-urlencoded;charset=UTF-8"), 2_000_000, fields.entries.joinToString("&") { "${it.key}=${enc(it.value)}" })

    /** With [json] this is a POST carrying it. */
    suspend fun text(url: String, headers: Map<String, String> = emptyMap(), limit: Int = 8_000_000, json: String? = null): String =
        if (url.startsWith("https://www.youtube.com/")) youtube.ask { load(url, headers, limit, json) } else load(url, headers, limit, json)

    /** Shared by covers, names and lyrics. */
    val youtube = Pace()

    private suspend fun load(url: String, headers: Map<String, String>, limit: Int, json: String?): String = withContext(Dispatchers.IO) {
        val c = open(url, if (json == null) headers else mapOf("Content-Type" to "application/json") + headers)
        try {
            if (json != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.outputStream.use { it.write(json.toByteArray()) }
            }
            if (c.responseCode !in 200..299) throw HttpException(c.responseCode, c.getHeaderField("Retry-After")?.toLongOrNull())
            val out = java.io.ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buffer = ByteArray(16_384)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > limit) throw IOException("The answer was too large")
                }
            }
            out.toString("UTF-8")
        } finally {
            c.disconnect()
        }
    }

    /** Downloads to `name.part`, checks the size, then renames, so a broken file never looks finished. */
    suspend fun download(url: String, target: File, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        val part = File(target.path + ".part")
        val c = open(url, emptyMap())
        try {
            if (c.responseCode !in 200..299) throw HttpException(c.responseCode)
            val total = c.contentLengthLong
            var done = 0L
            c.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buffer = ByteArray(65_536)
                    while (true) {
                        kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.let { if (!it.isActive) throw kotlinx.coroutines.CancellationException() }
                        val n = input.read(buffer)
                        if (n < 0) break
                        out.write(buffer, 0, n)
                        done += n
                        if (total > 0) progress(done.toFloat() / total)
                    }
                    out.fd.sync()
                }
            }
            if (done == 0L || total > 0 && done != total) throw IOException("The download stopped early")
            if (!part.renameTo(target)) throw IOException("Could not store the file")
        } finally {
            part.delete()
            c.disconnect()
        }
    }
}
