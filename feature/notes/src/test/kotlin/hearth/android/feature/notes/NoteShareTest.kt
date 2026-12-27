package hearth.android.feature.notes

import hearth.android.core.api.Note
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteShareTest {
    private fun note(title: String?, body: String?) = Note(noteId = 1, title = title, body = body)

    @Test fun `a note goes as its title and its text`() {
        assertEquals("Menu\n\n- bread\n- butter", NoteShare.text(note("Menu", "- bread\n- butter\n")))
        assertEquals("Menu", NoteShare.subject(note("Menu", "x")))
    }

    @Test fun `a body that starts with its title is not doubled, an untitled note takes its first line as the subject`() {
        assertEquals("# Menu\nbread", NoteShare.text(note("Menu", "# Menu\nbread")))
        assertEquals("Shopping", NoteShare.subject(note(null, "\n## Shopping\nmilk")))
        assertEquals("Note", NoteShare.subject(note("", "")))
    }

    @Test fun `text shared into the app becomes a note titled by its subject or first line`() {
        assertEquals("A link" to "https://example.com/x", NoteShare.fromShared("https://example.com/x\n", "A link"))
        assertEquals("first line" to "first line\nsecond", NoteShare.fromShared("first line\nsecond", null))
    }
}
