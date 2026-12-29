package hearth.android.feature.mail

import hearth.android.core.api.CalendarSuggestion
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailMessage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class MailToItemsTest {
    private val m = MailMessage(uid = 42, mailbox = "INBOX", from = "Ann <ann@example.com>", to = "me@example.org", subject = "Re: Lunch Friday 1pm",
        date = "2026-12-29T09:00:00Z", messageId = "<abc@example.com>", text = "Shall we meet at the usual place?\n\n> older", attachments = listOf(MailAttachment(1, "menu.pdf")))

    @Test fun `a note carries the subject as title, the sender, date, text and the message by id`() {
        assertEquals("Re: Lunch Friday 1pm", MailToNote.title(m))
        val b = MailToNote.body(m)
        assertTrue(b.contains("**From:** Ann <ann@example.com>"))
        assertTrue(b.contains("**Date:** 2026-12-29T09:00:00Z"))
        assertTrue(b.contains("Shall we meet"))
        assertTrue(b.contains("Attachments: menu.pdf"))
        assertTrue(b.contains("From mail: INBOX, message 42, Message-ID <abc@example.com>"))
        assertEquals("(no subject)", MailToNote.title(m.copy(subject = " ")))
    }

    @Test fun `the calendar entry by rules takes the subject's date and time`() {
        val p = MailToEvent.byRules(m, LocalDateTime.of(2026, 12, 29, 10, 0))
        assertEquals("Lunch Friday 1pm", p.title)
        assertEquals(LocalDate.of(2027, 1, 1), p.date); assertEquals(LocalTime.of(13, 0), p.time); assertFalse(p.allDay)
        assertTrue(p.notes!!.startsWith("From: Ann"))
        val both = MailToEvent.byRules(m.copy(subject = "Review 31 Dec 2026", text = "The review is on 31 Dec 2026, 9:30 am in room 4."), LocalDateTime.of(2026, 12, 29, 10, 0))
        assertEquals(LocalDate.of(2026, 12, 31), both.date); assertEquals(LocalTime.of(9, 30), both.time); assertFalse(both.allDay)
        val none = MailToEvent.byRules(m.copy(subject = "Hello", text = "no dates here"))
        assertNull(none.date); assertNull(none.time)
    }

    @Test fun `a suggestion matches by subject and sender and fills the form`() {
        val h = MailHeader(uid = 42, from = "Ann <ann@example.com>", subject = "Re: Lunch Friday 1pm", flags = MailFlags())
        val s = CalendarSuggestion(token = "t1", title = "Lunch with Ann", whenText = "2027-01-01 13:00", where = "Cafe", subject = "Lunch Friday 1pm", sender = "ann@example.com")
        val other = s.copy(token = "t2", sender = "bob@example.com")
        assertEquals("t1", MailToEvent.match(h, listOf(other, s))?.token)
        assertNull(MailToEvent.match(h.copy(subject = "Dinner"), listOf(s)))
        val p = MailToEvent.fromSuggestion(s)
        assertEquals(EventPrefill("Lunch with Ann", null, LocalDate.of(2027, 1, 1), LocalTime.of(13, 0), false, "Cafe", "t1"), p)
        assertTrue(MailToEvent.fromSuggestion(s.copy(whenText = "2027-01-01")).allDay)
    }

    @Test fun `the Unread view shows unread rows and those just read from it`() {
        val a = MailHeader(1, flags = MailFlags(seen = true)); val b = MailHeader(2, flags = MailFlags(seen = false)); val c = MailHeader(3, flags = MailFlags(seen = true))
        val s = MailListState(items = listOf(a, b, c))
        assertEquals(3, s.shown.size)
        assertEquals(listOf(2L), s.copy(unreadOnly = true).shown.map { it.uid })
        assertEquals(listOf(2L, 3L), s.copy(unreadOnly = true, keptRead = setOf(3)).shown.map { it.uid })
        assertTrue(s.copy(unreadOnly = true).autoLoadsMore)
        assertFalse(s.copy(unreadOnly = true, items = List(700) { MailHeader(it.toLong()) }).autoLoadsMore)
    }

    @Test fun `prefs keep the filter per folder, the image senders and a clean folder path`() {
        val p = InMemoryMailPrefs()
        p.setUnreadOnly("INBOX", true)
        assertTrue(p.unreadOnly("INBOX")); assertFalse(p.unreadOnly("Archive"))
        p.allowImages("Ann@Example.com"); assertTrue(p.imagesAllowed("ann@example.com")); assertFalse(p.imagesAllowed(null))
        assertEquals("Email Attachments", p.attachmentFolder())
        p.setAttachmentFolder(" /Mail//2026/ ../x "); assertEquals("Mail/2026/x", p.attachmentFolder())
        assertEquals("Mail/2026", MailPrefs.cleanFolder("/Mail/2026/.."))
        assertEquals("Email Attachments", MailPrefs.cleanFolder("  "))
    }

    @Test fun `mailto links and quoted lines`() {
        assertEquals("a+b@example.com", MailLinks.mailtoAddress("mailto:a+b@example.com?subject=Hi%20there"))
        assertEquals("Hi there", MailLinks.mailtoSubject("mailto:a@example.com?subject=Hi%20there"))
        val t = "hello\n> quoted\nend"
        assertEquals(listOf(6..13), MailLinks.quotedLines(t))
    }
}
