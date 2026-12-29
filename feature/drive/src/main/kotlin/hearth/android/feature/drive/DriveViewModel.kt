package hearth.android.feature.drive

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.DriveItem
import hearth.android.core.api.Downloader
import hearth.android.core.api.SavedFile
import hearth.android.core.api.UploadPart
import hearth.android.core.api.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** One step of the path from the top folder: the folder's id (null for the top) and its name. */
data class Crumb(val id: Long?, val name: String)

data class DriveState(
    val crumbs: List<Crumb> = listOf(Crumb(null, "Drive")),
    val items: List<DriveItem> = emptyList(),
    val truncated: Boolean = false,
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val fetchedAt: Long? = null,
    val fromCache: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val busy: Set<Long> = emptySet(),
    val upload: UploadProgress? = null,
    /** The rows picked by a long press and taps (0.10.0); the selection bar moves, copies or trashes them. */
    val selected: Set<Long> = emptySet(),
    /** A move or copy under way: what the progress line says ("Moving 2 items to Albums"). */
    val transfer: String? = null,
    /** A move that met names already in the folder: Keep both (rename) or Cancel. */
    val clash: Clash? = null,
) {
    val selecting: Boolean get() = selected.isNotEmpty()
    val folderId: Long? get() = crumbs.last().id
    val folderName: String get() = crumbs.last().name
}

/** Items a move could not take into [toName] because a name was there: the ones Keep both sends again with on_conflict=rename. */
data class Clash(val ids: List<Long>, val names: List<String>, val toId: Long?, val toName: String) {
    val sentence: String get() = if (names.size == 1) "There is already something called ${names[0]} in $toName." else "${names.size} names are already in $toName: ${names.take(5).joinToString()}${if (names.size > 5) " ..." else ""}."
}

data class UploadProgress(val done: Long, val total: Long, val files: Int) {
    val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/** The progress and answer lines of a move or copy, in words. */
object TransferWords {
    fun done(copy: Boolean, count: Int, toName: String): String = (if (count == 1) "1 item" else "$count items") + (if (copy) " copied to " else " moved to ") + toName + "."
    fun refused(copy: Boolean, why: String): String = (if (copy) "Not copied: " else "Not moved: ") + why.trimEnd('.') + "."
}

class DriveViewModel(private val repo: DriveRepository, private val downloader: Downloader, startAt: Crumb? = null) : ViewModel() {
    private val _state = MutableStateFlow(DriveState(crumbs = listOfNotNull(Crumb(null, "Drive"), startAt?.takeIf { it.id != null })))
    val state: StateFlow<DriveState> = _state.asStateFlow()

    init { openFromCacheThenRefresh() }

    /** The folder's copy on the phone first, then the suite. */
    private fun openFromCacheThenRefresh() {
        val id = _state.value.folderId
        viewModelScope.launch {
            repo.cachedListing(id)?.let { c -> _state.update { if (it.folderId == id) it.copy(items = c.items, fetchedAt = c.fetchedAt, fromCache = true) else it } }
            refresh()
        }
    }

    fun refresh() {
        val id = _state.value.folderId
        viewModelScope.launch {
            _state.update { it.copy(loading = it.items.isEmpty(), refreshing = it.items.isNotEmpty(), error = null) }
            runCatching { repo.list(id) }
                .onSuccess { l -> _state.update { if (it.folderId == id) it.copy(loading = false, refreshing = false, items = l.items, truncated = l.truncated, fetchedAt = System.currentTimeMillis(), fromCache = false) else it } }
                .onFailure { e -> _state.update { it.copy(loading = false, refreshing = false, error = e.userMessage()) } }
        }
    }

    /** The screen came back (the quick view, a share): ask again, unless the first load is still on. */
    fun resumed() {
        val s = _state.value
        if (s.loading || s.refreshing || s.fetchedAt == null) return
        refresh()
    }

    fun open(folder: DriveItem) {
        if (!folder.isDir) return
        _state.update { it.copy(crumbs = it.crumbs + Crumb(folder.id, folder.name), items = emptyList(), fetchedAt = null, fromCache = false, error = null) }
        openFromCacheThenRefresh()
    }

    /** Back to a crumb (the Up button goes to the one before the last). Returns false at the top. */
    fun up(): Boolean {
        val crumbs = _state.value.crumbs
        if (crumbs.size <= 1) return false
        _state.update { it.copy(crumbs = crumbs.dropLast(1), items = emptyList(), fetchedAt = null, fromCache = false, error = null) }
        openFromCacheThenRefresh()
        return true
    }

