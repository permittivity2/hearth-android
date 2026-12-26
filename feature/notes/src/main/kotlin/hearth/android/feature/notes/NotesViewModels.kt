package hearth.android.feature.notes

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.Note
import hearth.android.core.api.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class NotesListState(
    val notes: List<Note> = emptyList(),
    val query: String = "",
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val fetchedAt: Long? = null,
    val fromCache: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
)

class NotesListViewModel(private val repo: NotesRepository) : ViewModel() {
    private val _state = MutableStateFlow(NotesListState())
    val state: StateFlow<NotesListState> = _state.asStateFlow()
    private var searchJob: Job? = null
    private var cached: List<Note> = emptyList()

    init {
        viewModelScope.launch {
            repo.cachedList()?.let { c -> cached = c.notes; _state.update { it.copy(notes = c.notes, fetchedAt = c.fetchedAt, fromCache = true) } }
            refresh()
        }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(loading = it.notes.isEmpty(), refreshing = it.notes.isNotEmpty(), error = null) }
            val q = _state.value.query
            runCatching { repo.list(query = q) }
                .onSuccess { notes -> if (q.isBlank()) cached = notes; _state.update { it.copy(loading = false, refreshing = false, notes = notes, fetchedAt = System.currentTimeMillis(), fromCache = false) } }
                .onFailure { e -> _state.update { it.copy(loading = false, refreshing = false, notes = if (it.fromCache || e.isNoConnection()) repo.searchCached(cached, q) else it.notes, error = e.userMessage()) } }
        }
    }

    private fun Throwable.isNoConnection() = this is hearth.android.core.api.ApiError && status == 0

    /** The screen came back (a note written or changed): ask again, unless the first load is still on. */
    fun resumed() {
        val s = _state.value
        if (s.loading || s.refreshing || s.fetchedAt == null) return
        refresh()
    }

    /** Searches as the person types, a third of a second after the last key. */
    fun search(q: String) {
        _state.update { it.copy(query = q) }
        searchJob?.cancel()
        searchJob = viewModelScope.launch { delay(300); refresh() }
    }

    fun trash(note: Note) {
        viewModelScope.launch {
            runCatching { repo.trash(note.noteId) }
                .onSuccess { _state.update { s -> s.copy(notes = s.notes.filterNot { it.noteId == note.noteId }, notice = "Moved to the trash") } }
                .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }
}

data class NoteState(
    val note: Note? = null,
    val loading: Boolean = true,
    val saving: Boolean = false,
    val error: String? = null,
    val stale: Note? = null,
    val saved: Boolean = false,
    val trashed: Boolean = false,
    val fetchedAt: Long? = null,
    val fromCache: Boolean = false,
)

/** One note: read, edit and save on its revision; or a new one when [id] is null. */
class NoteViewModel(private val repo: NotesRepository, private val id: Long?) : ViewModel() {
    private val _state = MutableStateFlow(NoteState(loading = id != null, note = if (id == null) Note(noteId = 0, title = "", body = "") else null))
    val state: StateFlow<NoteState> = _state.asStateFlow()

    init { if (id != null) load() }

    fun load() {
        val id = id ?: return
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, stale = null) }
            val cached = repo.cachedNote(id)
            if (cached != null) _state.update { it.copy(note = cached.note, loading = false, fetchedAt = cached.fetchedAt, fromCache = true) }
            runCatching { repo.get(id) }
                .onSuccess { n -> _state.update { it.copy(note = n, loading = false, fetchedAt = System.currentTimeMillis(), fromCache = false) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    fun save(title: String, body: String) {
        val n = _state.value.note
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null, stale = null) }
            runCatching { if (id == null || n == null || n.noteId == 0L) repo.create(title, body) else repo.save(n.noteId, n.revision, title, body) }
                .onSuccess { saved -> _state.update { it.copy(note = saved, saving = false, saved = true) } }
                .onFailure { e ->
                    if (e is StaleRevision) _state.update { it.copy(saving = false, stale = e.current, error = e.message) }
                    else _state.update { it.copy(saving = false, error = e.userMessage()) }
                }
        }
    }

    /** Takes the server's revision (what changed elsewhere) and keeps editing from there. */
    fun takeStale() {
        val current = _state.value.stale ?: return
        _state.update { it.copy(note = current, stale = null, error = null) }
    }

    fun trash() {
        val n = _state.value.note ?: return
        if (n.noteId == 0L) return
        viewModelScope.launch {
            runCatching { repo.trash(n.noteId) }.onSuccess { _state.update { it.copy(trashed = true) } }.onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun savedShown() { _state.update { it.copy(saved = false) } }
}
