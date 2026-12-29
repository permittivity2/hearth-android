package hearth.android.app

import hearth.android.app.home.NoteMatch
import hearth.android.app.home.SearchTarget
import hearth.android.core.api.Note
import hearth.android.app.home.snippetText
import hearth.android.core.api.SearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchTargetTest {
    @Test fun `a mail hit opens its message, from its fields or its webmail link`() {
        assertEquals(SearchTarget.Message("INBOX", 42), SearchTarget.of("mail", SearchHit(folder = "INBOX", uid = kotlinx.serialization.json.JsonPrimitive(42), url = "https://webmail.example.test/?_uid=1")))
        assertEquals(SearchTarget.Message("Work/2026", 7), SearchTarget.of("mail", SearchHit(url = "https://webmail.example.test/?_task=mail&_mbox=Work%2F2026&_uid=7&_action=show")))
    }

    @Test fun `a note hit opens the note, a file hit the file, a folder hit the folder`() {
        assertEquals(SearchTarget.Note(12), SearchTarget.of("notes", SearchHit(kind = "note", url = "https://notes.example.test/n/12")))
        assertEquals(SearchTarget.File(57, "a.jpg"), SearchTarget.of("files", SearchHit(kind = "file", title = "a.jpg", url = "https://drive.example.test/d/57")))
        assertEquals(SearchTarget.Folder(9, "Photos"), SearchTarget.of("files", SearchHit(kind = "folder", title = "Photos", url = "https://drive.example.test/f/9")))
    }

    @Test fun `calendar and contacts open their page, a hit with nothing to open is not a link`() {
        assertEquals(SearchTarget.Web("https://calendar.example.test/app/e/1"), SearchTarget.of("calendar", SearchHit(url = "https://calendar.example.test/app/e/1")))
        assertNull(SearchTarget.of("contacts", SearchHit(title = "Ann")))
        assertEquals(SearchTarget.Web("https://drive.example.test/d/Photos/a.jpg"), SearchTarget.of("files", SearchHit(kind = "file", url = "https://drive.example.test/d/Photos/a.jpg")))
    }

    @Test fun `a snippet's b marks are bold and other tags dropped`() {
        val s = snippetText("the <b>butter</b> &amp; <i>bread</i>", html = true)
        assertEquals("the butter & bread", s.text)
        assertEquals(1, s.spanStyles.size)
        assertEquals("butter", s.text.substring(s.spanStyles[0].start, s.spanStyles[0].end))
        assertEquals("a <b> b", snippetText("a <b> b", html = false).text)
    }

    @Test fun `a note hit without a link (a search node without notes) is found by its title, or by its id when the suite gives one`() {
        assertEquals(SearchTarget.NoteByTitle("Butter", "2026-12-01 09:00"), SearchTarget.of("notes", SearchHit(kind = "note", title = "Butter", snippet = "", `when` = "2026-12-01 09:00")))
        assertEquals(SearchTarget.NoteByTitle("Butter", null), SearchTarget.of("notes", SearchHit(kind = "note", title = "Butter", snippet = "-")))
        assertEquals(SearchTarget.Note(31), SearchTarget.of("notes", SearchHit(kind = "note", title = "Butter", noteId = 31)))
        assertEquals(SearchTarget.File(57, "a.jpg"), SearchTarget.of("files", SearchHit(kind = "file", title = "a.jpg", id = kotlinx.serialization.json.JsonPrimitive(57))))
    }

    @Test fun `the note a title names is found by its title or first line or Untitled and the minute breaks a tie`() {
        val notes = listOf(
            Note(noteId = 1, title = "Butter", updatedAt = "2026-12-01T09:00:00Z"),
            Note(noteId = 2, title = "Butter", updatedAt = "2026-12-02T10:30:00Z"),
            Note(noteId = 3, title = "", body = "\n## Shopping list\nmilk"),
            Note(noteId = 4, title = null, body = ""),
        )
        assertEquals(2L, NoteMatch.pick(notes, "Butter", "2026-12-02 10:30"))
        assertEquals(1L, NoteMatch.pick(notes, "Butter", null))
        assertEquals(3L, NoteMatch.pick(notes, "Shopping list", null))
        assertEquals(4L, NoteMatch.pick(notes, "Untitled", null))
        assertEquals(null, NoteMatch.pick(notes, "Bread", null))
    }

    @Test fun `a calendar hit opens its event and a contacts hit its card, in the app`() {
        assertEquals(SearchTarget.Event("calendar", "3d93e9.ics", "https://calendar.example.test/app-m1%40example.test/calendar/3d93e9.ics"),
            SearchTarget.of("calendar", SearchHit(kind = "event", url = "https://calendar.example.test/app-m1%40example.test/calendar/3d93e9.ics")))
        assertEquals(SearchTarget.Contact("d18022", "https://contacts.example.test/c/d18022"), SearchTarget.of("contacts", SearchHit(kind = "contact", url = "https://contacts.example.test/c/d18022")))
    }
}
