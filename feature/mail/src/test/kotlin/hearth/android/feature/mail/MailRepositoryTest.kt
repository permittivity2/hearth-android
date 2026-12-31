package hearth.android.feature.mail

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailMessage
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

class MailRepositoryTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun json(body: String) = MockResponse().setResponseCode(200).setHeader("Content-Type", "application/json").setBody(body)
    private fun repo(index: AbilityIndex = AbilityIndex.EMPTY): MailRepository {
        val suite = Suite("example.test", server.url("/"), server.url("/"), server.url("/"))
        return MailRepository(HearthClient(suite, FixedToken("t"), userAgent = "test"), { index })
    }

    @Test fun `pages follow next as before`() = runTest {
        server.enqueue(json("""{"mailbox": "INBOX", "items": [{"uid": 30, "subject": "c"}, {"uid": 20, "subject": "b"}], "total": 3, "next": 20}"""))
        server.enqueue(json("""{"mailbox": "INBOX", "items": [{"uid": 10, "subject": "a"}], "total": 3, "next": null}"""))
        val r = repo()
        val first = r.page("INBOX")
        assertEquals(listOf(30L, 20L), first.items.map { it.uid })
        val second = r.page("INBOX", before = first.next)
        assertEquals(listOf(10L), second.items.map { it.uid })
        assertNull(second.next)
        assertEquals("/api/v1/mail/messages?mailbox=INBOX&limit=50", server.takeRequest().path)
        assertEquals("/api/v1/mail/messages?mailbox=INBOX&limit=50&before=20", server.takeRequest().path)
    }

    @Test fun `a search passes q and leaves a blank one out`() = runTest {
        server.enqueue(json("""{"items": [], "total": 0}""")); server.enqueue(json("""{"items": [], "total": 0}"""))
        val r = repo()
        r.page("INBOX", q = "invoice"); r.page("INBOX", q = "  ")
        assertEquals("/api/v1/mail/messages?mailbox=INBOX&limit=50&q=invoice", server.takeRequest().path)
        assertEquals("/api/v1/mail/messages?mailbox=INBOX&limit=50", server.takeRequest().path)
    }

    @Test fun `attachments follow the suite's mail-send record`() {
        val without = AbilityIndex.parse("""{"abilities": [{"id": "mail-send", "method": "POST", "path": "/api/v1/mail/send", "params": [{"name": "to", "in": "body"}]}]}""")
        val with = AbilityIndex.parse("""{"abilities": [{"id": "mail-send", "method": "POST", "path": "/api/v1/mail/send", "params": [{"name": "to", "in": "body"}, {"name": "file", "in": "body"}]}]}""")
        assertFalse(repo(without).sendTakesAttachments())
        assertTrue(repo(with).sendTakesAttachments())
    }

    @Test fun `addresses, names, subjects and quotes`() {
        assertEquals("ann@example.com", MailRepository.addressOf("Ann <ann@example.com>"))
        assertEquals("ann@example.com", MailRepository.addressOf("ann@example.com"))
        assertEquals("Ann", MailRepository.nameOf("\"Ann\" <ann@example.com>"))
        assertEquals("ann@example.com", MailRepository.nameOf("<ann@example.com>"))
        assertEquals("Re: Lunch", MailRepository.replySubject("Lunch"))
        assertEquals("RE: Lunch", MailRepository.replySubject("RE: Lunch"))
        assertEquals("Fwd: Lunch", MailRepository.forwardSubject("Lunch"))
        assertEquals(listOf("a@x.org", "b@y.org"), MailRepository.splitAddresses("a@x.org, b@y.org;"))
        val m = MailMessage(uid = 1, from = "Ann <ann@example.com>", fromAddress = "ann@example.com", subject = "Lunch", date = "2026-12-24T10:40:12Z", messageId = "<a@x>", text = "Noon?\nSure.")
        val seed = ComposeSeed.reply(m)
        assertEquals("ann@example.com", seed.to)
        assertEquals("<a@x>", seed.inReplyTo)
        assertTrue(seed.text.contains("> Noon?\n> Sure."))
        assertTrue(ComposeSeed.forward(m).text.contains("Forwarded message"))
    }
}
