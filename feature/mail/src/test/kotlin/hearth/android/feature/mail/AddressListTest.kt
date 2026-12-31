package hearth.android.feature.mail

import hearth.android.core.api.NameAddress
import hearth.android.core.cache.OutboxEntity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.16.0: To/Cc/Bcc and headers read leniently, the way Outlook, Gmail, Apple Mail and Thunderbird write and paste them. */
class AddressListTest {
    private fun mb(vararg p: Pair<String, String>) = p.map { Mailbox(it.first, it.second) }

    /** (what was typed or pasted, the recipients expected, how many problems) */
    private val cases: List<Triple<String, List<Mailbox>, Int>> = listOf(
        // plain
        Triple("ann@example.com", mb("" to "ann@example.com"), 0),
        Triple("  ann@example.com  ", mb("" to "ann@example.com"), 0),
        Triple("ann@example.com, bob@example.org", mb("" to "ann@example.com", "" to "bob@example.org"), 0),
        Triple("ann@example.com; bob@example.org", mb("" to "ann@example.com", "" to "bob@example.org"), 0),
        Triple("ann@example.com\nbob@example.org\n", mb("" to "ann@example.com", "" to "bob@example.org"), 0),
        Triple("ann@example.com bob@example.org", mb("" to "ann@example.com", "" to "bob@example.org"), 0),
        Triple("ann@example.com,,, ;; bob@example.org,", mb("" to "ann@example.com", "" to "bob@example.org"), 0),
        Triple("<ann@example.com>", mb("" to "ann@example.com"), 0),
        Triple("<ann@example.com>, <bob@example.org>", mb("" to "ann@example.com", "" to "bob@example.org"), 0),
        Triple("mailto:ann@example.com", mb("" to "ann@example.com"), 0),
        // Gmail / Apple Mail / Thunderbird
        Triple("Jeff Gardner <jeff20170316@gmail.com>", mb("Jeff Gardner" to "jeff20170316@gmail.com"), 0),
        Triple("Jeff Gardner <jeff@x.com>, ", mb("Jeff Gardner" to "jeff@x.com"), 0),
        Triple("\"Gardner, Jeff\" <jeff@x.com>, Ann <ann@y.org>", mb("Gardner, Jeff" to "jeff@x.com", "Ann" to "ann@y.org"), 0),
        Triple("\"Ann \\\"The Boss\\\" Lee\" <ann@x.org>", mb("Ann \"The Boss\" Lee" to "ann@x.org"), 0),
        Triple("\"ann@x.org\" <ann@x.org>", mb("" to "ann@x.org"), 0),
        Triple("\"Sales <sales@x.com>\" <real@x.com>", mb("Sales <sales@x.com>" to "real@x.com"), 0),
        Triple("Ann Lee<ann@x.org>,Bob<bob@y.org>", mb("Ann Lee" to "ann@x.org", "Bob" to "bob@y.org"), 0),
        Triple("'Ann Lee' <ann@x.org>", mb("Ann Lee" to "ann@x.org"), 0),
        Triple("Zoë Saldaña <zoe@x.org>", mb("Zoë Saldaña" to "zoe@x.org"), 0),
        Triple("ann@x.org (Ann Lee)", mb("Ann Lee" to "ann@x.org"), 0),
        Triple("Ann (work) <ann@x.org>", mb("Ann" to "ann@x.org"), 0),
        Triple("=?UTF-8?B?SsO8cmdlbiBLbG9wcA==?= <jk@x.de>", mb("Jürgen Klopp" to "jk@x.de"), 0),
        Triple("=?iso-8859-1?Q?J=FCrgen_Klopp?= <jk@x.de>", mb("Jürgen Klopp" to "jk@x.de"), 0),
        Triple("=?utf-8?Q?Ann?= =?utf-8?Q?_Lee?= <ann@x.org>", mb("Ann Lee" to "ann@x.org"), 0),
        // Outlook
        Triple("Gardner, Jeff <jeff@x.com>", mb("Gardner, Jeff" to "jeff@x.com"), 0),
        Triple("Gardner, Jeff <jeff@x.com>; Other, Ann <ann@y.org>", mb("Gardner, Jeff" to "jeff@x.com", "Other, Ann" to "ann@y.org"), 0),
        Triple("Gardner, Jeff <jeff@x.com>; Other <o@y.com>;", mb("Gardner, Jeff" to "jeff@x.com", "Other" to "o@y.com"), 0),
        Triple("Gardner, Jeff (IT) <jeff@x.com>; ann@y.org", mb("Gardner, Jeff" to "jeff@x.com", "" to "ann@y.org"), 0),
        Triple("'Gardner, Jeff' <jeff@x.com>; 'Lee, Ann' <ann@y.org>", mb("Gardner, Jeff" to "jeff@x.com", "Lee, Ann" to "ann@y.org"), 0),
        Triple("Gardner, Jeff <jeff@x.com>\r\nLee, Ann <ann@y.org>\r\n", mb("Gardner, Jeff" to "jeff@x.com", "Lee, Ann" to "ann@y.org"), 0),
        // duplicates
        Triple("ann@x.org, ANN@x.org, Ann Lee <ann@X.org>", mb("" to "ann@x.org"), 0),
        Triple("Ann Lee <ann@x.org>, ann@x.org", mb("Ann Lee" to "ann@x.org"), 0),
        // the 0.15.0 suggestion insert, and a pasted list in the 0.15.0 test
        Triple("Annie Book <annie@book.org>, ", mb("Annie Book" to "annie@book.org"), 0),
        Triple("x1@example.org, Y Two <y2@example.org>; z3@example.org", mb("" to "x1@example.org", "Y Two" to "y2@example.org", "" to "z3@example.org"), 0),
        // hostile / wrong
        Triple("", emptyList(), 0),
        Triple(" , ; \n ", emptyList(), 0),
        Triple("bob", emptyList(), 1),
        Triple("bob, ann@x.org", mb("" to "ann@x.org"), 1),
        Triple("ann@x.org; bob; carl@y.org", mb("" to "ann@x.org", "" to "carl@y.org"), 1),
        Triple("Bob <bob>", emptyList(), 1),
        Triple("<>", emptyList(), 1),
        Triple("ann@localhost", emptyList(), 1),
        Triple("ann@@x.org", emptyList(), 1),
        Triple("ann@x.org, trailing words", mb("" to "ann@x.org"), 1),
        Triple("\"unclosed <ann@x.org>", emptyList(), 1),
        Triple("Ann <ann@x.org", mb("Ann" to "ann@x.org"), 0),
        Triple("ann@x.org>", mb("" to "ann@x.org"), 0),
        Triple("(only a comment)", emptyList(), 1),
        Triple("a@b.c, " + "x".repeat(300), mb("" to "a@b.c"), 1),
    )

