package app.lucy

import app.lucy.data.HttpException
import app.lucy.data.Pace
import app.lucy.data.Patient
import app.lucy.data.SlowDown
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PaceTest {
    private var clock = 1_000_000L
    private var asked = 0
    private val pace = Pace { clock }
    private fun quiet(ask: suspend () -> Unit) = runBlocking { withContext(Patient) { clock += Pace.GAP_MS; ask() } }
    private fun refuse(status: Int = 429, after: Long? = null) { assertFailsWith<SlowDown> { quiet { pace.ask { asked++; throw HttpException(status, after) } } } }

    @Test fun `a refusal stops background work, and each further one for longer`() {
        for (wait in Pace.WAITS) {
            refuse()
            val before = asked
            assertFailsWith<SlowDown> { quiet { pace.ask { asked++ } } }
            assertEquals(before, asked)
            assertEquals(wait, runBlocking { pace.waiting.first() }!!.until - (clock - Pace.GAP_MS))
            clock += wait
        }
        assertNull(runBlocking { pace.waiting.first() })
        // Good answers bring back the full speed.
        repeat(Pace.GOOD) { assertTrue(pace.careful); quiet { pace.ask { } } }
        assertTrue(!pace.careful)
    }

    @Test fun `a song being played does not wait`() {
        refuse()
        assertEquals("yes", runBlocking { pace.ask { "yes" } })
        assertTrue(pace.careful)
    }

    @Test fun `listens to the server and to the user`() {
        refuse(403, 90)
        assertEquals(90_000, runBlocking { pace.waiting.first() }!!.until - clock)
        pace.tryNow()
        assertNull(runBlocking { pace.waiting.first() })
        refuse()
        assertEquals(Pace.WAITS[1], runBlocking { pace.waiting.first() }!!.until - clock)
    }

    @Test fun `other errors are about the request, not the pace`() {
        assertFailsWith<HttpException> { quiet { pace.ask { throw HttpException(400) } } }
        assertTrue(!pace.careful)
    }

    @Test fun `remembers across a restart`() {
        val file = File.createTempFile("pace", null)
        pace.keepIn(file); refuse()
        val next = Pace { clock }.also { it.keepIn(file) }
        assertNotNull(runBlocking { next.waiting.first() })
        file.delete()
    }
}
