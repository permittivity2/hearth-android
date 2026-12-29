package hearth.android.feature.mail

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Mailbox
import hearth.android.core.api.Suite
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The changes said at once (read, unread, move, archive, trash) and what the list makes of them. */
class MailLiveTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(cache: MailCache = InMemoryMailCache(), live: MailLive = MailLive()): MailRepository {
        val suite = Suite("example.test", server.url("/"), server.url("/"), server.url("/"))
        return MailRepository(HearthClient(suite, FixedToken("t"), userAgent = "test"), { AbilityIndex.EMPTY }, cache, live)
    }

    private fun h(uid: Long, seen: Boolean = true) = MailHeader(uid = uid, subject = "m$uid", flags = MailFlags(seen = seen))
    private val boxes = listOf(Mailbox("INBOX", "inbox", messages = 3, unseen = 2), Mailbox("Archive", "archive", messages = 10, unseen = 0), Mailbox("Bin", "trash", messages = 1, unseen = 0))
    private fun list() = MailListState(mailbox = "INBOX", mailboxes = boxes, items = listOf(h(3, seen = false), h(2, seen = false), h(1)), total = 3)

    // ---- the reducer: what the list shows ----

    @Test fun `reading a message clears its bold and takes one off the folder's unread count`() {
        val s = list().applyEvent(MailEvent.Flags("INBOX", setOf(3L), seen = true, unseenDelta = -1))
        assertTrue(s.items.first { it.uid == 3L }.flags.seen)
        assertEquals(1L, s.current?.unseen)
    }

    @Test fun `a change in another folder moves only that folder's count`() {
        val s = list().applyEvent(MailEvent.Flags("Archive", setOf(3L), seen = false, unseenDelta = 1))
        assertFalse(s.items.first { it.uid == 3L }.flags.seen)
        assertEquals(2L, s.current?.unseen)
        assertEquals(1L, s.mailboxes.first { it.name == "Archive" }.unseen)
    }

    @Test fun `a move takes the rows off at once, counts follow, and a refusal puts them back in order`() {
        var s = list().applyEvent(MailEvent.Removed(7, "INBOX", setOf(3L, 1L), to = "Archive", unseen = 1))
        assertEquals(listOf(2L), s.items.map { it.uid })
        assertEquals(1L, s.total)
        assertEquals(1L, s.current?.messages); assertEquals(1L, s.current?.unseen)
        assertEquals(12L, s.mailboxes.first { it.name == "Archive" }.messages)
        assertTrue(7L in s.pending)
        s = s.applyEvent(MailEvent.RolledBack(7, setOf(3L), "no"))
        assertEquals(listOf(3L, 2L), s.items.map { it.uid })
        assertEquals(2L, s.current?.messages); assertEquals(2L, s.current?.unseen)
        assertEquals("no", s.notice)
        assertEquals(11L, s.mailboxes.first { it.name == "Archive" }.messages)
        assertTrue(s.pending.isEmpty())
    }

    @Test fun `a refreshed answer leaves out what was moved, before and after the confirmation`() {
        var s = list().applyEvent(MailEvent.Removed(1, "INBOX", setOf(3L), to = "Archive", unseen = 1))
        assertEquals(listOf(2L, 1L), s.withoutPending(listOf(h(3), h(2), h(1))).map { it.uid })
        s = s.applyEvent(MailEvent.Confirmed(1, "Archived"))
        assertEquals("Archived", s.notice)
        // 0.11.0: an answer asked before the move and arriving after it never brings the row back (a moved uid never returns)
        assertEquals(listOf(2L, 1L), s.withoutPending(listOf(h(3), h(2), h(1))).map { it.uid })
    }

    @Test fun `a move from the message's own screen still moves the counts back on a refusal`() {
        val other = list().copy(mailbox = "Archive", items = emptyList())
        var s = other.applyEvent(MailEvent.Removed(4, "INBOX", setOf(3L), to = "Bin", unseen = 1))
        assertEquals(1L, s.mailboxes.first { it.name == "INBOX" }.unseen)
        s = s.applyEvent(MailEvent.RolledBack(4, setOf(3L), "refused"))
        assertEquals(2L, s.mailboxes.first { it.name == "INBOX" }.unseen)
        assertEquals(3L, s.mailboxes.first { it.name == "INBOX" }.messages)
        assertEquals(1L, s.mailboxes.first { it.name == "Bin" }.messages)
    }

    // ---- selection ----

    @Test fun `a long press starts a selection, taps add and take away, a move drops the moved rows from it`() {
        var s = list()
        assertFalse(s.selecting)
        s = s.toggleSelected(3).toggleSelected(1)
        assertTrue(s.selecting); assertEquals(setOf(3L, 1L), s.selected)
        assertEquals(listOf(3L, 1L), s.selectedHeaders().map { it.uid })
        s = s.toggleSelected(1)
        assertEquals(setOf(3L), s.selected)
        s = s.toggleSelected(2).applyEvent(MailEvent.Removed(9, "INBOX", setOf(3L), "Archive", 1))
        assertEquals(setOf(2L), s.selected)
        assertFalse(s.clearSelection().selecting)
    }

    @Test fun `archive goes to the folder flagged archive, else one named Archive`() {
        assertEquals("Archive", archiveFolder(boxes))
        assertEquals("Old", archiveFolder(listOf(Mailbox("INBOX"), Mailbox("Old", role = "archive"))))
        assertEquals("Archive", archiveFolder(listOf(Mailbox("INBOX"))))
    }

    // ---- the repository: at once, then the suite ----

    @Test fun `marking read says so at once, tells the suite and fixes the phone's copy`() = runBlocking {
        server.enqueue(json(200, """{"uid": 3, "mailbox": "INBOX", "flags": {"seen": true}}"""))
        val cache = InMemoryMailCache().apply { putMailboxes(boxes); putPage("INBOX", list().items) }
        val r = repo(cache)
        val first = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.first() }
        val job = r.setSeen("INBOX", mapOf(3L to false, 1L to true), seen = true)!!
        assertEquals(MailEvent.Flags("INBOX", setOf(3L), seen = true, unseenDelta = -1), first.await())
        withTimeout(5000) { job.join() }
        assertEquals(1, server.requestCount)   // the one already read is not sent
        assertEquals("/api/v1/mail/messages/3/flags", server.takeRequest().path)
        assertTrue(cache.headers("INBOX")!!.items.first { it.uid == 3L }.flags.seen)
        assertEquals(1L, cache.mailboxes()!!.items.first { it.name == "INBOX" }.unseen)
    }

    @Test fun `a refused read is undone with the suite's own sentence`() = runBlocking {
        server.enqueue(json(502, """{"error": "could not open your mailbox"}"""))
        val cache = InMemoryMailCache().apply { putMailboxes(boxes); putPage("INBOX", list().items) }
        val r = repo(cache)
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(3).toList() }
        r.setSeen("INBOX", mapOf(3L to false), seen = true)
        val got = withTimeout(5000) { events.await() }
        assertEquals(MailEvent.Flags("INBOX", setOf(3L), seen = false, unseenDelta = 1), got[1])
        assertTrue((got[2] as MailEvent.Failed).reason.contains("could not open your mailbox"))
        assertFalse(cache.headers("INBOX")!!.items.first { it.uid == 3L }.flags.seen)
        assertEquals(2L, cache.mailboxes()!!.items.first { it.name == "INBOX" }.unseen)
    }

    @Test fun `archiving several moves each and confirms once`() = runBlocking {
        server.enqueue(json(200, """{"uid": 3, "to": "Archive"}"""))
        server.enqueue(json(200, """{"uid": 2, "to": "Archive"}"""))
        val cache = InMemoryMailCache().apply { putMailboxes(boxes); putPage("INBOX", list().items) }
        val r = repo(cache)
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        val op = r.moveAway("INBOX", setOf(3L, 2L), unseen = 2, to = "Archive", done = "Archived")
        val got = withTimeout(5000) { events.await() }
        assertEquals(MailEvent.Removed(op, "INBOX", setOf(3L, 2L), "Archive", 2), got[0])
        assertEquals(MailEvent.Confirmed(op, "Archived: 2 messages"), got[1])
        assertEquals(listOf(1L), cache.headers("INBOX")!!.items.map { it.uid })
        assertEquals(0L, cache.mailboxes()!!.items.first { it.name == "INBOX" }.unseen)
        assertEquals(12L, cache.mailboxes()!!.items.first { it.name == "Archive" }.messages)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"to\":\"Archive\""))
    }

    @Test fun `a refused move brings the message back into the phone's copy`() = runBlocking {
        server.enqueue(json(502, """{"error": "the mail server did not answer"}"""))
        val cache = InMemoryMailCache().apply { putMailboxes(boxes); putPage("INBOX", list().items) }
        val r = repo(cache)
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        val op = r.moveAway("INBOX", setOf(3L), unseen = 1, to = "Archive")
        val back = withTimeout(5000) { events.await() }[1] as MailEvent.RolledBack
        assertEquals(op, back.op); assertEquals(setOf(3L), back.uids)
        assertTrue(back.reason.contains("the mail server did not answer"))
        assertEquals(listOf(3L, 2L, 1L), cache.headers("INBOX")!!.items.map { it.uid })
        assertEquals(2L, cache.mailboxes()!!.items.first { it.name == "INBOX" }.unseen)
        assertEquals(10L, cache.mailboxes()!!.items.first { it.name == "Archive" }.messages)
    }

    @Test fun `delete goes to the folder the server flags as trash and from it for good`() = runBlocking {
        server.enqueue(json(200, """{"uid": 3, "to": "Bin", "deleted": false}"""))
        server.enqueue(json(200, """{"uid": 1, "deleted": true}"""))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(4).toList() }
        r.trashAway("INBOX", setOf(3L), 1, boxes)
        kotlinx.coroutines.delay(200)
        r.trashAway("Bin", setOf(1L), 0, boxes)
        val got = withTimeout(5000) { events.await() }
        val removed = got.filterIsInstance<MailEvent.Removed>()
        assertEquals(listOf("Bin", null), removed.map { it.to })
        assertEquals(setOf("Moved to Bin", "Deleted"), got.filterIsInstance<MailEvent.Confirmed>().map { it.notice }.toSet())
        assertEquals("DELETE", server.takeRequest().method)
    }
}
