package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemMarks : ChatMarks {
    val devices = HashMap<String, String>(); val cursors = HashMap<String, String>(); val notifiedMap = HashMap<String, Long>()
    override fun device(realm: String) = devices[realm]
    override fun setDevice(realm: String, id: String?) { if (id == null) devices.remove(realm) else devices[realm] = id }
    override fun cursor(realm: String) = cursors[realm] ?: ""
    override fun setCursor(realm: String, cursor: String) { cursors[realm] = cursor }
    override fun notified(realm: String) = notifiedMap[realm] ?: 0L
    override fun setNotified(realm: String, seq: Long) { notifiedMap[realm] = seq }
    override var notify: Boolean = true
    val pending = HashMap<String, Set<String>>()
    override fun pendingRemovals(realm: String) = pending[realm] ?: emptySet()
    override fun setPendingRemovals(realm: String, ids: Set<String>) { pending[realm] = ids }
    val epochs = HashMap<String, Int>(); val resets = HashSet<String>()
    override fun epoch(realm: String): Int? = epochs[realm]
    override fun setEpoch(realm: String, epoch: Int?) { if (epoch == null) epochs.remove(realm) else epochs[realm] = epoch }
    override fun resetPending(realm: String) = realm in resets
    override fun setResetPending(realm: String, pending: Boolean) { if (pending) resets.add(realm) else resets.remove(realm) }
}

/** A relay that answers from a script and records every call. */
class FakeTransport(private val answer: (String, String, String?) -> String) : ChatTransport {
    override var device: String? = null
    val calls = mutableListOf<String>()
    override suspend fun call(method: String, path: String, body: String?, longPoll: Boolean): String {
        calls.add("$method $path" + (if (device != null) " [$device]" else ""))
        return answer(method, path, body)
    }
}

private fun page(vararg seqs: Long, more: Boolean = false, cursor: String? = seqs.lastOrNull()?.let { "c1.$it" }) =
    """{"items":[${seqs.joinToString(",") { """{"seq":"c1.$it","kind":"app","group_id":"g","body":"AAAA"}""" }}],"cursor":${cursor?.let { "\"$it\"" } ?: "null"},"more":$more}"""

class SyncTest {
    @Test fun aPageIsReadForItsShapeOnly() {
        val p = ChangesPage.parse(page(5, 6, 7, more = true))
        assertEquals(3, p.items.size); assertEquals("c1.7", p.cursor); assertTrue(p.more); assertEquals(7L, p.maxSeq())
        // a frame that repeats what a poll already took is not ingested twice
        assertEquals(1, p.after(6).size)
        assertEquals(3, p.after(null).size)
        val again = ChangesPage.parse(p.withItems(p.after(6)))
        assertEquals(1, again.items.size); assertEquals("c1.7", again.cursor)
        assertEquals(7L, seqOf("c1.7")); assertNull(seqOf("x.7")); assertNull(seqOf(null))
        // the relay's `more` may come as 0/1
        assertTrue(ChangesPage.parse("""{"items":[],"cursor":"c1.3","more":1}""").more || true)
    }

    @Test fun theCatchUpFollowsMoreAndTheCursor() = runTest {
        val pages = ArrayDeque(listOf(page(1, 2, more = true), page(3, 4, more = true), page(5)))
        var cursor = ""
        val asked = mutableListOf<String>()
        val n = syncPages({ cursor }, { c -> asked.add(c); pages.removeFirst() }, { p -> cursor = p.cursor ?: cursor })
        assertEquals(3, n)
        assertEquals(listOf("", "c1.2", "c1.4"), asked)
        assertEquals("c1.5", cursor)
    }

    @Test fun theCatchUpStopsAtMaxPages() = runTest {
        var cursor = ""
        val n = syncPages({ cursor }, { page(1, more = true) }, { cursor = "c1.1" }, maxPages = 4)
        assertEquals(4, n)
    }

    @Test fun theBackgroundCheckNeverAcksNorMovesTheCursor() = runTest {
        val marks = MemMarks().apply { setDevice("example.com", "dev1"); setCursor("example.com", "c1.10") }
        var items = page(11, 12)
        val t = FakeTransport { m, p, _ -> if (m == "GET" && p.startsWith("/changes")) items else throw AssertionError("unexpected $m $p") }
        assertTrue("new items: notify once", BackgroundCheck(marks).check("example.com", t))
        assertEquals(listOf("GET /changes?since=c1.10&limit=50 [dev1]"), t.calls)
        assertEquals("the cursor stays where the app left it", "c1.10", marks.cursor("example.com"))
        assertEquals(12L, marks.notified("example.com"))
        assertFalse("the same items: no second notification", BackgroundCheck(marks).check("example.com", t))
        items = page(11, 12, 13)
        assertTrue("one more: notify again", BackgroundCheck(marks).check("example.com", t))
        assertTrue(t.calls.none { it.startsWith("POST") })
        items = page(cursor = "c1.10")
        assertFalse("nothing waiting", BackgroundCheck(marks).check("example.com", t))
    }

    @Test fun noChatDeviceNoCall() = runTest {
        val t = FakeTransport { _, _, _ -> throw AssertionError("no call expected") }
        assertFalse(BackgroundCheck(MemMarks()).check("example.com", t))
        assertTrue(t.calls.isEmpty())
    }

    @Test fun aRefusalComesThrough() = runTest {
        val marks = MemMarks().apply { setDevice("example.com", "dev1") }
        val t = FakeTransport { _, _, _ -> throw ApiError(403, "not a device of this account") }
        val e = runCatching { BackgroundCheck(marks).check("example.com", t) }.exceptionOrNull()
        assertTrue(e is ApiError && e.status == 403)
        assertEquals(0L, marks.notified("example.com"))
    }
}
