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
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.11.0: Archive goes to the account's archive folder (made by the suite when missing), confirms with Undo, and Undo puts it back. */
class Mail011Test {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(cache: MailCache = InMemoryMailCache(), live: MailLive = MailLive()) =
        MailRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), { AbilityIndex.EMPTY }, cache, live)
    private fun h(uid: Long, seen: Boolean = true) = MailHeader(uid = uid, subject = "m$uid", flags = MailFlags(seen = seen))

    @Test fun `the archive is the folder with the role, else one named Archive, else Archive for the suite to make`() {
        assertEquals("Archives/2026", archiveFolder(listOf(Mailbox("INBOX", "inbox"), Mailbox("Archive.DVAArchive"), Mailbox("Archives/2026", "archive"))))
        assertEquals("Archive", archiveFolder(listOf(Mailbox("INBOX", "inbox"), Mailbox("Archive"), Mailbox("Archive.DVAArchive"))))
        // app-m1@mailmasker.dev's shape before its first archive: INBOX, Drafts, Sent, Junk -- mail-move makes the folder
        assertEquals("Archive", archiveFolder(listOf(Mailbox("INBOX", "inbox"), Mailbox("Drafts", "drafts"), Mailbox("Sent", "sent"), Mailbox("Junk", "junk"))))
        assertEquals("Archive", archiveFolder(emptyList()))
    }

    @Test fun `an archive the suite confirms with new uids offers Undo, and the row never comes back from an older answer`() = runBlocking {
        server.enqueue(json(200, """{"uid": 3, "mailbox": "INBOX", "to": "Archive", "new_uid": 88}"""))
        val boxes = listOf(Mailbox("INBOX", "inbox", 3, 1), Mailbox("Drafts", "drafts"))
        val cache = InMemoryMailCache().apply { putMailboxes(boxes); putPage("INBOX", listOf(h(3, seen = false), h(2), h(1))) }
        val r = repo(cache)
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        var s = MailListState(mailbox = "INBOX", mailboxes = boxes, items = listOf(h(3, seen = false), h(2), h(1)), total = 3)
        val op = r.moveAway("INBOX", setOf(3L), unseen = 1, to = archiveFolder(boxes), done = "Archived")
        val got = withTimeout(5000) { events.await() }
        got.forEach { s = s.applyEvent(it) }
        assertEquals(listOf(2L, 1L), s.items.map { it.uid })
        val confirmed = got[1] as MailEvent.Confirmed
        assertEquals(UndoMove(from = "INBOX", to = "Archive", moved = mapOf(3L to 88L)), confirmed.undo)
        val offer = s.undo
        assertNotNull(offer); assertEquals("Archived", offer!!.text); assertEquals(op, offer.op)
        assertNull("the Undo snackbar says it, not a second one", s.notice)
        assertEquals(listOf(2L, 1L), s.withoutPending(listOf(h(3), h(2), h(1))).map { it.uid })
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body, body.contains("\"to\":\"Archive\"") && body.contains("\"mailbox\":\"INBOX\""))
    }

    @Test fun `Undo moves each message back by its new uid and the list shows it with the uid it has there now`() = runBlocking {
        server.enqueue(json(200, """{"uid": 88, "mailbox": "Archive", "to": "INBOX", "new_uid": 41}"""))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        var s = MailListState(mailbox = "INBOX", mailboxes = listOf(Mailbox("INBOX", "inbox", 2, 0), Mailbox("Archive", "archive", 5, 1)), items = listOf(h(2), h(1)), total = 2, gone = mapOf("INBOX" to setOf(3L)))
        r.moveBack(UndoMove("INBOX", "Archive", mapOf(3L to 88L)), listOf(h(3, seen = false)))
        val got = withTimeout(5000) { events.await() }
        got.forEach { s = s.applyEvent(it) }
        assertEquals(listOf(41L, 2L, 1L), s.items.map { it.uid })
        assertEquals(41L, s.restored)
        assertEquals(1L, s.current?.unseen)
        assertEquals(4L, s.mailboxes.first { it.name == "Archive" }.messages)
        assertEquals("Back in INBOX", s.notice)
        val req = server.takeRequest()
        assertEquals("/api/v1/mail/messages/88/move", req.path)
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("\"mailbox\":\"Archive\"") && body.contains("\"to\":\"INBOX\""))
    }

    @Test fun `a refused Undo says the suite's sentence and adds nothing`() = runBlocking {
        server.enqueue(json(404, """{"error": "no such message"}"""))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(1).toList() }
        var s = MailListState(mailbox = "INBOX", items = listOf(h(2)), total = 1)
        r.moveBack(UndoMove("INBOX", "Archive", mapOf(3L to 88L)), listOf(h(3)))
        withTimeout(5000) { events.await() }.forEach { s = s.applyEvent(it) }
        assertEquals(listOf(2L), s.items.map { it.uid })
        assertTrue(s.notice!!, s.notice!!.contains("no such message"))
    }

    @Test fun `a refused archive comes back with the suite's sentence and no Undo`() = runBlocking {
        server.enqueue(json(502, """{"error": "could not move the message: NO [OVERQUOTA]"}"""))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        var s = MailListState(mailbox = "INBOX", items = listOf(h(3), h(2)), total = 2)
        r.moveAway("INBOX", setOf(3L), 0, "Archive", done = "Archived")
        withTimeout(5000) { events.await() }.forEach { s = s.applyEvent(it) }
        assertEquals(listOf(3L, 2L), s.items.map { it.uid })
        assertNull(s.undo)
        assertTrue(s.notice!!, s.notice!!.contains("OVERQUOTA"))
    }
}
