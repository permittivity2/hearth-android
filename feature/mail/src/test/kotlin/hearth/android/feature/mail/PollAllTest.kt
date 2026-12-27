package hearth.android.feature.mail

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.Mailbox
import hearth.android.core.api.Suite
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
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

/** The background check over two attached suites, each its own server, cache and bookmarks. */
class PollAllTest {
    private lateinit var net: MockWebServer
    private lateinit var org: MockWebServer
    @Before fun up() { net = MockWebServer().also { it.start() }; org = MockWebServer().also { it.start() } }
    @After fun down() { net.shutdown(); org.shutdown() }

    private fun json(code: Int, body: String) = MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body)
    private val withChanges = AbilityIndex.parse("""{"abilities": [{"id": "mail-changes", "method": "GET", "path": "/api/v1/mail/changes"}]}""")
    private fun account(bd: String, server: MockWebServer, cache: MailCache = InMemoryMailCache()): PolledAccount {
        val suite = Suite(bd, server.url("/"), server.url("/"), server.url("/"))
        return PolledAccount(bd, "me@$bd", MailRepository(HearthClient(suite, FixedToken("t-$bd"), userAgent = "test"), { withChanges }, cache))
    }
    private fun changes(cursor: String, uidnext: Long, unseen: Long, vararg arrivals: Pair<Long, String>) =
        """{"cursor": "$cursor", "mailboxes": [{"name": "INBOX", "total": 9, "unseen": $unseen, "uidvalidity": 1, "uidnext": $uidnext, "changed": [""" +
            arrivals.joinToString(",") { (uid, subject) -> """{"uid": $uid, "seen": false, "from": "Ann <ann@example.com>", "subject": "$subject"}""" } + "]}]}"

    @Test fun `every attached account is asked, each with its own token and bookmark`() = runTest {
        val a = account("example.net", net); val b = account("example.org", org)
        net.enqueue(json(200, changes("n1", 11, 1, 10L to "old net")))
        org.enqueue(json(200, changes("o1", 51, 0)))
        val first = PollAll.run(listOf(a, b))
        assertTrue(first.all { it.outcome!!.firstRun && it.newMessages.isEmpty() })
        assertEquals("Bearer t-example.net", net.takeRequest().getHeader("Authorization"))
        assertEquals("Bearer t-example.org", org.takeRequest().getHeader("Authorization"))

        net.enqueue(json(200, changes("n2", 13, 2, 12L to "new on net")))
        org.enqueue(json(200, changes("o2", 53, 2, 51L to "new on org", 52L to "another on org")))
        val second = PollAll.run(listOf(a, b))
        assertEquals("/api/v1/mail/changes?since=n1&mailboxes=INBOX", net.takeRequest().path)
        assertEquals("/api/v1/mail/changes?since=o1&mailboxes=INBOX", org.takeRequest().path)
        assertEquals(listOf("new on net"), second.single { it.account.key == "example.net" }.newMessages.map { it.header.subject })
        assertEquals(listOf("another on org", "new on org"), second.single { it.account.key == "example.org" }.newMessages.mapNotNull { it.header.subject }.sorted())
        assertFalse(PollAll.shouldRetry(second))
    }

    @Test fun `one suite down does not stop the others, and is no reason to retry them all`() = runTest {
        val a = account("example.net", net); val b = account("example.org", org)
        net.enqueue(json(503, """{"error": "the suite is restarting"}"""))
        org.enqueue(json(200, changes("o1", 51, 0)))
        val run = PollAll.run(listOf(a, b))
        assertNotNull(run.single { it.account.key == "example.net" }.error)
        assertNull(run.single { it.account.key == "example.org" }.error)
        assertFalse(PollAll.shouldRetry(run))
        net.enqueue(json(503, "{}")); org.enqueue(json(503, "{}"))
        assertTrue(PollAll.shouldRetry(PollAll.run(listOf(a, b))))
    }

    @Test fun `the poll keeps each account's INBOX count for the switcher`() = runTest {
        val cacheNet = InMemoryMailCache(); val cacheOrg = InMemoryMailCache()
        cacheNet.putMailboxes(listOf(Mailbox("INBOX", unseen = 0))); cacheOrg.putMailboxes(listOf(Mailbox("INBOX", unseen = 0)))
        net.enqueue(json(200, changes("n1", 11, 3)))
        org.enqueue(json(200, changes("o1", 51, 5)))
        PollAll.run(listOf(account("example.net", net, cacheNet), account("example.org", org, cacheOrg)))
        assertEquals(3L, cacheNet.unseenWatch("INBOX").first())
        assertEquals(5L, cacheOrg.unseenWatch("INBOX").first())
    }

    @Test fun `prepare runs for each account first, and its failure is that account's alone`() = runTest {
        val seen = mutableListOf<String>()
        org.enqueue(json(200, changes("o1", 51, 0)))
        val run = PollAll.run(listOf(account("example.net", net), account("example.org", org))) { t ->
            seen += t.key
            if (t.key == "example.net") throw IllegalStateException("no index")
        }
        assertEquals(listOf("example.net", "example.org"), seen)
        assertEquals("no index", run[0].error!!.message)
        assertNotNull(run[1].outcome)
        assertEquals(0, net.requestCount)
    }
}
