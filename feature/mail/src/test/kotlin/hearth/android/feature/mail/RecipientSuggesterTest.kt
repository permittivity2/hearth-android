package hearth.android.feature.mail

import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.FixedToken
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailIdentities
import hearth.android.core.api.MailIdentity
import hearth.android.core.api.Mailbox
import hearth.android.core.api.Suite
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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
import java.io.IOException

/** 0.15.0: recipient suggestions -- the ranking, the merge by address, accents, own addresses, the suite's two doors, the Sent copy, the debounce. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecipientSuggesterTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private fun c(a: String, name: String = "", o: RecipientOrigin = RecipientOrigin.CONTACT, starred: Boolean = false, times: Int = 0, last: Long? = null) =
        RecipientCandidate(a, name, o, starred, times, last)

    // ---- ranking -----------------------------------------------------------------------------------------------------

    @Test fun `a prefix match comes before a substring match`() {
        val r = RecipientRanking.rank("ann", listOf(c("joanne@x.org", "Joanne Smith"), c("ann@y.org", "Ann Lee")), now)
        assertEquals(listOf("ann@y.org", "joanne@x.org"), r.map { it.address })
    }

    @Test fun `starred then frequency x recency then the name, deterministic whatever the order`() {
        val input = listOf(
            c("al1@p.org", "Al Zed"),
            c("al2@x.org", "Al Old", RecipientOrigin.RECENT, times = 10, last = now - 365 * day),
            c("al3@x.org", "Al Fresh", RecipientOrigin.RECENT, times = 3, last = now - 1 * day),
            c("al4@x.org", "Al Star", starred = true),
            c("al5@x.org", "Al Book"),
        )
        val expect = listOf("al4@x.org", "al3@x.org", "al2@x.org", "al5@x.org", "al1@p.org")
        assertEquals(expect, RecipientRanking.rank("al", input, now).map { it.address })
        repeat(5) { assertEquals(expect, RecipientRanking.rank("al", input.shuffled(java.util.Random(it.toLong())), now).map { s -> s.address }) }
    }

    @Test fun `usage is frequency times recency`() {
        assertEquals(0.0, RecipientRanking.usage(0, null, now), 0.0)
        assertTrue(RecipientRanking.usage(2, now, now) > RecipientRanking.usage(1, now, now))
        assertEquals(RecipientRanking.usage(4, now - 30 * day, now), RecipientRanking.usage(2, now, now), 1e-9)
    }

    @Test fun `one row per address, case-insensitive, with the address book's name and icon`() {
        val r = RecipientRanking.rank("bo", listOf(
            c("Bob@Example.com", "bobby", RecipientOrigin.RECENT),
            c("bob@example.com", "", RecipientOrigin.RECENT, times = 2, last = now),
            c("BOB@example.com", "Bob Builder", RecipientOrigin.CONTACT),
        ), now)
        assertEquals(1, r.size)
        assertEquals("Bob Builder", r[0].name)
        assertEquals(RecipientOrigin.CONTACT, r[0].origin)
        assertEquals("Bob Builder <bob@example.com>", r[0].inserted.replace("BOB", "bob"))
    }

    @Test fun `accents do not matter either way`() {
        val list = listOf(c("jk@x.de", "Jürgen Klopp"), c("zoe@x.org", "Zoë Saldaña"), c("s@x.de", "Strauß"))
        assertEquals("jk@x.de", RecipientRanking.rank("jur", list, now).single().address)
        assertEquals("jk@x.de", RecipientRanking.rank("JÜR", list, now).single().address)
        assertEquals("zoe@x.org", RecipientRanking.rank("saldana", list, now).single().address)
        assertEquals("s@x.de", RecipientRanking.rank("straus", list, now).single().address)
        assertEquals("jurgen", RecipientRanking.fold("Jürgen"))
    }

    @Test fun `a word of the name or of the local part is a prefix match`() {
        assertEquals(0, RecipientRanking.matchTier("lee", c("a.lee@x.org")))
        assertEquals(0, RecipientRanking.matchTier("lee", c("x@x.org", "Ann Lee")))
        assertEquals(1, RecipientRanking.matchTier("nle", c("x@x.org", "Annlee")))
        assertNull(RecipientRanking.matchTier("zz", c("x@x.org", "Ann")))
    }

    @Test fun `what is not an address is never suggested, a name with commas is made safe for the list`() {
        val r = RecipientRanking.rank("sm", listOf(c("smith", "Smith"), c("ann@x.org", "Smith, Ann \"A\""), c("sm@x.org", "Sm <x>")), now)
        assertEquals(listOf("sm@x.org", "ann@x.org"), r.map { it.address })
        assertEquals("Sm x <sm@x.org>", r[0].inserted)
        assertEquals("Smith Ann A <ann@x.org>", r[1].inserted)
    }

    // ---- the suggester ---------------------------------------------------------------------------------------------------

    private val rules = FromRules.of(MailIdentities(items = listOf(MailIdentity(address = "*@me.example.test"), MailIdentity(address = "alias@example.test")),
        default = "me@example.test", ownDomain = "*@me.example.test"), "me@example.test")

    @Test fun `the account's masked addresses and aliases are never suggested, its own address is`() = runTest {
        val s = RecipientSuggester(null, listOf(DeviceRecipientSource { _, _ ->
            listOf(c("shop1@me.example.test", "Masked", RecipientOrigin.RECENT), c("alias@example.test", "Me alias"), c("me@example.test", "Me"), c("meg@x.org", "Meg"))
        }), isOwn = { MailRepository.ownAddressFilter(rules) }, now = { now })
        assertEquals(setOf("me@example.test", "meg@x.org"), s.suggest("me").items.map { it.address }.toSet())
    }

    @Test fun `offline the app's copies of Sent and of the address book answer, and the answer says so`() = runTest {
        var bookAsked = 0
        val sent = DeviceRecipientSource { q, _ -> listOf(c("pam@sent.org", "Pam", RecipientOrigin.RECENT, times = 1, last = now)).filter { RecipientRanking.matchTier(q, it) != null } }
        val book = DeviceRecipientSource { q, _ -> bookAsked++; listOf(c("pat@book.org", "Pat", starred = true)).filter { RecipientRanking.matchTier(q, it) != null } }
        var online = false
        val s = RecipientSuggester(ServerRecipientSource { _, _ -> if (online) listOf(c("pa@server.org", "Pa Server")) else throw IOException("no network") },
            local = listOf(sent), localWhen = { false }, offline = listOf(book), now = { now })
        val r = s.suggest("pa")
        assertTrue(r.offline)
        assertEquals(listOf("pat@book.org", "pam@sent.org"), r.items.map { it.address })
        assertEquals(1, bookAsked)
        // with mail-recipients answering, neither copy is asked: the server alone
        online = true
        val r2 = s.suggest("pa ")
        assertFalse(r2.offline)
        assertEquals(listOf("pa@server.org"), RecipientSuggester(ServerRecipientSource { _, _ -> listOf(c("pa@server.org", "Pa Server")) },
            local = listOf(sent), localWhen = { false }, offline = listOf(book), now = { now }).suggest("pa").items.map { it.address })
        assertEquals(1, bookAsked)
    }

    @Test fun `favorite from mail-recipients counts as starred`() = runTest {
        server.enqueue(MockResponse().setBody("""{"items":[{"name":"Zed","address":"zed@x.org","source":"contact","favorite":false},{"name":"Zara","address":"zara@x.org","source":"contact","favorite":true}],"total":2,"q":"z","unavailable":{}}"""))
        val idx = AbilityIndex(abilities = listOf(Ability("mail-recipients", path = "/api/v1/mail/recipients")))
        val r = RecipientSuggester(ApiRecipientSource(client(), { idx }), now = { now }).suggest("z")
        assertEquals(listOf("zara@x.org", "zed@x.org"), r.items.map { it.address })
        assertTrue(r.items[0].starred)
    }

    private fun client() = HearthClient(Suite("example.test", server.url("/"), server.url("/"), server.url("/")), FixedToken("t"), userAgent = "test")

    @Test fun `mail-recipients is asked with only the typed text, once per session`() = runTest {
        server.enqueue(MockResponse().setBody("""{"items":[{"name":"Ann Lee","address":"ann@x.org","source":"contact","last_used":null,"contact_id":"c1"},
            {"name":"","address":"anna@y.org","source":"recent","last_used":"2026-12-29T10:00:00Z","contact_id":null,"label":"work"}],"total":2,"q":"an"}"""))
        val idx = AbilityIndex(abilities = listOf(Ability("mail-recipients", path = "/api/v1/mail/recipients"), Ability("contacts-list", path = "/api/v1/contacts")))
        // the Sent copy is not asked beside mail-recipients (it merges recent mail itself)
        val sentCopy = DeviceRecipientSource { _, _ -> listOf(c("andy@sent-copy.org", "Andy", RecipientOrigin.RECENT)) }
        val s = RecipientSuggester(ApiRecipientSource(client(), { idx }), listOf(sentCopy), localWhen = { false }, now = { now })
        val r = s.suggest("an")
        assertEquals(setOf("ann@x.org", "anna@y.org"), r.items.map { it.address }.toSet())
        assertEquals(RecipientOrigin.RECENT, r.items.first { it.address == "anna@y.org" }.origin)
        assertEquals("work", r.items.first { it.address == "anna@y.org" }.label)
        val req = server.takeRequest()
        assertEquals("/api/v1/mail/recipients", req.requestUrl!!.encodedPath)
        assertEquals(setOf("q", "limit"), req.requestUrl!!.queryParameterNames)
        assertEquals("an", req.requestUrl!!.queryParameter("q"))
        s.suggest("an")
        assertEquals("the second ask comes from the session's cache", 1, server.requestCount)
    }

    @Test fun `an older suite falls back to contacts-list and the Sent copy`() = runTest {
        server.enqueue(MockResponse().setBody("""{"items":[{"uid":"u1","name":"Carol King","email":"carol@x.org","emails":[{"value":"carol@x.org","pref":1},{"value":"ck@work.org"}],"starred":"1"}],"total":1}"""))
        val idx = AbilityIndex(abilities = listOf(Ability("contacts-list", path = "/api/v1/contacts")))
        val cache = InMemoryMailCache()
        cache.putMailboxes(listOf(Mailbox("INBOX", "inbox"), Mailbox("Sent Items", "sent")))
        cache.putPage("Sent Items", listOf(
            MailHeader(1, to = "Cary Grant <cary@film.org>, carol@x.org", date = "2026-12-28T10:00:00Z"),
            MailHeader(2, to = "cary@film.org", cc = "\"Smith, Cass\" <cass@x.org>", date = "2026-12-29T10:00:00Z"),
        ))
        val s = RecipientSuggester(ApiRecipientSource(client(), { idx }), listOf(SentCopyRecipients(cache)), now = { now })
        val r = s.suggest("ca")
        val req = server.takeRequest()
        assertEquals("/api/v1/contacts", req.requestUrl!!.encodedPath)
        assertEquals("ca", req.requestUrl!!.queryParameter("q"))
        // carol's two addresses are starred in the book (carol@ also once in Sent), then cary twice in Sent, cass once
        assertEquals(listOf("carol@x.org", "ck@work.org", "cary@film.org", "cass@x.org"), r.items.map { it.address })
        assertEquals(RecipientOrigin.CONTACT, r.items[0].origin)
        assertEquals("Cary Grant", r.items[2].name)
        assertEquals("Smith, Cass", r.items[3].name)
        assertEquals("Smith Cass <cass@x.org>", r.items[3].inserted)
    }

    @Test fun `a suite with neither door asks nothing`() = runTest {
        val s = RecipientSuggester(ApiRecipientSource(client(), { AbilityIndex.EMPTY }), emptyList(), now = { now })
        assertTrue(s.suggest("x").items.isEmpty())
        assertEquals(0, server.requestCount)
    }

    @Test fun `the Sent copy counts the outbox's sent messages too`() = runTest {
        val cache = InMemoryMailCache()
        val id = cache.outboxAdd(OutboxItem(to = listOf("Dee <dee@x.org>"), cc = listOf("dan@x.org")))
        cache.outboxMarkSent(id, "<m@x>", "Sent", now)
        val all = SentCopyRecipients(cache).all().associateBy { it.address }
        assertEquals("Dee", all["dee@x.org"]?.name)
        assertEquals(now, all["dan@x.org"]?.lastUsed)
    }

    // ---- the field's text --------------------------------------------------------------------------------------------

    @Test fun `the entry at the cursor is the one replaced, a pasted list is left alone`() {
        assertEquals("an", RecipientText.tokenAt("bob@x.org, an").text)
        assertEquals("bob@x.org", RecipientText.tokenAt("bob@x.org, an", 4).text)
        val s = RecipientSuggestion("ann@x.org", "Ann Lee", RecipientOrigin.CONTACT)
        val (text, cursor) = RecipientText.accept("bob@x.org, an", 13, s)
        assertEquals("bob@x.org, Ann Lee <ann@x.org>, ", text)
        assertEquals(text.length, cursor)
        val (mid, _) = RecipientText.accept("an, carl@x.org", 2, s)
        assertEquals("Ann Lee <ann@x.org>, carl@x.org", mid)
        assertEquals(listOf("bob@x.org", "Ann Lee <ann@x.org>"), MailRepository.splitAddresses(text))
        assertEquals(listOf("a@x.org", "b@y.org", "c@z.org"), MailRepository.splitAddresses("a@x.org, b@y.org; c@z.org"))
    }

    /** The lookup runs in backgroundScope, which advanceUntilIdle leaves alone: move the clock instead. */
    private fun kotlinx.coroutines.test.TestScope.settle() { advanceTimeBy(5_000); runCurrent() }

    // ---- the debounce ------------------------------------------------------------------------------------------------

    @Test fun `typing waits 150 ms, needs one character and drops the stale lookup`() = runTest {
        val asked = mutableListOf<String>()
        val slow = ServerRecipientSource { q, _ -> asked += q; delay(if (q == "a") 1_000 else 10); listOf(c("$q-hit@x.org", q.uppercase())) }
        val lookup = RecipientLookup(backgroundScope, RecipientSuggester(slow, emptyList(), now = { now }), debounceMs = 150)
        lookup.typed(RecipientField.TO, "a")
        advanceTimeBy(100); runCurrent()
        assertTrue("asked before 150 ms", asked.isEmpty())
        advanceTimeBy(60); runCurrent()
        assertEquals(listOf("a"), asked)
        // a newer text while "a" is still being answered: "a"'s answer never shows
        lookup.typed(RecipientField.TO, "ab")
        advanceTimeBy(200); runCurrent()
        settle()
        assertEquals(listOf("a", "ab"), asked)
        assertEquals("ab-hit@x.org", lookup.state.value.items.single().address)
        assertEquals(RecipientField.TO, lookup.state.value.field)
        // quick typing: only the last text is asked
        lookup.typed(RecipientField.CC, "x"); advanceTimeBy(50)
        lookup.typed(RecipientField.CC, "xy"); advanceTimeBy(50)
        lookup.typed(RecipientField.CC, "xyz"); settle()
        assertEquals(listOf("a", "ab", "xyz"), asked)
        // an empty entry closes it without asking
        lookup.typed(RecipientField.CC, " ")
        settle()
        assertFalse(lookup.state.value.visible)
        assertEquals(3, asked.size)
    }

    @Test fun `arrow keys move and wrap, the highlighted row is taken`() = runTest {
        val src = ServerRecipientSource { _, _ -> listOf(c("a1@x.org", "A one", starred = true), c("a2@x.org", "A two")) }
        val lookup = RecipientLookup(backgroundScope, RecipientSuggester(src, emptyList(), now = { now }))
        lookup.typed(RecipientField.BCC, "a"); settle()
        assertEquals("a1@x.org", lookup.highlighted()?.address)
        lookup.move(1); assertEquals("a2@x.org", lookup.highlighted()?.address)
        lookup.move(1); assertEquals("a1@x.org", lookup.highlighted()?.address)
        lookup.move(-1); assertEquals("a2@x.org", lookup.highlighted()?.address)
        lookup.hide(); assertNull(lookup.highlighted())
    }

    @Test fun `a whole address typed that is the only suggestion closes the list`() = runTest {
        val src = ServerRecipientSource { _, _ -> listOf(c("ann@x.org", "Ann")) }
        val lookup = RecipientLookup(backgroundScope, RecipientSuggester(src, emptyList(), now = { now }))
        lookup.typed(RecipientField.TO, "ann@x.org"); settle()
        assertFalse(lookup.state.value.visible)
    }
}
