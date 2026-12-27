package hearth.android.feature.notes

import hearth.android.core.api.Note

/**
 * What "Share" sends for a note. The suite's API has no share link for notes (only the drive has `drive-share`), so
 * the note goes as its text: the title as the subject, the body as written (Markdown stays Markdown).
 */
object NoteShare {
    fun subject(note: Note): String = note.title?.takeIf { it.isNotBlank() } ?: firstLine(note.body) ?: "Note"

    fun text(note: Note): String {
        val body = note.body?.trimEnd().orEmpty()
        val title = note.title?.trim().orEmpty()
        return when {
            title.isEmpty() -> body
            body.isEmpty() -> title
            body.lineSequence().firstOrNull()?.trim()?.trimStart('#', ' ') == title -> body   // the body already starts with it
            else -> "$title\n\n$body"
        }
    }

    /** A note made from text shared INTO the app: the subject (or the first line) is the title. */
    fun fromShared(text: String, subject: String?): Pair<String, String> {
        val t = subject?.trim()?.takeIf { it.isNotEmpty() } ?: firstLine(text)?.take(80) ?: "Shared"
        return t to text.trimEnd()
    }

    private fun firstLine(s: String?): String? = s?.lineSequence()?.map { it.trim().trimStart('#', ' ') }?.firstOrNull { it.isNotEmpty() }
}
