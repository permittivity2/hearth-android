package hearth.android.feature.mail

import hearth.android.core.api.Abilities
import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.AbilityParam
import hearth.android.core.api.CalendarSuggestion
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.10.0: the HTML page never intercepted, the suite's Unread list, suggestions matched by the mail they name, attachments opened from the cache. */
class Mail010Test {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun json(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(index: AbilityIndex) = MailRepository(HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test"), { index }, InMemoryMailCache(), MailLive())
    private val withUnseen = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.MAIL_LIST, path = Abilities.Paths.MAIL_LIST, params = listOf(AbilityParam("mailbox"), AbilityParam("unseen")))))
    private val older = AbilityIndex(abilities = listOf(Ability(Abilities.Ids.MAIL_LIST, path = Abilities.Paths.MAIL_LIST, params = listOf(AbilityParam("mailbox")))))

    @Test fun `the mail page itself is never intercepted, remote parts are empty until images load`() {
        // 0.9.0 answered the main document (a data: URL under BASE) 404: Chromium's "Webpage not available"
        assertEquals(HtmlMail.Intercept.PASS, HtmlMail.intercept(HtmlMail.BASE, mainFrame = true, imagesOn = false))
        assertEquals(HtmlMail.Intercept.PASS, HtmlMail.intercept("data:text/html;charset=utf-8;base64,PGgxPg==", mainFrame = true, imagesOn = false))
        assertEquals(HtmlMail.Intercept.CID, HtmlMail.intercept(HtmlMail.CID_PREFIX + "logo%40x", mainFrame = false, imagesOn = false))
        assertEquals(HtmlMail.Intercept.EMPTY, HtmlMail.intercept("https://cdn.example/x.png", mainFrame = false, imagesOn = false))
        assertEquals(HtmlMail.Intercept.PASS, HtmlMail.intercept("https://cdn.example/x.png", mainFrame = false, imagesOn = true))
        assertEquals(HtmlMail.Intercept.EMPTY, HtmlMail.intercept(HtmlMail.BASE + "favicon.ico", mainFrame = false, imagesOn = true))
        assertEquals(HtmlMail.Intercept.PASS, HtmlMail.intercept("data:image/png;base64,AAAA", mainFrame = false, imagesOn = false))
    }

    @Test fun `a Proxmox-like table mail prepares with its text and its link`() {
        val html = """<html><head><meta http-equiv="Content-Type" content="text/html; charset=utf-8"><style>td{padding:2px}</style></head><body><table border="1"><tr><th>Package</th><th>Version</th></tr>
            <tr><td>pve-manager</td><td>9.1.2</td></tr></table><p><a href="https://proxmox2.forge.name:8006/">Open the web interface</a></p><img src="https://example.org/logo.png"></body></html>"""
        val p = HtmlMail.prepare(html)
        assertTrue(p.html.contains("pve-manager")); assertTrue(p.html.contains("https://proxmox2.forge.name:8006/"))
        assertEquals(1, p.remoteImages); assertFalse(p.html.contains("https://example.org/logo.png"))
    }

    @Test fun `the Unread view asks the suite for unseen=1 when it takes it, and does not touch the cache`() = runTest {
        server.enqueue(json("""{"total": 1, "items": [{"uid": 7, "subject": "u", "flags": {"seen": false}}]}"""))
        server.enqueue(json("""{"total": 0, "items": []}"""))
        val r = repo(withUnseen)
        assertTrue(r.hasServerUnread)
        assertEquals(7L, r.page("INBOX", unseen = true).items.single().uid)
        assertTrue(server.takeRequest().path!!.contains("unseen=1"))
        assertNull(r.cachedHeaders("INBOX"))
        val old = repo(older)
        assertFalse(old.hasServerUnread)
        old.page("INBOX", unseen = true)
        assertFalse(server.takeRequest().path!!.contains("unseen"))
    }

    @Test fun `the suite's unread list pages as usual`() {
        val s = MailListState(unreadOnly = true, serverUnread = true, items = List(700) { MailHeader(it.toLong(), flags = MailFlags(seen = false)) })
        assertTrue(s.autoLoadsMore)
        assertFalse(s.copy(serverUnread = false).autoLoadsMore)
    }

    @Test fun `a suggestion is matched by the mail it names before the subject`() {
        val h = MailHeader(uid = 42, from = "Ann <ann@example.com>", subject = "Lunch", flags = MailFlags())
        val bySubject = CalendarSuggestion(token = "subj", subject = "Lunch", sender = "ann@example.com")
        val other = CalendarSuggestion(token = "other", subject = "Lunch", sender = "ann@example.com", mailbox = "INBOX", uid = 41, messageId = "<a@x>")
        val mine = CalendarSuggestion(token = "mine", subject = "Something else", mailbox = "INBOX", uid = 42, messageId = "<b@x>")
        assertEquals("mine", MailToEvent.match(h, listOf(bySubject, other, mine))?.token)
        val byId = CalendarSuggestion(token = "id", subject = "x", messageId = "<B@X>")
        assertEquals("id", MailToEvent.match(h.copy(uid = 99), listOf(other, byId), messageId = "b@x")?.token)
        // an item naming another message never matches by subject
        assertNull(MailToEvent.match(h.copy(uid = 99), listOf(other)))
        assertEquals("subj", MailToEvent.match(h.copy(uid = 99), listOf(other, bySubject))?.token)
    }

    @Test fun `an opened attachment keeps its own name in a folder per message and part`() {
        val a = MailAttachment(2, "report: Q4/final.pdf", "application/pdf", 10)
        assertEquals("INBOX-29-2/report_ Q4_final.pdf", AttachmentFiles.cacheName("INBOX", 29, a))
        assertEquals("Archive-1-3/attachment-3", AttachmentFiles.cacheName("Archive", 1, MailAttachment(3)))
    }
}
