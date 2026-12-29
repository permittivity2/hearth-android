package hearth.android.feature.mail

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.MailMessage
import hearth.android.core.api.Suite
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 0.8.0: the suite's `reply_from` starts the From menu, and the outbox says whether the From was picked (`from_chosen`). */
class ReplyFromChosenTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }
    private fun repo(): MailRepository {
        val suite = Suite("example.test", server.url("/"), server.url("/"), server.url("/"))
        return MailRepository(HearthClient(suite, FixedToken("t"), userAgent = "test"), { AbilityIndex.EMPTY }, InMemoryMailCache())
    }
    private val rules = FromRules("ann@example.com", domains = setOf("ann.example.com"), exact = setOf("ann@example.com", "sales@example.net"), fromSuite = true)

    @Test fun `mail-read's reply_from is read`() {
        val m = HearthJson.decodeFromString(MailMessage.serializer(), """{"uid": 5, "to": "ann@example.com", "reply_from": "deals@ann.example.com"}""")
        assertEquals("deals@ann.example.com", m.replyFrom)
    }

    @Test fun `the suite's reply_from wins over the To line`() {
        // a Bcc to a masked address: To names only the own address, the suite knows better
        val m = MailMessage(uid = 1, from = "Shop <x@shop.example>", to = "ann@example.com", messageId = "<a@x>", replyFrom = "deals@ann.example.com")
        assertEquals("deals@ann.example.com", ComposeSeed.reply(m, rules = rules).from)
        assertEquals("deals@ann.example.com", ComposeSeed.forward(m, rules = rules).from)
    }

    @Test fun `without reply_from the address the mail came to is used, then the own`() {
        assertEquals("sales@example.net", ComposeSeed.reply(MailMessage(uid = 1, to = "sales@example.net"), rules = rules).from)
        assertEquals("ann@example.com", ComposeSeed.reply(MailMessage(uid = 1, to = "bob@other.example"), rules = rules).from)
        // a reply_from that is no address is ignored
        assertEquals("sales@example.net", ComposeSeed.reply(MailMessage(uid = 1, to = "sales@example.net", replyFrom = "  "), rules = rules).from)
    }

    @Test fun `a seed's From is a default until picked`() {
        val seed = ComposeSeed.reply(MailMessage(uid = 1, to = "sales@example.net"), rules = rules)
        assertFalse(seed.fromChosen)
        // an outbox row opened again keeps its choice
        assertTrue(ComposeSeed.outbox(OutboxItem(to = listOf("b@x"), from = "ann@example.com", fromChosen = true)).fromChosen)
        assertFalse(ComposeSeed.outbox(OutboxItem(to = listOf("b@x"), from = "ann@example.com")).fromChosen)
    }

    @Test fun `a picked From goes as from_chosen true, a default as false, none says nothing`() = runTest {
        repeat(3) { server.enqueue(MockResponse().setResponseCode(202).setHeader("Content-Type", "application/json").setBody("""{"message_id": "<m@x>", "saved_to": "Sent"}""")) }
        val r = repo()
        r.cache.outboxAdd(OutboxItem(to = listOf("b@x.example"), subject = "1", from = "ann@example.com", fromChosen = true, inReplyTo = "<a@x>"))
        r.cache.outboxAdd(OutboxItem(to = listOf("b@x.example"), subject = "2", from = "deals@ann.example.com", fromChosen = false, inReplyTo = "<a@x>"))
        r.cache.outboxAdd(OutboxItem(to = listOf("b@x.example"), subject = "3"))
        assertEquals(3, OutboxSender(r) { null }.drain().sent)
        val b1 = server.takeRequest().body.readUtf8(); val b2 = server.takeRequest().body.readUtf8(); val b3 = server.takeRequest().body.readUtf8()
        assertTrue(b1, b1.contains("\"from_chosen\":true"))
        assertTrue(b2, b2.contains("\"from_chosen\":false"))
        assertFalse(b3, b3.contains("from_chosen"))
    }
}
