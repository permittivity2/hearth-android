package hearth.android.feature.mail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.Downloader
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailMessage
import hearth.android.core.api.MailSearchHit
import hearth.android.core.api.Mailbox
import hearth.android.core.api.SavedFile
import hearth.android.core.api.userMessage
import hearth.android.core.cache.OutboxEntity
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
    /** The one-box search's hits when the suite has `search` and a query is set; the list shows these instead. */
    val hits: List<MailSearchHit>? = null,
    val hitsTotal: Long = 0,
    val hitsNote: String? = null,
    /** Nothing shown yet and the suite being asked. */
    val loading: Boolean = false,
    /** The suite being asked while the cache (or the last answer) shows. */
    val refreshing: Boolean = false,
    val loadingMore: Boolean = false,
    /** When what shows was fetched (epoch millis); null before the first answer. */
    val fetchedAt: Long? = null,
    /** True while the rows are the phone's copy and no answer has come since the screen opened. */
    val fromCache: Boolean = false,
    val error: String? = null,
    val notice: String? = null,
    val outboxPending: Int = 0,
    /** The rows picked by a long press and taps; the bar acts on them. */
    val selected: Set<Long> = emptySet(),
    /** Moves and deletions said at once and not yet confirmed by the suite (MailLive). */
    val pending: Map<Long, PendingRemoval> = emptyMap(),
) {
    val selecting: Boolean get() = selected.isNotEmpty()
    val canLoadMore: Boolean get() = next != null && !loadingMore && !loading && hits == null
    val current: Mailbox? get() = mailboxes.firstOrNull { it.name == mailbox }
    val searching: Boolean get() = query.isNotBlank()
}

class MailListViewModel(private val repo: MailRepository, initialMailbox: String = "INBOX") : ViewModel() {
    private val _state = MutableStateFlow(MailListState(mailbox = initialMailbox))
    val state: StateFlow<MailListState> = _state.asStateFlow()
    private var loadJob: Job? = null

    init {
        viewModelScope.launch { repo.cache.outboxWatch().collect { rows -> _state.update { it.copy(outboxPending = rows.count { r -> !r.isSent }) } } }
        viewModelScope.launch { repo.live.events.collect { e -> _state.update { it.applyEvent(e) } } }
        openFromCacheThenRefresh()
    }

    /** The cache first, at once; then the suite. */
    private fun openFromCacheThenRefresh() {
        viewModelScope.launch {
            val boxes = repo.cachedMailboxes()
            val page = repo.cachedHeaders(_state.value.mailbox)
            if (boxes != null || page != null) _state.update {
                it.copy(mailboxes = boxes?.items ?: it.mailboxes, items = page?.items?.let { p -> it.withoutPending(p) } ?: it.items, total = (page?.items?.size ?: 0).toLong(), fetchedAt = page?.fetchedAt ?: boxes?.fetchedAt, fromCache = page != null)
            }
            refresh()
        }
    }

