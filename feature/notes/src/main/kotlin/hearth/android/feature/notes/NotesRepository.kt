package hearth.android.feature.notes

import hearth.android.core.api.ApiError
import hearth.android.core.api.HearthClient
import hearth.android.core.api.HearthJson
import hearth.android.core.api.Note
import hearth.android.core.api.NoteCreateRequest
import hearth.android.core.api.NoteUpdateRequest
import hearth.android.core.api.Notebook
import hearth.android.core.api.apiCall
import kotlinx.serialization.json.jsonObject

/** A save on an older revision: the API refused it (409) and sent the current note along. */
class StaleRevision(val current: Note?) : Exception("the note changed elsewhere: reload it before saving")

/** Notes through the API's `notes-*` family (`docs/api.md`, "Notes"): list with search, one note, create, save with the revision, trash. */
class NotesRepository(private val client: HearthClient) {

    suspend fun list(query: String? = null, notebook: String? = null, trash: Boolean = false): List<Note> =
        apiCall { client.api.notesList(q = query?.takeIf { it.isNotBlank() }, notebook = notebook, trash = if (trash) 1 else null).notes }

    suspend fun notebooks(): List<Notebook> = apiCall { client.api.notebooks().notebooks }

    suspend fun get(id: Long): Note = apiCall { client.api.noteGet(id) }

    suspend fun create(title: String, body: String, notebook: String? = null, format: String = "markdown"): Note =
        apiCall { client.api.noteCreate(NoteCreateRequest(title = title.ifBlank { null }, body = body, format = format, notebook = notebook?.ifBlank { null })) }

    /** Saves title and body on [revision]; [StaleRevision] when the note moved on meanwhile. */
    suspend fun save(id: Long, revision: Long, title: String, body: String): Note =
        try {
            apiCall { client.api.noteUpdate(id, NoteUpdateRequest(revision = revision, title = title, body = body)) }
        } catch (e: ApiError) {
            if (e.isConflict && e.message?.contains("stale", ignoreCase = true) == true) {
                val current = e.details?.get("current")?.let { runCatching { HearthJson.decodeFromJsonElement(Note.serializer(), it.jsonObject) }.getOrNull() }
                throw StaleRevision(current)
            }
            throw e
        }

    suspend fun trash(id: Long): Note = apiCall { client.api.noteDelete(id) }
    suspend fun restore(id: Long): Note = apiCall { client.api.noteRestore(id) }
}
