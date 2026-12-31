package app.lucy.data

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** YouTube refused, now or a moment ago. The request says nothing about the song it was for. */
class SlowDown(val status: Int) : IOException("Refused with $status")

/** Marks work nobody is waiting for. It keeps its distance, so that a song being played or a search being typed goes first. */
object Patient : AbstractCoroutineContextElement(PatientKey)
object PatientKey : CoroutineContext.Key<Patient>

/**
 * One pace for everything Lucy asks YouTube in the background. After a refusal nothing more is asked for a while,
 * and longer after each further one. [file] keeps that across restarts, or closing Lucy would cut every wait short.
 */
class Pace(private val now: () -> Long = System::currentTimeMillis) {
    data class Refusal(val status: Int, val until: Long, val strikes: Int)

    private val state = MutableStateFlow<Refusal?>(null)
    private val turn = Mutex()
    private var last = 0L
    private var good = 0
    private var file: File? = null

    /** The refusal that is being waited out, and null when asking is fine. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val waiting: Flow<Refusal?> = state.transformLatest { r ->
        val left = (r?.until ?: 0) - now()
        if (left > 0) { emit(r); delay(left) }
        emit(null)
    }
    /** True after a refusal until YouTube has answered well for a while. Then one song at a time is enough. */
    val careful get() = state.value != null

    @Synchronized fun keepIn(target: File) {
        file = target
        val (status, until, strikes) = try { target.readText().split(' ').map(String::toLong) } catch (_: Exception) { return }.takeIf { it.size == 3 } ?: return
        // A clock that was set back must not lock Lucy out.
        state.value = Refusal(status.toInt(), minOf(until, now() + WAITS.last()), strikes.toInt())
    }

    /** Waits for a turn in the background. Work somebody waits for goes ahead at once. */
    suspend fun <T> ask(load: suspend () -> T): T {
        if (currentCoroutineContext()[PatientKey] != null) turn.withLock {
            check()
            delay(last + GAP_MS - now())
            last = now()
        }
        val started = now()
        return try {
            load().also { answered() }
        } catch (e: HttpException) {
            if (e.status != 429 && e.status != 403) throw e
            refused(e, started)
            throw SlowDown(e.status)
        }
    }

    private fun check() = state.value?.let { if (it.until > now()) throw SlowDown(it.status) }

    @Synchronized private fun refused(e: HttpException, started: Long) {
        good = 0
        val before = state.value
        // Several requests that were on their way together are refused together. That counts once.
        if (before != null && before.until > now()) return
        val strikes = (before?.strikes ?: 0) + 1
        val wait = maxOf(WAITS[minOf(strikes, WAITS.size) - 1], minOf((e.retryAfter ?: 0) * 1000, WAITS.last()))
        set(Refusal(e.status, now() + wait, strikes))
    }

    @Synchronized private fun answered() {
        if (state.value != null && state.value!!.until <= now() && ++good >= GOOD) set(null)
    }

    /** The user does not want to wait. One try is allowed, and if that is refused too the wait gets longer. */
    @Synchronized fun tryNow() { state.value?.let { set(it.copy(until = now())) } }

    private fun set(r: Refusal?) {
        state.value = r
        good = 0
        try { file?.writeText(r?.let { "${it.status} ${it.until} ${it.strikes}" }.orEmpty()) } catch (_: IOException) {}
    }

    companion object {
        const val GAP_MS = 700L
        /** Good answers in a row before a refusal is forgotten. */
        const val GOOD = 20
        val WAITS = longArrayOf(30_000, 2 * 60_000, 5 * 60_000, 15 * 60_000, 30 * 60_000, 60 * 60_000)
    }
}
