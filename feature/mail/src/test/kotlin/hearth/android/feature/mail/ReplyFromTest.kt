package hearth.android.feature.mail

import hearth.android.core.api.HearthJson
import hearth.android.core.api.MailIdentities
import hearth.android.core.api.MailIdentity
import hearth.android.core.api.MailMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The reply's From: the address the message was sent to when it is the account's, else the account's own. */
class ReplyFromTest {
    private val ids = HearthJson.decodeFromString(MailIdentities.serializer(), """
        {"default": "ann@example.com", "own_domain": "*@ann.example.com", "total": 4,
         "items": [{"address": "ann@example.com", "kind": "own", "name": "Ann", "default": true, "note": "your address", "identity": "ann@example.com"},
                   {"address": "*@ann.example.com", "kind": "own-domain-pattern", "name": "Ann", "default": false, "note": "any address at ann.example.com", "identity": null},
                   {"address": "sales@example.net", "kind": "alias", "name": "Ann", "default": false, "note": "an alias of yours", "identity": "sales@example.net"},
                   {"address": "*@example.org", "kind": "catch-all-domain", "name": "Ann", "default": false, "note": "its catch-all is yours", "identity": "ann@example.org"}],
         "rule": "you may send from ann@example.com, any address at ann.example.com, sales@example.net or any address at example.org"}""")
    private val rules = FromRules.of(ids, "ann@example.com")
    private fun msg(to: String? = null, cc: String? = null, from: String = "Bob <bob@else.where>", delivered: String? = null) =
        MailMessage(uid = 7, from = from, fromAddress = "bob@else.where", to = to, cc = cc, subject = "Hi", messageId = "<m1@else.where>", text = "hello", deliveredTo = delivered)

    @Test fun `plain - sent to the account's own address`() {
        assertEquals("ann@example.com", ReplyFrom.replyFrom(msg(to = "ann@example.com"), rules))
    }

    @Test fun `masked - any address under the account's own domain`() {
        assertEquals("shop-42@ann.example.com", ReplyFrom.replyFrom(msg(to = "shop-42@ann.example.com"), rules))
        val seed = ComposeSeed.reply(msg(to = "shop-42@ann.example.com"), rules = rules)
        assertEquals("shop-42@ann.example.com", seed.from)
        assertEquals("bob@else.where", seed.to)
    }

    @Test fun `alias and catch-all`() {
        assertEquals("sales@example.net", ReplyFrom.replyFrom(msg(to = "Sales <sales@example.net>"), rules))
        assertEquals("anything@example.org", ReplyFrom.replyFrom(msg(to = "anything@example.org"), rules))
    }

    @Test fun `none matching - the default`() {
        // a list the account was on, a Bcc: nothing of the account's in To/Cc
        assertEquals("ann@example.com", ReplyFrom.replyFrom(msg(to = "list@lists.example.info", cc = "carol@x.org"), rules))
        assertNull(rules.matchFor(msg(to = "list@lists.example.info")))
    }

    @Test fun `case - matched without regard to case, the address kept as written`() {
        assertEquals("Shop@ANN.Example.com", ReplyFrom.replyFrom(msg(to = "Shop@ANN.Example.com"), rules))
        assertEquals("SALES@example.NET", ReplyFrom.replyFrom(msg(to = "SALES@example.NET"), rules))
    }

    @Test fun `display-name forms - quotes, commas inside quotes, several recipients, Cc`() {
        val to = "\"Smith, Carol\" <carol@x.org>, 'Dave' <dave@y.org>, \"Ann (shop)\" <shop@ann.example.com>"
        assertEquals(listOf("carol@x.org", "dave@y.org", "shop@ann.example.com"), ReplyFrom.parse(to).map { it.address })
        assertEquals("shop@ann.example.com", ReplyFrom.replyFrom(msg(to = to), rules))
        assertEquals("sales@example.net", ReplyFrom.replyFrom(msg(to = "carol@x.org", cc = "Team <sales@example.net>"), rules))
        assertEquals("first@ann.example.com", ReplyFrom.replyFrom(msg(to = "first@ann.example.com", cc = "sales@example.net"), rules))
    }

