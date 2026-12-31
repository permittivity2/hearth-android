package hearth.android.feature.mail

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Suite
import hearth.android.core.api.UploadPart
import hearth.android.core.cache.OutboxEntity
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream

class OutboxAndPollTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(index: AbilityIndex = AbilityIndex.EMPTY, cache: MailCache = InMemoryMailCache()): MailRepository {
        val suite = Suite("example.test", server.url("/"), server.url("/"), server.url("/"))
        return MailRepository(HearthClient(suite, FixedToken("t"), userAgent = "test"), { index }, cache)
    }
    private val withChanges = AbilityIndex.parse("""{"abilities": [{"id": "mail-changes", "method": "GET", "path": "/api/v1/mail/changes"}, {"id": "mail-send", "method": "POST", "path": "/api/v1/mail/send", "params": [{"name": "file", "in": "body"}]}]}""")

    // ---- the outbox ----

    @Test fun `a queued message is sent and marked with where the copy went`() = runTest {
        server.enqueue(json(202, """{"message_id": "<m1@x>", "saved_to": "Sent", "queued": "queued as 1A2B"}"""))
        val r = repo()
        val id = r.cache.outboxAdd(OutboxItem(to = listOf("me@example.test"), subject = "Hi", text = "There"))
        val run = OutboxSender(r) { null }.drain()
        assertEquals(OutboxRun(sent = 1), run)
        val row = r.cache.outboxAll().single()
        assertEquals(id, row.id); assertTrue(row.isSent); assertEquals("Sent", row.savedTo); assertEquals("<m1@x>", row.messageId); assertEquals(1, row.attempts)
        assertEquals("/api/v1/mail/send", server.takeRequest().path)
    }

    @Test fun `the server's refusal marks the message failed with its sentence`() = runTest {
        server.enqueue(json(400, """{"error": "nobody@invalid.example is not an address"}"""))
        val r = repo()
        r.cache.outboxAdd(OutboxItem(to = listOf("nobody@invalid.example"), subject = "x"))
        val run = OutboxSender(r) { null }.drain()
        assertEquals(OutboxRun(failed = 1), run)
        assertFalse(run.shouldRetry)
        val row = r.cache.outboxAll().single()
        assertTrue(row.isFailed); assertEquals("nobody@invalid.example is not an address", row.error)
    }

    @Test fun `no connection leaves the message queued and asks for a retry`() = runTest {
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START))
        val r = repo()
        r.cache.outboxAdd(OutboxItem(to = listOf("me@example.test"), subject = "later"))
        r.cache.outboxAdd(OutboxItem(to = listOf("me@example.test"), subject = "later too"))
        val run = OutboxSender(r) { null }.drain()
        assertTrue(run.shouldRetry); assertEquals(1, run.waiting); assertEquals(0, run.sent)
        val rows = r.cache.outboxAll()
        assertTrue(rows.all { it.state == OutboxEntity.QUEUED })
        assertNotNull(rows.first { it.subject == "later" }.error)     // the connection's words, for the outbox screen
        assertEquals(1, server.requestCount)                            // the second was not tried
    }

    @Test fun `attachments go as multipart, a missing file fails the message`() = runTest {
        server.enqueue(json(202, """{"message_id": "<m2@x>", "saved_to": "Sent"}"""))
        val r = repo(withChanges)
        r.cache.outboxAdd(OutboxItem(to = listOf("me@example.test"), subject = "pic", attachments = listOf(OutboxAttachment("content://x/1", "a.txt", "text/plain", 5)), driveIds = listOf(42)))
        r.cache.outboxAdd(OutboxItem(to = listOf("me@example.test"), subject = "gone", attachments = listOf(OutboxAttachment("content://x/2", "b.txt", "text/plain", 5))))
        val sender = OutboxSender(r) { a -> if (a.uri.endsWith("/1")) UploadPart(a.name, a.type, 5) { ByteArrayInputStream("hello".toByteArray()) } else null }
        assertEquals(OutboxRun(sent = 1, failed = 1), sender.drain())
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("name=\"file\"; filename=\"a.txt\"")); assertTrue(body.contains("name=\"drive_id\"\r\n\r\n42"))
        assertEquals("the file b.txt is no longer on this phone", r.cache.outboxAll().first { it.subject == "gone" }.error)
    }

    // ---- the poll ----

    @Test fun `with mail-changes the first run sets the bookmark and later runs report the new unseen ones`() = runTest {
        val r = repo(withChanges)
        val poller = MailPoller(r)
        server.enqueue(json(200, """{"cursor": "c1", "mailboxes": [{"name": "INBOX", "total": 2, "unseen": 1, "uidvalidity": 7, "uidnext": 11, "changed": [{"uid": 10, "seen": false, "from": "Ann <ann@x>", "subject": "first"}]}]}"""))
        val first = poller.poll()
        assertTrue(first.firstRun); assertTrue(first.newMessages.isEmpty()); assertEquals("mail-changes", first.how)
        assertEquals("/api/v1/mail/changes?mailboxes=INBOX", server.takeRequest().path)
        assertEquals(PollState("INBOX", 10, "c1", 7), r.cache.pollState("INBOX"))
        assertEquals(listOf(10L), r.cache.headers("INBOX")!!.items.map { it.uid })   // the cache learned the header

        server.enqueue(json(200, """{"cursor": "c2", "mailboxes": [{"name": "INBOX", "uidvalidity": 7, "uidnext": 14, "changed": [
            {"uid": 12, "seen": false, "from": "Bob <bob@x>", "subject": "new"}, {"uid": 13, "seen": true, "subject": "already read"}, {"uid": 10, "gone": true}]}]}"""))
        val second = poller.poll()
        assertEquals("/api/v1/mail/changes?since=c1&mailboxes=INBOX", server.takeRequest().path)
        assertEquals(listOf(12L), second.newMessages.map { it.header.uid })
        assertEquals("new", second.newMessages.single().header.subject)
        assertEquals(PollState("INBOX", 13, "c2", 7), r.cache.pollState("INBOX"))
        assertEquals(listOf(13L, 12L), r.cache.headers("INBOX")!!.items.map { it.uid })   // 10 is gone, newest first
    }

    @Test fun `a changed uidvalidity resets the bookmark without a storm`() = runTest {
        val r = repo(withChanges)
        r.cache.putPollState(PollState("INBOX", 500, "c9", 7))
        server.enqueue(json(200, """{"cursor": "c10", "mailboxes": [{"name": "INBOX", "uidvalidity": 8, "uidnext": 3, "changed": [{"uid": 1, "seen": false, "subject": "renumbered"}, {"uid": 2, "seen": false, "subject": "renumbered too"}]}]}"""))
        val out = MailPoller(r).poll()
        assertTrue(out.newMessages.isEmpty())
        assertEquals(PollState("INBOX", 2, "c10", 8), r.cache.pollState("INBOX"))
    }

    @Test fun `without mail-changes the poll reads the newest headers and compares UIDs`() = runTest {
        val r = repo()
        val poller = MailPoller(r, fallbackLimit = 20)
        server.enqueue(json(200, """{"mailbox": "INBOX", "items": [{"uid": 30, "subject": "c", "flags": {"seen": false}}, {"uid": 20, "subject": "b", "flags": {"seen": true}}], "total": 2}"""))
        val first = poller.poll()
        assertTrue(first.firstRun); assertTrue(first.newMessages.isEmpty()); assertEquals("mail-list", first.how)
        assertEquals("/api/v1/mail/messages?mailbox=INBOX&limit=20", server.takeRequest().path)
        assertEquals(30L, r.cache.pollState("INBOX")!!.lastUid)

        server.enqueue(json(200, """{"mailbox": "INBOX", "items": [{"uid": 32, "subject": "e", "flags": {"seen": true}}, {"uid": 31, "subject": "d", "flags": {"seen": false}}, {"uid": 30, "subject": "c", "flags": {"seen": false}}], "total": 3}"""))
        val second = poller.poll()
        assertEquals(listOf(31L), second.newMessages.map { it.header.uid })
        assertEquals(32L, r.cache.pollState("INBOX")!!.lastUid)
        assertEquals(listOf(32L, 31L, 30L, 20L), r.cache.headers("INBOX")!!.items.map { it.uid })
    }

    // ---- the cache behind the repository ----

    @Test fun `the first page of a folder fills the cache, older pages and searches do not`() = runTest {
        val r = repo()
        assertNull(r.cachedHeaders("INBOX"))
        server.enqueue(json(200, """{"mailbox": "INBOX", "items": [{"uid": 3, "subject": "c"}, {"uid": 2, "subject": "b"}], "total": 3, "next": 2}"""))
        r.page("INBOX")
        val cached = r.cachedHeaders("INBOX")!!
        assertEquals(listOf(3L, 2L), cached.items.map { it.uid }); assertTrue(cached.fetchedAt > 0)
        server.enqueue(json(200, """{"mailbox": "INBOX", "items": [{"uid": 1, "subject": "a"}], "total": 3}"""))
        r.page("INBOX", before = 2)
        server.enqueue(json(200, """{"mailbox": "INBOX", "items": [{"uid": 9, "subject": "hit"}], "total": 1}"""))
        r.page("INBOX", q = "hit")
        assertEquals(listOf(3L, 2L), r.cachedHeaders("INBOX")!!.items.map { it.uid })
    }

    @Test fun `flags, moves and the trash keep the cache honest`() = runTest {
        val r = repo()
        r.cache.putPage("INBOX", listOf(MailHeader(uid = 5, subject = "x"), MailHeader(uid = 4, subject = "y", flags = MailFlags(seen = true))))
        server.enqueue(json(200, """{"uid": 5, "flags": {"seen": true}}""")); r.markSeen("INBOX", 5)
        server.enqueue(json(200, """{"uid": 5, "flags": {"seen": true, "flagged": true}}""")); r.flag("INBOX", 5, true)
        val h = r.cachedHeaders("INBOX")!!.items.first { it.uid == 5L }
        assertTrue(h.flags.seen); assertTrue(h.flags.flagged)
        server.enqueue(json(200, """{"uid": 4, "trashed": true, "to": "Trash"}""")); r.trash("INBOX", 4)
        assertEquals(listOf(5L), r.cachedHeaders("INBOX")!!.items.map { it.uid })
        server.enqueue(json(200, """{"uid": 5, "to": "Archive"}""")); r.move("INBOX", 5, "Archive")
        assertTrue(r.cachedHeaders("INBOX")!!.items.isEmpty())
    }

    @Test fun `the one-box search asks for mail and keeps the hits that name a message`() = runTest {
        val index = AbilityIndex.parse("""{"abilities": [{"id": "search", "method": "GET", "path": "/api/v1/search"}]}""")
        val r = repo(index)
        assertTrue(r.hasSearch); assertFalse(repo().hasSearch)
        server.enqueue(json(200, """{"q": "lunch", "sources": ["mail"], "results": {"mail": {"total": 3, "more": false, "note": "searched 2 folders", "hits": [
            {"kind": "mail", "title": "Lunch?", "snippet": "From Ann", "when": "2026-12-24 10:40", "folder": "INBOX", "url": "https://webmail.example.test/?_task=mail&_mbox=INBOX&_uid=4120&_action=show"},
            {"kind": "mail", "title": "no link", "folder": "INBOX"}]}}}"""))
        val s = r.searchMail("lunch")
        assertEquals("/api/v1/search?q=lunch&in=mail", server.takeRequest().path)
        assertEquals(3L, s.total); assertEquals("searched 2 folders", s.note)
        assertEquals(listOf(MailSearchHitShape("INBOX", 4120, "Lunch?")), s.hits.map { MailSearchHitShape(it.mailbox, it.uid, it.title) })
    }
    private data class MailSearchHitShape(val mailbox: String, val uid: Long, val title: String)

    @Test fun `a suite whose search has no mail source answers an error the list falls back on`() = runTest {
        val index = AbilityIndex.parse("""{"abilities": [{"id": "search", "method": "GET", "path": "/api/v1/search"}]}""")
        val r = repo(index)
        server.enqueue(json(200, """{"q": "x", "sources": ["mail"], "results": {"notes": {"total": 0, "more": 0, "hits": []}}}"""))
        val s = r.searchMail("x")
        assertTrue(s.hits.isEmpty()); assertEquals("the suite searched no mail", s.error)
        server.enqueue(json(200, """{"q": "x", "sources": ["mail"], "results": {"mail": {"total": 0, "more": 0, "hits": [], "error": "could not search: the mail server did not answer"}}}"""))
        assertEquals("could not search: the mail server did not answer", r.searchMail("x").error)
    }
}