    fun jumpTo(index: Int) {
        val crumbs = _state.value.crumbs
        if (index !in crumbs.indices || index == crumbs.lastIndex) return
        _state.update { it.copy(crumbs = crumbs.take(index + 1), items = emptyList(), fetchedAt = null, fromCache = false, error = null) }
        openFromCacheThenRefresh()
    }

    fun mkdir(name: String) = act { repo.mkdir(_state.value.folderId, name).also { r -> notice(r.notice ?: "Folder $name created.") }; refresh() }
    fun rename(item: DriveItem, name: String) = act(item.id) { repo.rename(item.id, name).also { r -> notice(r.notice ?: "Renamed to $name.") }; refresh() }
    fun trash(item: DriveItem) = act(item.id) { repo.trash(_state.value.folderId, item.id).also { r -> notice(r.notice ?: "${item.name} moved to the trash.") }; refresh() }

    fun shareLink(item: DriveItem, done: String = "Link copied: good for 7 days.", onLink: (String) -> Unit) = act(item.id) { val url = repo.shareLink(item.id); onLink(url); notice(done) }

    fun download(item: DriveItem, onSaved: (SavedFile) -> Unit) = act(item.id) {
        val f = repo.download(item, downloader)
        notice("Saved ${f.displayName} to Downloads/Hearth")
        onSaved(f)
    }