    @Test fun `at least forty shapes read as people mean them`() {
        assertTrue(cases.size >= 40)
        val wrong = cases.mapNotNull { (text, want, problems) ->
            val p = AddressList.parse(text)
            if (p.mailboxes == want && p.problems.size == problems) null else "${text.take(60)} -> ${p.mailboxes} ${p.problems}"
        }
        assertEquals("cases read wrongly:\n" + wrong.joinToString("\n"), 0, wrong.size)
    }

    @Test fun `problems say what is not an address in the person's words`() {
        assertEquals(listOf("'bob' is not an address"), AddressList.parse("bob, ann@x.org").problems)
        assertEquals(listOf("'Bob <bob>' is not an address"), AddressList.parse("Bob <bob>").problems)
    }

    @Test fun `the API gets plain addresses, the row keeps the names, a quoted name is written back quoted`() {
        val text = "Gardner, Jeff <jeff@x.com>; Other <o@y.com>"
        assertEquals(listOf("jeff@x.com", "o@y.com"), AddressList.addresses(text))
        assertEquals(listOf("\"Gardner, Jeff\" <jeff@x.com>", "Other <o@y.com>"), MailRepository.splitAddresses(text))
        // what splitAddresses wrote reads back to the same recipients
        assertEquals(AddressList.parse(text).mailboxes, AddressList.parse(MailRepository.splitAddresses(text)).mailboxes)
        // an old outbox row that 0.15.0 split at the name's comma joins again
        assertEquals(mb("Gardner, Jeff" to "jeff@x.com"), AddressList.parse(listOf("Gardner", "Jeff <jeff@x.com>")).mailboxes)
    }