    fun refresh() {
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val s0 = _state.value
            if (s0.searching && repo.hasSearch) { runSearch(s0.query); return@launch }
            _state.update { it.copy(loading = it.items.isEmpty(), refreshing = it.items.isNotEmpty(), error = null, hits = null) }
            val boxes = runCatching { repo.mailboxes() }
            val page = runCatching { repo.page(_state.value.mailbox, q = _state.value.query) }
            _state.update {
                val ok = page.isSuccess
                it.copy(
                    loading = false, refreshing = false,
                    mailboxes = boxes.getOrDefault(it.mailboxes),
                    items = page.getOrNull()?.items?.let { p -> it.withoutPending(p) } ?: it.items,
                    total = page.getOrNull()?.total ?: it.total,
                    next = page.getOrNull()?.next ?: it.next.takeIf { _ -> !ok },
                    fetchedAt = if (ok) System.currentTimeMillis() else it.fetchedAt,
                    fromCache = if (ok) false else it.fromCache,
                    error = (page.exceptionOrNull() ?: boxes.exceptionOrNull())?.userMessage(),
                )
            }
        }
    }

    /** The suite's one-box search over all folders; when it has no mail source (or breaks), the folder's own search instead. */
    private suspend fun runSearch(q: String) {
        _state.update { it.copy(loading = it.hits == null, refreshing = it.hits != null, error = null) }
        val r = runCatching { repo.searchMail(q) }.getOrElse { e -> folderSearch(q, because = e.userMessage()); return }
        val problem = r.error
        if (r.hits.isEmpty() && problem != null) { folderSearch(q, because = problem); return }
        _state.update { it.copy(loading = false, refreshing = false, hits = r.hits, hitsTotal = r.total, hitsNote = listOfNotNull(r.error, r.note).joinToString(". ").ifBlank { null }, next = null, fetchedAt = System.currentTimeMillis(), fromCache = false) }
    }

    private suspend fun folderSearch(q: String, because: String) {
        runCatching { repo.page(_state.value.mailbox, q = q) }
            .onSuccess { page -> _state.update { it.copy(loading = false, refreshing = false, hits = null, items = page.items, total = page.total, next = page.next, fetchedAt = System.currentTimeMillis(), fromCache = false, notice = "Searched ${it.mailbox} only: $because") } }
            .onFailure { e -> _state.update { it.copy(loading = false, refreshing = false, error = e.userMessage()) } }
    }

    /** The screen came back (from a message, the compose screen, the outbox): ask again, unless the first load is still on. */
    fun resumed() {
        val s = _state.value
        if (s.loading || s.refreshing || s.fetchedAt == null) return
        refresh()
    }

    fun loadMore() {
        val s = _state.value
        val before = s.next ?: return
        if (s.loadingMore || s.hits != null) return
        viewModelScope.launch {
            _state.update { it.copy(loadingMore = true) }
            runCatching { repo.page(s.mailbox, before = before, q = s.query) }
                .onSuccess { page -> _state.update { it.copy(loadingMore = false, items = it.items + it.withoutPending(page.items).filter { p -> it.items.none { h -> h.uid == p.uid } }, next = page.next) } }
                .onFailure { e -> _state.update { it.copy(loadingMore = false, error = e.userMessage()) } }
        }
    }

    fun openMailbox(name: String) {
        if (name == _state.value.mailbox) return
        _state.update { it.copy(mailbox = name, items = emptyList(), next = null, query = "", hits = null, fetchedAt = null, fromCache = false, error = null, selected = emptySet()) }
        openFromCacheThenRefresh()
    }

    fun search(q: String) {
        _state.update { it.copy(query = q, hits = if (q.isBlank()) null else it.hits) }
        if (q.isBlank()) openFromCacheThenRefresh() else refresh()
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

    fun trash(header: MailHeader) = trashAll(listOf(header))
    fun archive(header: MailHeader) = archiveAll(listOf(header))

    // ---- selection: a long press starts it, taps add and take away; the bar acts on the rows picked ----

    fun select(uid: Long) { _state.update { it.toggleSelected(uid) } }
    fun clearSelection() { _state.update { it.clearSelection() } }

    fun markSelected(seen: Boolean) {
        val s = _state.value
        val rows = s.selectedHeaders()
        _state.update { it.clearSelection() }
        repo.setSeen(s.mailbox, rows.associate { it.uid to it.flags.seen }, seen)
    }
    fun archiveSelected() { archiveAll(_state.value.selectedHeaders()); clearSelection() }
    fun trashSelected() { trashAll(_state.value.selectedHeaders()); clearSelection() }

    private fun archiveAll(rows: List<MailHeader>) {
        val s = _state.value
        val to = archiveFolder(s.mailboxes)
        if (to == s.mailbox) { _state.update { it.copy(notice = "Already in $to") }; return }
        repo.moveAway(s.mailbox, rows.map { it.uid }.toSet(), rows.count { !it.flags.seen }, to, done = "Archived")
    }
    private fun trashAll(rows: List<MailHeader>) {
        val s = _state.value
        repo.trashAway(s.mailbox, rows.map { it.uid }.toSet(), rows.count { !it.flags.seen }, s.mailboxes)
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
    /** What a reply's From is chosen by: the suite's list once asked, the account's own address and domain before. */
    val rules: FromRules = FromRules.NONE,
) {
    /** A draft: the screen offers to go on writing it. */
    val isDraft: Boolean get() = message?.flags?.draft == true ||
        mailboxes.firstOrNull { it.name == message?.mailbox }?.role.equals("drafts", ignoreCase = true) ||
        message?.mailbox.equals("Drafts", ignoreCase = true)
}

class MessageViewModel(private val repo: MailRepository, private val mailbox: String, private val uid: Long, private val downloader: Downloader) : ViewModel() {
    private val _state = MutableStateFlow(MessageState(rules = FromRules.of(repo.identities.current, repo.account())))
    val state: StateFlow<MessageState> = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch { val r = repo.fromRules(); _state.update { it.copy(rules = r) } }
    }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            runCatching { repo.read(mailbox, uid) }
                .onSuccess { m ->
                    _state.update { it.copy(message = m, loading = false) }
                    // read: the list and its badge change at once; the suite is told after (and the change undone if it refuses)
                    if (!m.flags.seen) { repo.setSeen(mailbox, mapOf(uid to false), true); _state.update { s -> s.copy(message = s.message?.copy(flags = s.message.flags.copy(seen = true))) } }
                }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
            val boxes = repo.cachedMailboxes()?.items?.takeIf { it.isNotEmpty() } ?: runCatching { repo.mailboxes() }.getOrNull()
            boxes?.let { b -> _state.update { it.copy(mailboxes = b) } }
        }
    }

    fun toggleFlag() {
        val m = _state.value.message ?: return
        val want = !m.flags.flagged
        _state.update { it.copy(message = m.copy(flags = m.flags.copy(flagged = want))) }
        viewModelScope.launch { runCatching { repo.flag(mailbox, uid, want) }.onFailure { e -> _state.update { it.copy(message = m, error = e.userMessage()) } } }
    }

    fun markUnread() {
        val m = _state.value.message ?: return
        repo.setSeen(mailbox, mapOf(uid to m.flags.seen), false)
        _state.update { s -> s.copy(message = s.message?.copy(flags = s.message.flags.copy(seen = false)), notice = "Marked unread") }
    }

    /** Gone from the list at once and the screen closes; the suite confirms after, or the message comes back with why. */
    fun moveTo(folder: String) {
        val m = _state.value.message ?: return
        repo.moveAway(mailbox, setOf(uid), if (m.flags.seen) 0 else 1, folder)
        _state.update { it.copy(gone = true) }
    }

    fun archive() {
        val to = archiveFolder(_state.value.mailboxes)
        if (to == mailbox) { _state.update { it.copy(notice = "Already in $to") }; return }
        val m = _state.value.message ?: return
        repo.moveAway(mailbox, setOf(uid), if (m.flags.seen) 0 else 1, to, done = "Archived")
        _state.update { it.copy(gone = true) }
    }

    fun trash() {
        val m = _state.value.message
        repo.trashAway(mailbox, setOf(uid), if (m == null || m.flags.seen) 0 else 1, _state.value.mailboxes)
        _state.update { it.copy(gone = true) }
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

/**
 * What a compose screen starts from. [from] is the From it opens with (null: the account's own address once known);
 * [draftUid] the draft it was opened from, saved over and deleted once the message is queued.
 */
data class ComposeSeed(
    val to: String = "", val cc: String = "", val subject: String = "", val text: String = "", val inReplyTo: String? = null,
    val from: String? = null, val draftUid: Long? = null, val bcc: String = "",
    /** The [from] was picked by the person before (an outbox row opened again): it stays chosen. */
    val fromChosen: Boolean = false,
) {
    companion object {
        /**
         * A reply leaves from the suite's `reply_from` (hearthd 0.119.0: the masked address the message came to) when it
         * says one; else from the address the message came to when that is the account's ([FromRules]); else the default.
         */
        fun reply(m: MailMessage, all: Boolean = false, rules: FromRules = FromRules.NONE): ComposeSeed {
            val to = m.replyTo?.takeIf { it.isNotBlank() } ?: m.fromAddress ?: MailRepository.addressOf(m.from) ?: ""
            val cc = if (all) ReplyFrom.replyAllCc(m, to, rules) else ""
            return ComposeSeed(to = to, cc = cc, subject = MailRepository.replySubject(m.subject), text = MailRepository.quoted(m), inReplyTo = m.messageId, from = ReplyFrom.replyFrom(m, rules))
        }
        fun forward(m: MailMessage, rules: FromRules = FromRules.NONE): ComposeSeed =
            ComposeSeed(subject = MailRepository.forwardSubject(m.subject), text = MailRepository.forwarded(m), from = ReplyFrom.replyFrom(m, rules))
        /** A draft opened to go on writing: its fields, its From, and its uid to save over. */
        fun draft(m: MailMessage): ComposeSeed = ComposeSeed(
            to = m.to.orEmpty(), cc = m.cc.orEmpty(), subject = m.subject.orEmpty(), text = m.text.orEmpty(), inReplyTo = m.inReplyTo,
            from = m.fromAddress ?: MailRepository.addressOf(m.from), draftUid = m.uid,
        )
        /** A message the outbox could not send, opened again to fix (its From, say): attachments are not carried. */
        fun outbox(item: OutboxItem): ComposeSeed = ComposeSeed(
            to = item.to.joinToString(", "), cc = item.cc.joinToString(", "), bcc = item.bcc.joinToString(", "), subject = item.subject, text = item.text,
            inReplyTo = item.inReplyTo, from = item.from, fromChosen = item.fromChosen,
        )
    }
}

/** A drive file attached to a message being written. */
data class DriveAttachment(val id: Long, val name: String, val size: Long? = null)

data class ComposeState(
    val queuing: Boolean = false,
    val error: String? = null,
    /** The outbox row's id once the message is queued; the screen closes on it. */
    val queuedId: Long? = null,
    val attachments: List<OutboxAttachment> = emptyList(),
    val driveFiles: List<DriveAttachment> = emptyList(),
    /** The From this message leaves from; null until the account's own address is known (the suite then picks). */
    val from: String? = null,
    /**
     * The person picked [from] in the menu (or typed it): sent as `from_chosen: true`, so the suite keeps it even when
     * its reply identity would answer from another address. False while [from] is only the menu's default.
     */
    val fromChosen: Boolean = false,
    val rules: FromRules = FromRules.NONE,
    /** The From menu's rows (the suite's list), and whether it is being asked. */
    val choices: List<FromChoice> = emptyList(),
    val choicesLoading: Boolean = false,
    val choicesError: String? = null,
    /** The draft this message is saved as (mail-draft-save's uid), saved over on the next save. */
    val draftUid: Long? = null,
    val savingDraft: Boolean = false,
    val notice: String? = null,
    /** The draft was saved and the screen may close (Save draft from the discard question). */
    val closeAfterSave: Boolean = false,
) {
    val attachmentBytes: Long get() = attachments.sumOf { if (it.size > 0) it.size else 0L }
}

/**
 * Writing a message: Send puts it in the outbox (Room) and asks for a send run; the row is sent at once when the
 * network is there and waits otherwise. The screen never blocks on the server. The From starts as the seed says (a
 * reply: the address the message came to) and may be picked from the suite's list or typed; it is this message's
 * alone -- kept with its draft and its outbox row, never remembered for the next message.
 */
class ComposeViewModel(private val repo: MailRepository, private val onQueued: () -> Unit, seed: ComposeSeed = ComposeSeed()) : ViewModel() {
    private val _state = MutableStateFlow(ComposeState(
        from = seed.from ?: FromRules.of(repo.identities.current, repo.account()).own, draftUid = seed.draftUid, fromChosen = seed.fromChosen,
        rules = FromRules.of(repo.identities.current, repo.account()),
        choices = FromChoice.of(repo.identities.current, repo.account(), seed.from),
    ))
    val state: StateFlow<ComposeState> = _state.asStateFlow()
    val takesAttachments: Boolean get() = repo.sendTakesAttachments()
    val keepsDrafts: Boolean get() = repo.hasDrafts
    private val seedFrom = seed.from

    init { loadChoices(refresh = false) }

    /** Asks the suite for the From menu (once per account unless [refresh]). */
    fun loadChoices(refresh: Boolean = true) {
        viewModelScope.launch {
            _state.update { it.copy(choicesLoading = true) }
            val ids = repo.identities.get(refresh)
            val rules = FromRules.of(ids, repo.account())
            _state.update { s ->
                s.copy(choicesLoading = false, choicesError = if (ids == null) repo.identities.error else null, rules = rules,
                    from = s.from ?: rules.own, choices = FromChoice.of(ids, repo.account(), s.from ?: seedFrom))
            }
        }
    }

    /** A From picked (or typed) by the person: it is sent as chosen. */
    fun chooseFrom(address: String) { _state.update { it.copy(from = address.trim(), fromChosen = true, error = null) } }

    /**
     * A typed From: any address at the account's own domain or at a catch-all domain of its, or one the suite lists.
     * Answers the refusal in the suite's words (its `rule`), or null when taken. Without the suite's list (an older
     * suite, no connection) the address is taken and the suite judges it at sending.
     */
    fun useTyped(address: String): String? {
        val a = MailRepository.addressOf(address)?.trim().orEmpty()
        if (!FromRules.looksLikeAddress(a)) return "Type a whole address, like name@example.com."
        val rules = _state.value.rules
        if (rules.fromSuite && !rules.allows(a)) return rules.refusal(a)
        chooseFrom(a)
        return null
    }

    fun addAttachments(files: List<OutboxAttachment>) {
        _state.update { s -> s.copy(attachments = s.attachments + files.filter { f -> s.attachments.none { it.uri == f.uri } }) }
        val total = _state.value.attachmentBytes
        if (total > ATTACHMENT_LIMIT) _state.update { it.copy(error = "The attachments add up to ${total / (1024 * 1024)} MB; the suite takes $ATTACHMENT_LIMIT_MB MB in one message.") }
    }
    fun removeAttachment(uri: String) { _state.update { s -> s.copy(attachments = s.attachments.filterNot { it.uri == uri }, error = null) } }
    fun addDriveFile(file: DriveAttachment) { _state.update { s -> s.copy(driveFiles = if (s.driveFiles.any { it.id == file.id }) s.driveFiles else s.driveFiles + file) } }
    fun removeDriveFile(id: Long) { _state.update { s -> s.copy(driveFiles = s.driveFiles.filterNot { it.id == id }) } }

    fun send(to: String, cc: String, bcc: String, subject: String, text: String, inReplyTo: String?) {
        val recipients = MailRepository.splitAddresses(to)
        if (recipients.isEmpty()) { _state.update { it.copy(error = "Give at least one recipient.") }; return }
        val s = _state.value
        if (s.attachmentBytes > ATTACHMENT_LIMIT) { _state.update { it.copy(error = "The attachments are over $ATTACHMENT_LIMIT_MB MB; remove one.") }; return }
        viewModelScope.launch {
            _state.update { it.copy(queuing = true, error = null) }
            runCatching {
                repo.cache.outboxAdd(OutboxItem(to = recipients, cc = MailRepository.splitAddresses(cc), bcc = MailRepository.splitAddresses(bcc), subject = subject, text = text, inReplyTo = inReplyTo,
                    from = s.from, fromChosen = s.fromChosen, attachments = s.attachments, driveIds = s.driveFiles.map { it.id }))
            }
                .onSuccess { id ->
                    onQueued()
                    // the message is in the outbox with every field: the draft it was written as is no longer needed
                    s.draftUid?.let { uid -> repo.live.launch { runCatching { repo.deleteDraft(uid) } } }
                    _state.update { it.copy(queuing = false, queuedId = id) }
                }
                .onFailure { e -> _state.update { it.copy(queuing = false, error = e.userMessage()) } }
        }
    }

    /** Saves the message to the Drafts folder with its From (over the draft saved before); the suite's sentence on a refusal. */
    fun saveDraft(to: String, cc: String, bcc: String, subject: String, text: String, inReplyTo: String?, close: Boolean = false) {
        val s = _state.value
        if (s.savingDraft) return
        viewModelScope.launch {
            _state.update { it.copy(savingDraft = true, error = null) }
            runCatching {
                repo.saveDraft(hearth.android.core.api.DraftSaveRequest(uid = s.draftUid, to = MailRepository.splitAddresses(to), cc = MailRepository.splitAddresses(cc), bcc = MailRepository.splitAddresses(bcc),
                    subject = subject, text = text, from = s.from, inReplyTo = inReplyTo, fromChosen = if (s.from != null) s.fromChosen else null))
            }
                .onSuccess { r -> _state.update { it.copy(savingDraft = false, draftUid = r.uid.takeIf { u -> u > 0 } ?: it.draftUid, notice = "Saved to ${r.mailbox ?: "Drafts"}", closeAfterSave = close) } }
                .onFailure { e -> _state.update { it.copy(savingDraft = false, error = e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }

    companion object {
        const val ATTACHMENT_LIMIT_MB = 25L
        const val ATTACHMENT_LIMIT = ATTACHMENT_LIMIT_MB * 1024 * 1024
    }
}

data class OutboxState(val items: List<OutboxItem> = emptyList(), val notice: String? = null)

/** The outbox: what waits, what failed and why, what went (until it is forgotten a day later). */
class OutboxViewModel(private val repo: MailRepository, private val onRetry: () -> Unit) : ViewModel() {
    private val _state = MutableStateFlow(OutboxState())
    val state: StateFlow<OutboxState> = _state.asStateFlow()

    init {
        viewModelScope.launch { runCatching { repo.cache.outboxForgetSentBefore(System.currentTimeMillis() - 24 * 3600 * 1000) } }
        viewModelScope.launch { repo.cache.outboxWatch().collect { rows -> _state.update { it.copy(items = rows) } } }
    }

    fun retry(item: OutboxItem) {
        viewModelScope.launch { repo.cache.outboxSetState(item.id, OutboxEntity.QUEUED, null); onRetry() }
    }
    fun retryAll() {
        viewModelScope.launch { _state.value.items.filter { it.isFailed }.forEach { repo.cache.outboxSetState(it.id, OutboxEntity.QUEUED, null) }; onRetry() }
    }
    fun discard(item: OutboxItem) { viewModelScope.launch { repo.cache.outboxRemove(item.id); _state.update { it.copy(notice = "Discarded") } } }
    fun clearNotice() { _state.update { it.copy(notice = null) } }
}
