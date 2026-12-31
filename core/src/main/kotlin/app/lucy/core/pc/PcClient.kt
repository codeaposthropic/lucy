package app.lucy.core.pc

import kotlinx.serialization.Serializable
import java.io.IOException
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509TrustManager

/** Which way to the PC. On a phone this is the Wi-Fi, even when Android prefers mobile data for the internet. */
interface Route {
    fun open(url: URL): URLConnection = url.openConnection(Proxy.NO_PROXY)
    fun socket(): Socket = Socket(Proxy.NO_PROXY)
    fun datagram(): DatagramSocket = DatagramSocket()
    companion object { val DIRECT = object : Route {} }
}

/** The PC does not know this phone any more. */
class NotPaired : IOException("Not paired")
class PcRefused(val status: Int) : IOException("The PC answered $status")
/** The phone could not store what came in. This is no reason to try the connection again. */
class CantStore(cause: IOException) : IOException(cause)

/** Trusts exactly one certificate, or notes down the one it sees when [print] is null. */
private class Pinned(private val print: String?) : X509TrustManager {
    var seen: String? = null
    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val it = sha256(chain[0].encoded).hex()
        seen = it
        if (print != null && print != it) throw CertificateException("This is not the PC Lucy knows")
    }
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    fun sockets() = SSLContext.getInstance("TLS").apply { init(null, arrayOf(this@Pinned), SecureRandom()) }.socketFactory!!
}

private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
internal fun hashOf(text: String) = sha256(text.toByteArray()).hex()
private fun proof(key: ByteArray, text: String) = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(text.toByteArray()).hex()

/** Calls to one paired PC. Everything here blocks. [close] ends a call that is under way. */
class PcClient(private val pc: Pc, private val route: Route = Route.DIRECT) : AutoCloseable {
    private val sockets = Pinned(pc.print).sockets()
    @Volatile private var current: HttpURLConnection? = null
    @Volatile var closed = false
        private set

    override fun close() { closed = true; current?.disconnect() }

    private fun <T> call(method: String, path: String, body: ByteArray?, patience: Int, read: (HttpURLConnection) -> T): T {
        if (closed) throw IOException("Closed")
        val c = route.open(URL("https", pc.host, pc.port, path)) as HttpsURLConnection
        c.sslSocketFactory = sockets
        c.setHostnameVerifier { _, _ -> true } // The certificate itself was checked, and it has no name in it.
        c.connectTimeout = 5_000
        c.readTimeout = patience
        c.requestMethod = method
        c.setRequestProperty("Authorization", "Bearer ${pc.token}")
        current = c
        try {
            if (body != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                c.outputStream.use { it.write(body) }
            }
            when (val status = c.responseCode) { in 200..299 -> {} 401 -> throw NotPaired(); else -> throw PcRefused(status) }
            return read(c)
        } finally {
            current = null
            // After a broken answer the connection is of no use. After a whole one it stays open for the next call.
            if (closed) c.disconnect()
        }
    }

    private fun text(c: HttpURLConnection) = c.inputStream.use { it.readBytes() }.decodeToString()

    internal fun sync(ask: PcAsk): PcReply =
        PcJson.decodeFromString(PcReply.serializer(), call("POST", "/v1/sync", PcJson.encodeToString(PcAsk.serializer(), ask).toByteArray(), 30_000, ::text))

    @Serializable private class Rev(val rev: Long)
    /** Returns when the PC has something new, or after a while when it has not. */
    fun waitForWork(rev: Long): Long = PcJson.decodeFromString(Rev.serializer(), call("GET", "/v1/wait?rev=$rev", null, 65_000, ::text)).rev

    /** Writes a whole song to [out], or throws. */
    fun song(song: PcSong, out: OutputStream, progress: (Float) -> Unit) = call("GET", "/v1/song/${song.id}", null, 20_000) { c ->
        var done = 0L
        c.inputStream.use { input ->
            val buffer = ByteArray(131_072)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                try { out.write(buffer, 0, n) } catch (e: IOException) { c.disconnect(); throw CantStore(e) }
                done += n
                progress(done.toFloat() / song.size)
            }
        }
        if (done != song.size) throw IOException("The song did not arrive whole")
    }

    fun lyrics(id: String): String = call("GET", "/v1/lyrics/$id", null, 15_000, ::text)
    fun art(id: String): ByteArray = call("GET", "/v1/art/$id", null, 15_000) { c -> c.inputStream.use { it.readBytes() } }
    fun cover(name: String, picture: ByteArray) = call("PUT", "/v1/cover/$name", picture, 15_000) { text(it) }
    fun bye() = call("POST", "/v1/bye", ByteArray(0), 5_000) { text(it) }
}

@Serializable
data class FoundPc(val id: String, val name: String, val port: Int, val host: String = "")