    @Test fun `while typing, only finished entries are judged`() {
        assertEquals(emptyList<String>(), AddressList.problemsWhileTyping("bo"))
        assertEquals(emptyList<String>(), AddressList.problemsWhileTyping("ann@x.org, bo"))
        assertEquals("a comma may be inside an Outlook name still being typed", emptyList<String>(), AddressList.problemsWhileTyping("bob, ann"))
        assertEquals(listOf("'bob' is not an address"), AddressList.problemsWhileTyping("bob; ann"))
        assertEquals(listOf("'Bob <bob>' is not an address"), AddressList.problemsWhileTyping("Bob <bob>"))
        assertEquals(listOf("'bob' is not an address"), AddressList.problemsWhileTyping("bob; "))
        assertEquals(emptyList<String>(), AddressList.problemsWhileTyping("Gardner, Jeff <jeff@x.com>; "))
        assertEquals(emptyList<String>(), AddressList.problemsWhileTyping("Gardner, Je"))
    }

    @Test fun `display keeps a name's comma inside it and prefers the suite's own reading`() {
        assertEquals("\"Gardner, Jeff\" <jeff@x.com>, ann@y.org", AddressList.display("Gardner, Jeff <jeff@x.com>, ann@y.org"))
        assertEquals("Jeff Gardner <jeff@x.com>", AddressList.display(listOf(NameAddress("Jeff Gardner", "jeff@x.com")), "whatever"))
        assertEquals("Gardner, Jeff", MailRepository.nameOf("Gardner, Jeff <jeff@x.com>"))
        assertEquals("Jürgen Klopp", MailRepository.nameOf("=?UTF-8?B?SsO8cmdlbiBLbG9wcA==?= <jk@x.de>"))
        // reply-all no longer cuts Outlook's name in two
        assertEquals(listOf("jeff@x.com", "ann@y.org"), ReplyFrom.parse("Gardner, Jeff <jeff@x.com>, ann@y.org").map { it.address })
    }

    @Test fun `the outbox repairs a message refused for a named recipient and sends plain addresses`() = runTest {
        val cache = InMemoryMailCache()
        val id = cache.outboxAdd(OutboxItem(to = listOf("Jeff Gardner <jeff20170316@gmail.com>"), cc = listOf("Gardner", "Jeff <j2@x.com>"), subject = "hi", text = "x"))
        cache.outboxSetState(id, OutboxEntity.FAILED, "to: 'Jeff Gardner <jeff20170316@gmail.com>' is not an address")
        val bad = cache.outboxAdd(OutboxItem(to = listOf("bob"), subject = "x"))
        cache.outboxSetState(bad, OutboxEntity.FAILED, "to: 'bob' is not an address")
        assertEquals(1, OutboxSender.repair(cache))
        val items = cache.outboxAll().associateBy { it.id }
        assertEquals(OutboxEntity.QUEUED, items[id]!!.state)
        assertEquals(listOf("Jeff Gardner <jeff20170316@gmail.com>"), items[id]!!.to)   // the person's text kept
        assertEquals(OutboxEntity.FAILED, items[bad]!!.state)
        assertEquals(listOf("jeff20170316@gmail.com"), AddressList.parse(items[id]!!.to).addresses)
        assertEquals(listOf("j2@x.com"), AddressList.parse(items[id]!!.cc).addresses)
    }
}
