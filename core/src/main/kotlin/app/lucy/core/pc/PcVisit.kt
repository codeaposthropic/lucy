package app.lucy.core.pc

/** What the phone can do for the PC. */
interface PhoneSide {
    fun library(): PhoneLibrary
    fun carryOut(command: PcCommand): PcDone
    /** Fetches a song and adds it. Throws when the connection broke, which means: again later. */
    fun receive(song: PcSong, from: PcClient, left: Int): PcDone
    /** A small picture. Empty when there is none. */
    fun cover(name: String): ByteArray
}

/** @property rev what to wait on for the next news @property added songs that came in */
class Visit(val rev: Long, val added: Int)

/** Goes to the PC, does all there is to do, and tells it how it went after every few songs, so a break loses little. */
fun visit(client: PcClient, phone: PhoneSide): Visit {
    var done = emptyList<PcDone>()
    var told: String? = null
    var added = 0
    while (true) {
        val library = phone.library()
        val hash = hashOf(PcJson.encodeToString(PhoneLibrary.serializer(), library))
        // News about songs only makes sense together with the library that has them.
        var reply = client.sync(PcAsk(hash, library.takeIf { told != null && told != hash || done.isNotEmpty() }, done))
        if (reply.needLibrary) reply = client.sync(PcAsk(hash, library))
        told = hash
        for (name in reply.covers) client.cover(name, phone.cover(name))
        if (reply.commands.isEmpty() && reply.songs.isEmpty()) return Visit(reply.rev, added)
        done = reply.commands.map { c -> runCatching { phone.carryOut(c) }.getOrElse { PcDone(c.id, false, "The phone couldn't do this") } }
        for ((i, song) in reply.songs.withIndex()) {
            val d = phone.receive(song, client, reply.left - i)
            if (d.ok) added++
            done = done + d
        }
    }
}
