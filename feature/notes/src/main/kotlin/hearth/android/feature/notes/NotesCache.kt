package hearth.android.feature.notes

import hearth.android.core.api.Note
import hearth.android.core.cache.HearthCache
import hearth.android.core.cache.toEntity
import hearth.android.core.cache.toModel

data class CachedNotes(val notes: List<Note>, val fetchedAt: Long)
data class CachedNote(val note: Note, val fetchedAt: Long)

/** The notes list (previews) and the bodies once read; [RoomNotesCache] over core/cache, [InMemoryNotesCache] for tests. */
interface NotesCache {
    suspend fun list(): CachedNotes?
    suspend fun putList(notes: List<Note>, at: Long = System.currentTimeMillis())
    suspend fun note(id: Long): CachedNote?
    suspend fun putNote(note: Note, at: Long = System.currentTimeMillis())
    suspend fun remove(id: Long)
}

class RoomNotesCache(private val cache: HearthCache) : NotesCache {
    override suspend fun list(): CachedNotes? {
        val at = cache.fetchedAt(HearthCache.NOTES_KEY) ?: return null
        return CachedNotes(cache.notes.list().map { it.toModel().copy(body = null) }, at)
    }
    override suspend fun putList(notes: List<Note>, at: Long) { cache.notes.replaceList(notes.map { it.copy(body = null).toEntity() }); cache.stamp(HearthCache.NOTES_KEY, at) }
    override suspend fun note(id: Long): CachedNote? {
        val row = cache.notes.get(id) ?: return null
        val at = row.bodyFetchedAt ?: return null
        return CachedNote(row.toModel(), at)
    }
    override suspend fun putNote(note: Note, at: Long) { cache.notes.upsert(note.toEntity(bodyFetchedAt = at)) }
    override suspend fun remove(id: Long) = cache.notes.remove(id)
}

class InMemoryNotesCache : NotesCache {
    private var list: CachedNotes? = null
    private val notes = mutableMapOf<Long, CachedNote>()
    override suspend fun list() = list
    override suspend fun putList(notes: List<Note>, at: Long) { list = CachedNotes(notes.map { it.copy(body = null) }, at); this.notes.keys.retainAll(notes.map { it.noteId }.toSet()) }
    override suspend fun note(id: Long) = notes[id]
    override suspend fun putNote(note: Note, at: Long) { notes[note.noteId] = CachedNote(note, at) }
    override suspend fun remove(id: Long) { notes.remove(id); list?.let { l -> list = l.copy(notes = l.notes.filterNot { it.noteId == id }) } }
}
