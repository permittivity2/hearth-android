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
) {
    val folderId: Long? get() = crumbs.last().id
    val folderName: String get() = crumbs.last().name
}

data class UploadProgress(val done: Long, val total: Long, val files: Int) {
    val fraction: Float get() = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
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
            try {
                val (big, small) = parts.partition { repo.needsChunks(it) }
                for (p in big) {
                    if (!repo.hasChunkedUploads) { skipped += repo.tooBig(p); doneBefore += p.size; continue }
                    repo.uploadChunked(folderId, p) { done, _ -> _state.update { it.copy(upload = UploadProgress(doneBefore + done, total, parts.size)) } }
                    doneBefore += p.size
                    uploaded += 1
                }
                for (batch in DriveRepository.batches(small)) {
                    val r = repo.upload(folderId, batch) { done, _ -> _state.update { it.copy(upload = UploadProgress(doneBefore + done, total, parts.size)) } }
                    doneBefore += batch.sumOf { if (it.size > 0) it.size else 0L }
                    uploaded += r.uploaded
                    skipped += r.skipped.map { it.toString().trim('"') }
                }
                notice(if (skipped.isEmpty()) "$uploaded file(s) uploaded." else "$uploaded uploaded; skipped: ${skipped.joinToString()}")
            } catch (e: Throwable) {
                _state.update { it.copy(error = e.userMessage()) }
            } finally {
                _state.update { it.copy(upload = null) }
                refresh()
            }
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
