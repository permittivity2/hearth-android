package hearth.android.feature.mail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.userMessage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * View source (0.14.0): the message as stored (mail-raw), or one part of it (mail-part: an attached message, a text
 * part), streamed into the app's cache first -- a large message never sits in memory -- then the first [PREVIEW] bytes
 * shown, "Show all" up to [SHOW_ALL] (the file itself goes whole to Save and Share). A whole message is checked
 * against the suite's `X-Hearth-Sha256`.
 */
data class SourceState(
    val loading: Boolean = true,
    val done: Long = 0,
    val total: Long = -1,
    val file: File? = null,
    val name: String = "message.eml",
    val type: String = "message/rfc822",
    val text: String = "",
    val more: Boolean = false,
    val showingAll: Boolean = false,
    /** null: nothing to compare (a part, an older suite); true: the bytes match the suite's SHA-256. */
    val verified: Boolean? = null,
    val sha256: String? = null,
    /** An attached message's own From/To/Subject/Date (a message/rfc822 part). */
    val summary: List<Pair<String, String>> = emptyList(),
    /** An attached message read by the app (MiniMime): its text and its own parts. */
    val innerText: String? = null,
    val innerParts: List<InnerPart> = emptyList(),
    val error: String? = null,
    val notice: String? = null,
)

class SourceViewModel(
    private val repo: MailRepository,
    private val mailbox: String,
    private val uid: Long,
    /** null: the whole message; else a part's id (an attached message or a text part). */
    private val partId: String?,
    private val cacheDir: File,
    name: String,
    private val partType: String?,
) : ViewModel() {
    private val _state = MutableStateFlow(SourceState(name = name, type = partType?.takeIf { partId != null } ?: "message/rfc822"))
    val state: StateFlow<SourceState> = _state.asStateFlow()

    init { load() }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null, done = 0, total = -1) }
            runCatching {
                withContext(Dispatchers.IO) {
                    val f = WholeMessageFiles.source(cacheDir, mailbox, uid, partId, _state.value.name).also { it.parentFile?.mkdirs() }
                    val tmp = File(f.parentFile, f.name + ".part")
                    var expected: String? = null
                    val actual: String
                    tmp.outputStream().buffered().use { raw ->
                        val out = WholeMessage.Sha256Stream(raw)
                        val progress: hearth.android.core.api.Progress = { d, t -> _state.update { s -> s.copy(done = d, total = t) } }
                        val info = if (partId == null) repo.rawMessage(mailbox, uid, out, progress)
                            else repo.partBytes(mailbox, uid, partId, out, utf8 = isTextPart(), progress = progress)
                        expected = info.sha256
                        out.flush()
                        actual = out.hex()
                    }
                    val ok = WholeMessage.verified(expected, actual)
                    if (ok == false) { tmp.delete(); throw IOException("the download does not match the suite's checksum (SHA-256); try again") }
                    if (f.exists()) f.delete()
                    if (!tmp.renameTo(f)) throw IOException("could not keep ${f.name}")
                    val (text, more) = WholeMessage.preview(f, PREVIEW)
                    val summary = if (partId != null && isMessage()) WholeMessage.summary(text) else emptyList()
                    // an attached message: the app reads it (its text, its parts) when it is not too big to hold
                    var innerText: String? = null; var innerParts: List<InnerPart> = emptyList()
                    if (partId != null && isMessage() && f.length() <= INNER_MAX) runCatching {
                        val root = MiniMime.parse(f.readBytes())
                        val body = MiniMime.bodyText(root)
                        innerText = body?.second
                        innerParts = MiniMime.leaves(root).filter { it !== body?.first }.map { n -> InnerPart(n.path, MiniMime.fileName(n), n.type, n.decoded().size.toLong(), n) }
                    }
                    SourceState(loading = false, file = f, name = f.name, type = _state.value.type, text = text, more = more, verified = ok, sha256 = actual,
                        summary = summary, innerText = innerText, innerParts = innerParts, done = f.length(), total = f.length())
                }
            }.onSuccess { s -> _state.value = s }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    private fun isMessage(): Boolean = partType?.lowercase()?.let { it.startsWith("message/rfc822") || it.startsWith("message/global") } ?: true
    private fun isTextPart(): Boolean = partType?.lowercase()?.startsWith("text/") == true

    /** Show all: up to [SHOW_ALL] bytes as text; past that the file is for Save and Share. */
    fun showAll() {
        val f = _state.value.file ?: return
        viewModelScope.launch {
            val (text, more) = withContext(Dispatchers.IO) { WholeMessage.preview(f, SHOW_ALL) }
            _state.update { it.copy(text = text, more = more, showingAll = true, notice = if (more) "The first ${SHOW_ALL / (1024 * 1024)} MB are shown; Save or Share has all of it." else null) }
        }
    }

    /** Save .eml: the cached file copied into the document the person picked. */
    fun saveTo(open: () -> java.io.OutputStream?) {
        val f = _state.value.file ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { (open() ?: throw IOException("the place picked cannot be written")).use { out -> f.inputStream().use { it.copyTo(out) } } } }
                .onSuccess { _state.update { it.copy(notice = "Saved ${f.name}") } }
                .onFailure { e -> _state.update { it.copy(error = "Not saved: " + e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }

    /** One part of an attached message as a file in the cache (beside the message), for Open with and Save. */
    fun innerFile(p: InnerPart, onReady: (File) -> Unit) {
        val dir = _state.value.file?.parentFile ?: return
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { File(File(File(dir, "inner"), p.path), p.name).also { it.parentFile?.mkdirs(); it.writeBytes(p.node.decoded()) } } }
                .onSuccess(onReady).onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    /** Save (an inner part): its bytes into the document the person picked. */
    fun saveInner(p: InnerPart, open: () -> java.io.OutputStream?) {
        viewModelScope.launch {
            runCatching { withContext(Dispatchers.IO) { (open() ?: throw IOException("the place picked cannot be written")).use { it.write(p.node.decoded()) } } }
                .onSuccess { _state.update { it.copy(notice = "Saved ${p.name}") } }
                .onFailure { e -> _state.update { it.copy(error = "Not saved: " + e.userMessage()) } }
        }
    }

    companion object {
        const val PREVIEW = 64 * 1024
        const val SHOW_ALL = 4 * 1024 * 1024
        /** An attached message the app reads itself: at most 16 MB. */
        const val INNER_MAX = 16L * 1024 * 1024
    }
}

/** A part of an attached message, read by the app. */
data class InnerPart(val path: String, val name: String, val type: String, val size: Long, val node: MiniMime.Node)