    /** Uploads the picked documents into the current folder, in batches the API takes, with progress. */
    fun upload(resolver: ContentResolver, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val folderId = _state.value.folderId
        viewModelScope.launch {
            val parts = uris.map { partOf(resolver, it) }
            val total = parts.sumOf { if (it.size > 0) it.size else 0L }
            var doneBefore = 0L
            _state.update { it.copy(upload = UploadProgress(0, total, parts.size), error = null) }
            var uploaded = 0
            val skipped = mutableListOf<String>()
            val renamed = mutableListOf<String>()   // hearthd 0.124.0: names the suite numbered (on_conflict=rename)
            try {
                val (big, small) = parts.partition { repo.needsChunks(it) }
                for (p in big) {
                    if (!repo.hasChunkedUploads) { skipped += repo.tooBig(p); doneBefore += p.size; continue }
                    val item = repo.uploadChunked(folderId, p) { done, _ -> _state.update { it.copy(upload = UploadProgress(doneBefore + done, total, parts.size)) } }
                    if (item.renamed) renamed += item.name
                    doneBefore += p.size
                    uploaded += 1
                }
                for (batch in DriveRepository.batches(small)) {
                    val r = repo.upload(folderId, batch) { done, _ -> _state.update { it.copy(upload = UploadProgress(doneBefore + done, total, parts.size)) } }
                    doneBefore += batch.sumOf { if (it.size > 0) it.size else 0L }
                    uploaded += r.uploaded
                    skipped += r.skipped.map { it.toString().trim('"') }
                    renamed += r.items.filter { it.renamed }.mapNotNull { it.name }
                }
                notice(uploadSentence(uploaded, skipped, renamed))
            } catch (e: Throwable) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(upload = null) }
                refresh()
            }
        }
    }

    // ---- 0.10.0: open at a folder (Open in Drive), selection, move and copy ----

    /** The tab opened at [folder] from elsewhere ("Open in Drive"): the top, then that folder; Up goes to the top. */
    fun openAt(folder: Crumb) {
        val crumbs = if (folder.id == null) listOf(Crumb(null, "Drive")) else listOf(Crumb(null, "Drive"), folder)
        if (crumbs == _state.value.crumbs) { refresh(); return }
        _state.update { it.copy(crumbs = crumbs, items = emptyList(), fetchedAt = null, fromCache = false, error = null, selected = emptySet()) }
        openFromCacheThenRefresh()
    }

    fun toggleSelect(id: Long) { _state.update { it.copy(selected = if (id in it.selected) it.selected - id else it.selected + id) } }
    fun clearSelection() { _state.update { it.copy(selected = emptySet()) } }
    fun selectAll() { _state.update { it.copy(selected = it.items.map { i -> i.id }.toSet()) } }

    val canMove: Boolean get() = repo.canMove
    val canCopy: Boolean get() = repo.canCopy

    /**
     * Moves ([copy] false) or copies [ids] into [toId] named [toName]. A move that meets a name already there asks
     * (the [Clash]); the server's own sentences say what went and what did not; a refusal of the whole (a copy over the
     * quota: 507, too big: 413) is said in its words and nothing changes.
     */
    fun transfer(copy: Boolean, ids: List<Long>, toId: Long?, toName: String) {
        if (ids.isEmpty()) return
        val names = _state.value.items.associate { it.id to it.name }
        val what = if (ids.size == 1) (names[ids[0]] ?: "1 item") else "${ids.size} items"
        _state.update { it.copy(transfer = "${if (copy) "Copying" else "Moving"} $what to $toName", selected = emptySet(), error = null) }
        viewModelScope.launch {
            try {
                val r = if (copy) repo.copy(ids, toId) else repo.move(ids, toId)
                val clashes = if (copy) emptyList() else r.failed.filter { it.nameTaken }
                if (clashes.isEmpty()) notice(r.notice?.takeIf { it.isNotBlank() } ?: TransferWords.done(copy, r.count, toName))
                else {
                    val clashIds = clashes.mapNotNull { f -> ids.firstOrNull { names[it] == f.name } }
                    if (r.count > 0) notice(TransferWords.done(copy, r.count, toName))
                    _state.update { it.copy(clash = Clash(clashIds.ifEmpty { ids }, clashes.map { c -> c.name }, toId, toName)) }
                }
            } catch (e: Throwable) {
                val api = e as? hearth.android.core.api.ApiError
                if (!copy && api != null && api.status == 409 && ids.size == 1 && api.message?.contains("already something called", ignoreCase = true) == true)
                    _state.update { it.copy(clash = Clash(ids, listOf(names[ids[0]] ?: "it"), toId, toName)) }
                else notice(TransferWords.refused(copy, e.userMessage()))
            } finally {
                _state.update { it.copy(transfer = null) }
                refresh()
            }
        }
    }

    /** Keep both: the clashing items moved again, each taking the next free name ("a (2).jpg"). */
    fun keepBoth() {
        val c = _state.value.clash ?: return
        _state.update { it.copy(clash = null, transfer = "Moving ${if (c.ids.size == 1) c.names.firstOrNull() ?: "1 item" else "${c.ids.size} items"} to ${c.toName}") }
        viewModelScope.launch {
            try { val r = repo.move(c.ids, c.toId, rename = true); notice(r.notice?.takeIf { it.isNotBlank() } ?: TransferWords.done(false, r.count, c.toName)) }
            catch (e: Throwable) { notice(TransferWords.refused(false, e.userMessage())) }
            finally { _state.update { it.copy(transfer = null) }; refresh() }
        }
    }

    fun cancelClash() {
        val c = _state.value.clash ?: return
        _state.update { it.copy(clash = null) }
        notice(if (c.ids.size == 1) "${c.names.firstOrNull() ?: "It"} stayed where it was." else "${c.ids.size} items stayed where they were.")
    }

    /** Several rows to the trash, one after another. */
    fun trashSelected() {
        val ids = _state.value.selected.toList()
        if (ids.isEmpty()) return
        _state.update { it.copy(selected = emptySet()) }
        act {
            var n = 0
            for (id in ids) { runCatching { repo.trash(_state.value.folderId, id) }.onSuccess { n++ }.onFailure { e -> _state.update { it.copy(error = e.userMessage()) } } }
            notice(if (n == 1) "1 item moved to the trash." else "$n items moved to the trash.")
            refresh()
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }

    private fun notice(s: String) { _state.update { it.copy(notice = s) } }

    private fun act(busyId: Long? = null, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (busyId != null) _state.update { it.copy(busy = it.busy + busyId) }
            try { block() } catch (e: Throwable) { _state.update { it.copy(error = e.userMessage()) } }
            finally { if (busyId != null) _state.update { it.copy(busy = it.busy - busyId) } }
        }
    }

    companion object {
        /** "2 file(s) uploaded; 1 under a new name: a (2).jpg" -- the names the suite numbered said, never a silent rename. */
        fun uploadSentence(uploaded: Int, skipped: List<String>, renamed: List<String>): String = buildString {
            append(if (skipped.isEmpty()) "$uploaded file(s) uploaded" else "$uploaded uploaded; skipped: ${skipped.joinToString()}")
            if (renamed.isNotEmpty()) append("; ${renamed.size} under a new name (the name was taken): ${renamed.joinToString()}")
            append('.')
        }

        /** An UploadPart over a content Uri: its display name, type and size from the resolver. */
        fun partOf(resolver: ContentResolver, uri: Uri): UploadPart {
            var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
            var size = -1L
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { i -> c.getString(i)?.let { name = it } }
                        c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { i -> if (!c.isNull(i)) size = c.getLong(i) }
                    }
                }
            }
            val mime = resolver.getType(uri)
            return UploadPart(fileName = name, mimeType = mime, size = size) { resolver.openInputStream(uri) ?: throw IllegalStateException("cannot open $name") }
        }
    }
}