    @Test fun `delivered-to when the suite says it`() {
        assertEquals("hidden@ann.example.com", ReplyFrom.replyFrom(msg(to = "undisclosed-recipients:;", delivered = "hidden@ann.example.com"), rules))
    }

    @Test fun `a lookalike domain is not the account's`() {
        assertFalse(rules.allows("x@evilann.example.com"))
        assertFalse(rules.allows("x@ann.example.com.evil.net"))
        assertFalse(rules.allows("not an address"))
        assertTrue(rules.allows("x@ann.example.com"))
    }

    @Test fun `an older suite without mail-identities - own address and own domain guessed`() {
        val old = FromRules.of(null, "Ann@Example.com")
        assertEquals("ann.example.com", FromRules.ownDomainOf("ann@example.com"))
        assertEquals("masked@ann.example.com", ReplyFrom.replyFrom(msg(to = "masked@ann.example.com"), old))
        assertEquals("ann@example.com", ReplyFrom.replyFrom(msg(to = "sales@example.net"), old))
        assertFalse(old.fromSuite)
        assertEquals(null, ReplyFrom.replyFrom(msg(to = "x@y.org"), FromRules.NONE))
    }

    @Test fun `forward leaves from the address it came to too`() {
        assertEquals("sales@example.net", ComposeSeed.forward(msg(to = "sales@example.net"), rules).from)
    }

    @Test fun `reply-all - the account's own addresses and the reply's To left out of Cc`() {
        val m = msg(to = "shop@ann.example.com, \"Smith, Carol\" <carol@x.org>", cc = "bob@else.where, ann@example.com, dave@y.org")
        val seed = ComposeSeed.reply(m, all = true, rules = rules)
        assertEquals("shop@ann.example.com", seed.from)
        assertEquals("\"Smith, Carol\" <carol@x.org>, dave@y.org", seed.cc)
    }

    @Test fun `typed From - allowed under the own domain, a catch-all, a listed alias, refused otherwise in words`() {
        assertTrue(rules.allows("made-up-today@ann.example.com"))
        assertTrue(rules.allows("whoever@example.org"))
        assertTrue(rules.allows("sales@example.net"))
        assertFalse(rules.allows("other@example.net"))
        assertEquals("'x@example.info' is not one of your addresses: you may send from ann@example.com, any address at ann.example.com, sales@example.net or any address at example.org", rules.refusal("x@example.info"))
        val long = FromRules.of(ids.copy(rule = "you may send from " + (1..300).joinToString(", ") { "a$it@example.net" }), "ann@example.com")
        assertTrue(long.refusal("x@y.z").length < 300)
        assertTrue(long.refusal("x@y.z").startsWith("'x@y.z' is not one of your addresses: you may send from ann@example.com"))
    }

    @Test fun `the picker's rows - the default first, patterns, every address, a search filters`() {
        val rows = FromChoice.of(ids, "ann@example.com", current = "shop@ann.example.com")
        assertEquals("shop@ann.example.com", rows[0].address)
        assertEquals("ann@example.com", rows[1].address); assertTrue(rows[1].default)
        assertTrue(rows.any { it.address == null && it.domain == "ann.example.com" })
        assertTrue(rows.any { it.address == "ann@example.org" })
        assertTrue(rows.any { it.address == null && it.domain == "example.org" })
        assertTrue(rows.any { it.address == "sales@example.net" })
        assertEquals(listOf("sales@example.net"), rows.filter { it.matches("SALES") }.map { it.address })
        // a long list stays a list: 1,600 aliases
        val many = ids.copy(items = ids.items + (1..1600).map { MailIdentity(address = "a$it@example.net", kind = MailIdentity.ALIAS, identity = "a$it@example.net") })
        val big = FromChoice.of(many, "ann@example.com", null)
        assertTrue(big.size > 1600)
        assertEquals(1, big.count { it.matches("a1234@") })
    }
}
