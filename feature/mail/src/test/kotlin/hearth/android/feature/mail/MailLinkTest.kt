package hearth.android.feature.mail

import hearth.android.core.api.MailMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 0.8.0: a mail's footer links handled in the app, by the CURRENT account's base domain. */
class MailLinkTest {
    @Test fun `the block link and the calendar link of the account's own suite`() {
        assertEquals(MailLink.Block("https://login.example.com/block/abc_123", "abc_123"), MailLink.classify("https://login.example.com/block/abc_123", "example.com"))
        assertEquals(MailLink.AddToCalendar("https://calendar.example.com/app/m/9f8e", "9f8e"), MailLink.classify("https://calendar.example.com/app/m/9f8e", "example.com"))
        // case and a trailing slash do not matter
        assertTrue(MailLink.classify("https://LOGIN.Example.com/block/t1/", "example.com") is MailLink.Block)
    }

    @Test fun `any other page of the suite is the suite's, other hosts external`() {
        assertTrue(MailLink.classify("https://account.example.com/", "example.com") is MailLink.Suite)
        assertTrue(MailLink.classify("https://example.com/about", "example.com") is MailLink.Suite)
        assertTrue(MailLink.classify("https://drive.example.com/d/5", "example.com") is MailLink.Suite)
        assertTrue(MailLink.classify("https://login.example.com/block/abc", "example.org") is MailLink.External)
        assertTrue(MailLink.classify("https://evil-example.com/block/abc", "example.com") is MailLink.External)
        assertTrue(MailLink.classify("https://example.com.evil.net/block/abc", "example.com") is MailLink.External)
        assertTrue(MailLink.classify("mailto:a@example.com", "example.com") is MailLink.External)
        assertTrue(MailLink.classify("https://login.example.com/block/abc", null) is MailLink.External)
        // a block path on another name of the suite is only a page
        assertTrue(MailLink.classify("https://calendar.example.com/block/abc", "example.com") is MailLink.Suite)
    }

    @Test fun `links found in a text, punctuation after them left out`() {
        val t = "Block: https://login.example.com/block/abc.\nSee (https://en.wikipedia.org/wiki/Foo_(bar)) and https://x.example/a?b=1, ok"
        val found = MailLink.find(t).map { t.substring(it.first, it.last + 1) }
        assertEquals(listOf("https://login.example.com/block/abc", "https://en.wikipedia.org/wiki/Foo_(bar)", "https://x.example/a?b=1"), found)
    }

    @Test fun `the addresses a block link offers are the masked ones, never the own`() {
        val rules = FromRules("ann@example.com", domains = setOf("ann.example.com"), exact = setOf("ann@example.com", "sales@example.net"), fromSuite = true)
        val m = MailMessage(uid = 1, to = "Ann <ann@example.com>, shop@ann.example.com", cc = "bob@other.example, Sales <SALES@example.net>", replyFrom = "shop@ann.example.com")
        assertEquals(listOf("shop@ann.example.com", "sales@example.net"), MailLink.blockable(m, rules))
        assertEquals(emptyList<String>(), MailLink.blockable(MailMessage(uid = 2, to = "ann@example.com"), rules))
    }

    @Test fun `the event filled from a mail`() {
        assertEquals("Dinner on Friday", MailLink.eventTitle("Re: Fwd: Dinner on Friday"))
        assertEquals("Event", MailLink.eventTitle("  "))
        val m = MailMessage(uid = 1, from = "Ann <ann@x.example>", date = "2026-12-29T10:00:00Z", text = "Dinner at 7.\n\nAdd this to your calendar: https://calendar.example.com/app/m/t\nBlock: https://login.example.com/block/t")
        val notes = MailLink.eventNotes(m)
        assertTrue(notes, notes.contains("Dinner at 7."))
        assertTrue(notes, !notes.contains("/app/m/") && !notes.contains("/block/"))
        assertTrue(notes, notes.startsWith("From: Ann"))
    }
}