object PcFinder {
    /** Asks the whole network which PCs run Lucy. [until] ends the search early. */
    fun find(route: Route = Route.DIRECT, millis: Int = 2_500, until: (FoundPc) -> Boolean = { false }): List<FoundPc> {
        val found = LinkedHashMap<String, FoundPc>()
        route.datagram().use { s ->
            s.broadcast = true
            val ask = "LUCY? 1".toByteArray()
            val everyone = listOf(InetAddress.getByName("255.255.255.255")) + runCatching {
                NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }.flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }
            }.getOrDefault(emptyList())
            val end = System.nanoTime() + millis * 1_000_000L
            var sent = 0
            while (true) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) break
                // Wi-Fi drops such packets easily, so it asks again.
                if (left < millis - sent * 700L || sent == 0) { sent++; for (a in everyone.distinct()) runCatching { s.send(DatagramPacket(ask, ask.size, a, PC_FIND_PORT)) } }
                s.soTimeout = minOf(left, 300L).toInt().coerceAtLeast(1)
                val p = DatagramPacket(ByteArray(1024), 1024)
                try { s.receive(p) } catch (_: SocketTimeoutException) { continue }
                val pc = runCatching { PcJson.decodeFromString(FoundPc.serializer(), String(p.data, 0, p.length)) }.getOrNull()?.copy(host = p.address.hostAddress!!) ?: continue
                found.putIfAbsent(pc.id, pc)
                if (until(pc)) break
            }
        }
        return found.values.toList()
    }

    fun answers(host: String, port: Int, route: Route = Route.DIRECT): Boolean =
        runCatching { route.socket().use { it.connect(InetSocketAddress(host, port), 2_500) } }.isSuccess

    /** The PC at the address it has now, or null when it is off or elsewhere. */
    fun reach(pc: Pc, route: Route = Route.DIRECT): Pc? {
        if (answers(pc.host, pc.port, route)) return pc
        val now = runCatching { find(route) { it.id == pc.id } }.getOrDefault(emptyList()).firstOrNull { it.id == pc.id } ?: return null
        return pc.copy(host = now.host, port = now.port)
    }
}

enum class PairProblem { WRONG_CODE, OLD_CODE, NOT_FOUND }
class CantPair(val problem: PairProblem) : IOException(problem.name)

/**
 * Pairs with the PC that shows the code. Neither side sends the code: each proves that it knows it, and the proof
 * covers the certificate, so someone in between can't pass for the PC.
 */
object PcPairing {
    @Serializable private class Ask(val phone: String, val name: String, val proof: String)
    @Serializable private class Answer(val token: String, val pc: String, val name: String, val proof: String)

    fun pair(link: PairLink, phoneId: String, phoneName: String, route: Route = Route.DIRECT): Pc {
        val told = link.hosts.map { it to link.port }.filter { PcFinder.answers(it.first, it.second, route) }
        val places = told.ifEmpty { runCatching { PcFinder.find(route) { it.id == link.id } }.getOrDefault(emptyList()).filter { link.id == null || it.id == link.id }.map { it.host to it.port } }
        var problem = PairProblem.NOT_FOUND
        for ((host, port) in places) {
            try { return ask(host, port, link.code, phoneId, phoneName, route) }
            catch (e: CantPair) { if (problem != PairProblem.WRONG_CODE) problem = e.problem }
            catch (_: IOException) {}
        }
        throw CantPair(problem)
    }

    private fun ask(host: String, port: Int, code: String, phoneId: String, phoneName: String, route: Route): Pc {
        val look = Pinned(null)
        route.socket().use { plain ->
            plain.connect(InetSocketAddress(host, port), 4_000)
            plain.soTimeout = 5_000
            (look.sockets().createSocket(plain, host, port, true) as SSLSocket).startHandshake()
        }
        val print = look.seen ?: throw IOException("No certificate")
        val salt = ByteArray(32) { print.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        val key = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(PBEKeySpec(code.toCharArray(), salt, 100_000, 256)).encoded
        val body = PcJson.encodeToString(Ask.serializer(), Ask(phoneId, phoneName, proof(key, "phone $phoneId"))).toByteArray()
        val c = route.open(URL("https", host, port, "/v1/pair")) as HttpsURLConnection
        c.sslSocketFactory = Pinned(print).sockets()
        c.setHostnameVerifier { _, _ -> true }
        c.connectTimeout = 5_000
        c.readTimeout = 10_000
        c.requestMethod = "POST"
        c.doOutput = true
        try {
            c.outputStream.use { it.write(body) }
            when (c.responseCode) {
                200 -> {}
                403 -> throw CantPair(PairProblem.WRONG_CODE)
                410 -> throw CantPair(PairProblem.OLD_CODE)
                else -> throw IOException("The PC answered ${c.responseCode}")
            }
            val a = PcJson.decodeFromString(Answer.serializer(), c.inputStream.use { it.readBytes() }.decodeToString())
            if (!MessageDigest.isEqual(a.proof.toByteArray(), proof(key, "pc ${a.token}").toByteArray())) throw CantPair(PairProblem.WRONG_CODE)
            return Pc(a.pc, a.name, host, port, print, a.token)
        } finally {
            c.disconnect()
        }
    }
}
