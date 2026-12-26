package hearth.android.feature.mail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.Downloader
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailMessage
import hearth.android.core.api.Mailbox
import hearth.android.core.api.SavedFile
import hearth.android.core.api.SendMailRequest
import hearth.android.core.api.userMessage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MailListState(
    val mailbox: String = "INBOX",
    val mailboxes: List<Mailbox> = emptyList(),
    val items: List<MailHeader> = emptyList(),
    val total: Long = 0,
    val next: Long? = null,
    val query: String = "",
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
) {
    val canLoadMore: Boolean get() = next != null && !loadingMore && !loading
    val current: Mailbox? get() = mailboxes.firstOrNull { it.name == mailbox }
}

class MailListViewModel(private val repo: MailRepository, initialMailbox: String = "INBOX") : ViewModel() {
    private val _state = MutableStateFlow(MailListState(mailbox = initialMailbox))
    val state: StateFlow<MailListState> = _state.asStateFlow()
    private var loadJob: Job? = null

    init { refresh() }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            val boxes = runCatching { repo.mailboxes() }
            val page = runCatching { repo.page(_state.value.mailbox, q = _state.value.query) }
            _state.update {
                it.copy(
                    loading = false,
                    mailboxes = boxes.getOrDefault(it.mailboxes),
                    items = page.getOrNull()?.items ?: emptyList(),
                    total = page.getOrNull()?.total ?: 0,
                    next = page.getOrNull()?.next,
                    error = (page.exceptionOrNull() ?: boxes.exceptionOrNull())?.userMessage(),
                )
            }
        }
    }

    fun loadMore() {
        val s = _state.value
        val before = s.next ?: return
        if (s.loadingMore) return
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            runCatching { repo.page(s.mailbox, before = before, q = s.query) }
                .onSuccess { page -> _state.update { it.copy(loadingMore = false, items = it.items + page.items, next = page.next) } }
                .onFailure { e -> _state.update { it.copy(loadingMore = false, error = e.userMessage()) } }
        }
    }

    fun openMailbox(name: String) {
        if (name == _state.value.mailbox) return
        _state.update { it.copy(mailbox = name, items = emptyList(), next = null, query = "") }
        refresh()
    }

    fun search(q: String) {
        _state.update { it.copy(query = q) }
        refresh()
    }

    /** The list's own view of a change made on the message screen. */
    fun applyFlags(uid: Long, seen: Boolean? = null, flagged: Boolean? = null) {
        _state.update { s -> s.copy(items = s.items.map { h -> if (h.uid == uid) h.copy(flags = h.flags.copy(seen = seen ?: h.flags.seen, flagged = flagged ?: h.flags.flagged)) else h }) }
    }

    fun removed(uid: Long) { _state.update { s -> s.copy(items = s.items.filterNot { it.uid == uid }, total = (s.total - 1).coerceAtLeast(0)) } }

    fun toggleFlag(header: MailHeader) {
        val want = !header.flags.flagged
        applyFlags(header.uid, flagged = want)
        viewModelScope.launch {
            runCatching { repo.flag(_state.value.mailbox, header.uid, want) }.onFailure { e -> applyFlags(header.uid, flagged = !want); _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun trash(header: MailHeader) {
        val mailbox = _state.value.mailbox
        viewModelScope.launch {
            runCatching { repo.trash(mailbox, header.uid) }
                .onSuccess { r -> removed(header.uid); _state.update { it.copy(notice = if (r.deleted) "Deleted" else "Moved to ${r.to ?: "Trash"}") } }
                .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }
}

data class MessageState(
    val message: MailMessage? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val notice: String? = null,
    val saving: Set<Int> = emptySet(),
    val gone: Boolean = false,
    val mailboxes: List<Mailbox> = emptyList(),
)

class MessageViewModel(private val repo: MailRepository, private val mailbox: String, private val uid: Long, private val downloader: Downloader) : ViewModel() {
    private val _state = MutableStateFlow(MessageState())
    val state: StateFlow<MessageState> = _state.asStateFlow()

    init { load() }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            runCatching { repo.read(mailbox, uid) }
                .onSuccess { m ->
                    _state.update { it.copy(message = m, loading = false) }
                    if (!m.flags.seen) runCatching { repo.markSeen(mailbox, uid) }.onSuccess { _state.update { s -> s.copy(message = s.message?.copy(flags = s.message.flags.copy(seen = true))) } }
                }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
            runCatching { repo.mailboxes() }.onSuccess { boxes -> _state.update { it.copy(mailboxes = boxes) } }
        }
    }

    fun toggleFlag() {
        val m = _state.value.message ?: return
        val want = !m.flags.flagged
        _state.update { it.copy(message = m.copy(flags = m.flags.copy(flagged = want))) }
        viewModelScope.launch { runCatching { repo.flag(mailbox, uid, want) }.onFailure { e -> _state.update { it.copy(message = m, error = e.userMessage()) } } }
    }

    fun markUnread() {
        viewModelScope.launch {
            runCatching { repo.markSeen(mailbox, uid, false) }
                .onSuccess { _state.update { s -> s.copy(message = s.message?.copy(flags = s.message.flags.copy(seen = false)), notice = "Marked unread") } }
                .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun moveTo(folder: String) {
        viewModelScope.launch {
            runCatching { repo.move(mailbox, uid, folder) }
                .onSuccess { _state.update { it.copy(gone = true, notice = "Moved to $folder") } }
                .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun trash() {
        viewModelScope.launch {
            runCatching { repo.trash(mailbox, uid) }
                .onSuccess { r -> _state.update { it.copy(gone = true, notice = if (r.deleted) "Deleted" else "Moved to ${r.to ?: "Trash"}") } }
                .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
        }
    }

    fun save(attachment: MailAttachment, onSaved: (SavedFile) -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(saving = it.saving + attachment.index) }
            runCatching { repo.saveAttachment(mailbox, uid, attachment, downloader) }
                .onSuccess { f -> _state.update { it.copy(saving = it.saving - attachment.index, notice = "Saved ${f.displayName} to Downloads/Hearth") }; onSaved(f) }
                .onFailure { e -> _state.update { it.copy(saving = it.saving - attachment.index, error = e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }
}

/** What a compose screen starts from. */
data class ComposeSeed(val to: String = "", val cc: String = "", val subject: String = "", val text: String = "", val inReplyTo: String? = null) {
    companion object {
        fun reply(m: MailMessage, all: Boolean = false): ComposeSeed {
            val to = m.replyTo ?: m.fromAddress ?: MailRepository.addressOf(m.from) ?: ""
            val cc = if (all) listOfNotNull(m.to, m.cc).joinToString(", ") else ""
            return ComposeSeed(to = to, cc = cc, subject = MailRepository.replySubject(m.subject), text = MailRepository.quoted(m), inReplyTo = m.messageId)
        }
        fun forward(m: MailMessage): ComposeSeed = ComposeSeed(subject = MailRepository.forwardSubject(m.subject), text = MailRepository.forwarded(m))
    }
}

data class ComposeState(val sending: Boolean = false, val error: String? = null, val sent: Boolean = false)

class ComposeViewModel(private val repo: MailRepository) : ViewModel() {
    private val _state = MutableStateFlow(ComposeState())
    val state: StateFlow<ComposeState> = _state.asStateFlow()
    val takesAttachments: Boolean get() = repo.sendTakesAttachments()

    fun send(to: String, cc: String, bcc: String, subject: String, text: String, inReplyTo: String?) {
        val recipients = MailRepository.splitAddresses(to)
        if (recipients.isEmpty()) { _state.update { it.copy(error = "Give at least one recipient.") }; return }
        viewModelScope.launch {
            _state.update { it.copy(sending = true, error = null) }
            runCatching { repo.send(SendMailRequest(to = recipients, cc = MailRepository.splitAddresses(cc), bcc = MailRepository.splitAddresses(bcc), subject = subject, text = text, inReplyTo = inReplyTo)) }
                .onSuccess { _state.update { it.copy(sending = false, sent = true) } }
                .onFailure { e -> _state.update { it.copy(sending = false, error = e.userMessage()) } }
        }
    }
}
