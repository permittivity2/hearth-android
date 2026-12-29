package hearth.android.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingAbilitiesTest {
    private fun index(vararg ids: String, sendParams: List<String> = listOf("to")) = AbilityIndex.parse(buildString {
        append("""{"abilities": [""")
        append(ids.joinToString(",") { """{"id": "$it", "method": "GET", "path": "/api/v1/x"}""" })
        if (ids.isNotEmpty()) append(",")
        append("""{"id": "mail-send", "method": "POST", "path": "/api/v1/mail/send", "params": [${sendParams.joinToString(",") { """{"name": "$it", "in": "body"}""" }}]}""")
        append("]}")
    })

    @Test fun `mail-changes and the chunked upload are used only when the index lists them`() {
        val without = index()
        assertFalse(without.hasMailChanges); assertFalse(without.hasChunkedUploads); assertFalse(without.hasSearch)
        val with = index("mail-changes", "drive-upload-start", "drive-upload-part", "drive-upload-finish", "search")
        assertTrue(with.hasMailChanges); assertTrue(with.hasChunkedUploads); assertTrue(with.hasSearch)
        assertFalse(index("drive-upload-start").hasChunkedUploads)   // start alone is not a door
    }

    @Test fun `attachments follow the file parameter of mail-send`() {
        assertFalse(index().mailSendTakesFiles)
        assertTrue(index(sendParams = listOf("to", "file")).mailSendTakesFiles)
        assertTrue(index(sendParams = listOf("to", "attachments")).mailSendTakesFiles)
    }

    @Test fun `a search hit names its message from the fields or the webmail link`() {
        val byUrl = HearthJson.decodeFromString(SearchHit.serializer(), """{"kind": "mail", "title": "Lunch", "folder": "INBOX", "url": "https://webmail.example.com/?_task=mail&_mbox=INBOX&_uid=4120&_action=show"}""")
        assertEquals("INBOX" to 4120L, byUrl.mailTarget())
        val byFields = SearchHit(kind = "mail", folder = "Archive/2026", uid = kotlinx.serialization.json.JsonPrimitive(7))
        assertEquals("Archive/2026" to 7L, byFields.mailTarget())
        val encoded = SearchHit(kind = "mail", url = "https://w/?_task=mail&_mbox=Sent%20Items&_uid=9")
        assertEquals("Sent Items" to 9L, encoded.mailTarget())
        assertNull(SearchHit(kind = "note", url = "https://notes.example.com/n/3").mailTarget())
    }

    @Test fun `the search answer takes the daemon's 0 and 1 for its booleans`() {
        val a = HearthJson.decodeFromString(SearchAnswer.serializer(), """{"q": "x", "sources": ["mail"], "results": {"calendar": {"error": null, "hits": [], "more": 0, "total": 0}, "mail": {"total": 25, "more": 1, "truncated": "0", "hits": [{"kind": "mail", "title": "t", "snippet_html": 1, "folder": "INBOX", "uid": 3}]}}}""")
        assertFalse(a.results["calendar"]!!.more)
        assertTrue(a.mail!!.more); assertFalse(a.mail!!.truncated); assertTrue(a.mail!!.hits.single().snippetHtml)
        val c = HearthJson.decodeFromString(MailChanges.serializer(), """{"mailboxes": [{"name": "INBOX", "changed": [{"uid": 1, "seen": 0}, {"uid": 2, "seen": true}, {"uid": 3, "gone": 1}]}]}""")
        assertEquals(listOf(false, true, false), c.mailboxes.single().changed.map { it.isSeen })
        assertTrue(c.mailboxes.single().changed[2].gone)
    }

    @Test fun `the changes answer parses with the fields the server sends`() {
        val c = HearthJson.decodeFromString(MailChanges.serializer(), """{"cursor": "c2", "mailboxes": [{"name": "INBOX", "total": 12, "unseen": 2, "uidvalidity": 1700000000, "uidnext": 4123,
            "changed": [{"uid": 4121, "seen": false, "flags": {"seen": false}, "date": "2026-12-26T10:00:00Z", "from": "Ann <ann@example.com>", "subject": "Hi"}, {"uid": 4100, "gone": true}]}]}""")
        assertEquals("c2", c.cursor)
        val box = c.mailboxes.single()
        assertEquals(4123L, box.uidnext)
        assertEquals(listOf(4121L, 4100L), box.changed.map { it.uid })
        assertTrue(box.changed[1].gone)
        assertEquals("Hi", box.changed[0].asHeader().subject)
        assertFalse(box.changed[0].asHeader().flags.seen)
    }
}
