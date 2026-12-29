package hearth.android.feature.mail

import hearth.android.core.api.Abilities
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.AbilityParam
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailMessage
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.12.0: swipe actions either way (trash with Undo, read/unread, star), the suite's inline rule, one message's suggestions. */
class Mail012Test {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(index: AbilityIndex = AbilityIndex.EMPTY, cache: MailCache = InMemoryMailCache(), live: MailLive = MailLive()) =
        MailRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), { index }, cache, live)
    private fun h(uid: Long, seen: Boolean = true, flagged: Boolean = false) = MailHeader(uid = uid, subject = "m$uid", flags = MailFlags(seen = seen, flagged = flagged))

    @Test fun `swipe defaults are right Archive and left Trash, and a choice is kept`() {
        val p = InMemoryMailPrefs()
        assertEquals(SwipeKind.ARCHIVE, p.swipeRight()); assertEquals(SwipeKind.TRASH, p.swipeLeft())
        p.setSwipe(SwipeKind.FLAG, SwipeKind.READ)
        assertEquals(SwipeKind.FLAG, p.swipeRight()); assertEquals(SwipeKind.READ, p.swipeLeft())
        assertEquals(SwipeKind.NONE, SwipeKind.of("none", SwipeKind.TRASH))
        assertEquals(SwipeKind.TRASH, SwipeKind.of("bogus", SwipeKind.TRASH))
        assertEquals(SwipeKind.ARCHIVE, SwipeKind.of(null, SwipeKind.ARCHIVE))
    }

    @Test fun `each side asks in words that fit the row, and deleting for good is never a full swipe`() {
        assertEquals("Trash?", swipeSpec(SwipeKind.TRASH, h(1))!!.ask)
        assertTrue(swipeSpec(SwipeKind.TRASH, h(1))!!.full)
        val forGood = swipeSpec(SwipeKind.TRASH, h(1), trashIsForGood = true)!!
        assertEquals("Delete for good?", forGood.ask); assertFalse(forGood.full)
        assertEquals("Mark read?", swipeSpec(SwipeKind.READ, h(1, seen = false))!!.ask)
        assertEquals("Mark unread?", swipeSpec(SwipeKind.READ, h(1, seen = true))!!.ask)
        assertFalse(swipeSpec(SwipeKind.READ, h(1))!!.removes)
        assertEquals("Star?", swipeSpec(SwipeKind.FLAG, h(1))!!.ask)
        assertEquals("Unstar?", swipeSpec(SwipeKind.FLAG, h(1, flagged = true))!!.ask)
        assertEquals("archive-confirm", swipeSpec(SwipeKind.ARCHIVE, h(1))!!.tag)
        assertEquals("trash-confirm", swipeSpec(SwipeKind.TRASH, h(1))!!.tag)
        assertNull(swipeSpec(SwipeKind.NONE, h(1)))
    }

    @Test fun `a trash the suite confirms offers Undo back from the Trash the suite named`() = runBlocking {
        server.enqueue(json(200, """{"uid": 3, "mailbox": "INBOX", "trashed": true, "to": "Deleted Items", "new_uid": 77, "deleted": false}"""))
        val boxes = listOf(Mailbox("INBOX", "inbox", 3, 1), Mailbox("Deleted Items", "trash"))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        var s = MailListState(mailbox = "INBOX", mailboxes = boxes, items = listOf(h(3, seen = false), h(2), h(1)), total = 3)
        r.trashAway("INBOX", setOf(3L), 1, boxes)
        val got = withTimeout(5000) { events.await() }
        got.forEach { s = s.applyEvent(it) }
        assertEquals(listOf(2L, 1L), s.items.map { it.uid })
        val offer = s.undo
        assertNotNull(offer)
        assertEquals("Moved to Deleted Items", offer!!.text)
        assertEquals(UndoMove(from = "INBOX", to = "Deleted Items", moved = mapOf(3L to 77L)), offer.undo)
        assertEquals("DELETE", server.takeRequest().method)
    }

    @Test fun `a trash from the Trash itself is for good and offers no Undo`() = runBlocking {
        server.enqueue(json(200, """{"uid": 3, "mailbox": "Trash", "trashed": false, "to": null, "new_uid": null, "deleted": true}"""))
        val boxes = listOf(Mailbox("INBOX", "inbox"), Mailbox("Trash", "trash", 1, 0))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        var s = MailListState(mailbox = "Trash", mailboxes = boxes, items = listOf(h(3)), total = 1)
        r.trashAway("Trash", setOf(3L), 0, boxes)
        withTimeout(5000) { events.await() }.forEach { s = s.applyEvent(it) }
        assertNull(s.undo); assertEquals("Deleted", s.notice)
        assertEquals("Trash", trashFolder(boxes))
    }

    @Test fun `a trash the suite refuses comes back with its sentence`() = runBlocking {
        server.enqueue(json(409, """{"error": "the mailbox is read-only"}"""))
        val boxes = listOf(Mailbox("INBOX", "inbox", 1, 0), Mailbox("Trash", "trash"))
        val r = repo()
        val events = async(start = CoroutineStart.UNDISPATCHED) { r.live.events.take(2).toList() }
        var s = MailListState(mailbox = "INBOX", mailboxes = boxes, items = listOf(h(3)), total = 1)
        r.trashAway("INBOX", setOf(3L), 0, boxes)
        withTimeout(5000) { events.await() }.forEach { s = s.applyEvent(it) }
        assertEquals(listOf(3L), s.items.map { it.uid })
        assertTrue(s.notice!!, s.notice!!.contains("the mailbox is read-only"))
    }

    @Test fun `the suite's inline + content_id hide a part from the list, whatever the HTML names`() {
        val p = HtmlMail.prepare("<p>no cid reference here</p>")
        val atts = listOf(
            MailAttachment(1, "report.pdf", "application/pdf", inline = false),
            MailAttachment(2, "logo.png", "image/png", contentId = "logo@x", inline = true),          // multipart/related
            MailAttachment(3, "photo.jpg", "image/jpeg", contentId = "p@x", inline = false),          // a cid the suite says is not shown
            MailAttachment(4, "sig.png", "image/png", contentId = null, inline = true),               // inline without a Content-ID: listed
        )
        assertEquals(setOf(2), HtmlMail.shownInline(p, atts))
        // as text: the suite's inline images under the text and not listed; the rest listed
        val m = MailMessage(uid = 1, text = "t", attachments = atts)
        assertEquals(listOf(2), HtmlMail.inlineImages(m, htmlShown = false).map { it.index })
        assertEquals(setOf(2), HtmlMail.shownUnderText(m, htmlShown = false))
    }

    @Test fun `an older suite without inline falls back to the app's own cid look`() {
        val p = HtmlMail.prepare("""<img src="cid:logo@x">""")
        val atts = listOf(MailAttachment(1, "a.pdf"), MailAttachment(2, "part-3", "image/png", contentId = "<logo@x>"), MailAttachment(3, "b.png", "image/png", contentId = "b@x"))
        assertEquals(setOf(2), HtmlMail.shownInline(p, atts))
        assertEquals(emptySet<Int>(), HtmlMail.shownUnderText(MailMessage(uid = 1, attachments = atts), htmlShown = false))
    }

    @Test fun `one message's suggestions are asked by uid and folder where the suite filters`() = runBlocking {
        val filters = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.CALENDAR_SUGGESTIONS, path = Abilities.Paths.CALENDAR_SUGGESTIONS,
            params = listOf(AbilityParam("message_id"), AbilityParam("uid"), AbilityParam("mailbox")))))
        server.enqueue(json(200, """{"items": [{"token": "tk1", "title": "Lunch", "mailbox": "INBOX", "uid": 29}], "total": 1}"""))
        val r = repo(filters)
        assertTrue(r.filtersSuggestions)
        assertEquals(listOf("tk1"), r.calendarSuggestionsFor("INBOX", 29)!!.map { it.token })
        val path = server.takeRequest().path!!
        assertTrue(path, path.startsWith("/api/v1/calendar/suggestions?") && path.contains("uid=29") && path.contains("mailbox=INBOX"))
        // an older suite: no filter, the caller asks the whole list
        val old = repo(AbilityIndex(abilities = listOf(Ability(Abilities.Ids.CALENDAR_SUGGESTIONS, path = Abilities.Paths.CALENDAR_SUGGESTIONS))))
        assertFalse(old.filtersSuggestions); assertNull(old.calendarSuggestionsFor("INBOX", 29))
    }
}
