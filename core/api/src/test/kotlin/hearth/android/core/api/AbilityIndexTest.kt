package hearth.android.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AbilityIndexTest {
    private val index = AbilityIndex.parse("""
        {"version": "v1", "hearthd": "0.105.0", "abilities": [
          {"id": "mailboxes", "title": "List my mailboxes", "method": "GET", "path": "/api/v1/mail/mailboxes", "who": "signed-in", "scope": "read", "summary": "", "params": []},
          {"id": "mail-list", "method": "GET", "path": "/api/v1/mail/messages", "params": [{"name": "mailbox", "in": "query", "required": false, "about": "The folder"}]},
          {"id": "mail-read", "method": "GET", "path": "/api/v1/mail/messages/{uid}"},
          {"id": "mail-send", "method": "POST", "path": "/api/v1/mail/send", "params": [{"name": "to", "in": "body", "required": true}]},
          {"id": "drive-list", "method": "GET", "path": "/api/v1/drive/list"},
          {"id": "drive-download", "method": "GET", "path": "/api/v1/drive/file"},
          {"id": "chat-rooms", "method": "GET", "path": "/api/v1/chat/rooms"}
        ]}
    """)

    @Test fun `families are the first path segment under v1`() {
        assertEquals(setOf("mail", "drive", "chat"), index.families)
        assertEquals("0.105.0", index.hearthd)
    }

    @Test fun `features follow the index`() {
        assertTrue(index.hasMail)
        assertTrue(index.hasDrive)
        assertFalse(index.hasNotes)
        assertTrue(index.hasChat)
        assertEquals(listOf("chat-rooms"), index.family("chat").map { it.id })
    }

    @Test fun `an ability knows its params`() {
        assertTrue(index["mail-list"]!!.takes("mailbox"))
        assertFalse(index["mail-send"]!!.takes("file"))
        assertEquals("mail", index["mail-read"]!!.family)
    }

    @Test fun `the generated constants agree with hearthd's paths`() {
        assertEquals("/api/v1/mail/messages/{uid}", Abilities.Paths.MAIL_READ)
        assertEquals("mail-read", Abilities.Ids.MAIL_READ)
        assertTrue(Abilities.ALL.size >= 120)
        assertTrue("mail" in Abilities.FAMILIES && "drive" in Abilities.FAMILIES && "notes" in Abilities.FAMILIES)
    }
}
