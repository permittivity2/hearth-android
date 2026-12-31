package hearth.android.feature.mail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.CalendarSuggestion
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
    /**
     * The All | Unread filter (0.9.0), kept per folder and account. Since hearthd 0.122.0 the suite lists the unread
     * ones itself (`unseen=1`, [serverUnread]); before, the phone filters what it has: the loaded pages and its copy.
     */
    val unreadOnly: Boolean = false,
    /** The rows are the suite's unread list (mail-list unseen=1), paged as usual. */
    val serverUnread: Boolean = false,
    /** Rows read while the Unread filter is on (opened from it): they stay until the filter or the folder changes. */
    val keptRead: Set<Long> = emptySet(),
    /** The row whose long-press menu is open (0.9.0), and the suite's calendar proposal for it once asked. */
    val menuFor: Long? = null,
    val menuSuggestion: CalendarSuggestion? = null,
    /** A note just made from a message: the snackbar offers to open it. */
    val noteMade: Long? = null,
    /** A message being read for a note or an event ("Reading the message"). */
    val working: Boolean = false,
    /** Per folder, the uids moved or deleted from it and confirmed by the suite: an answer asked before never shows them again. */
    val gone: Map<String, Set<Long>> = emptyMap(),
    /** The move just confirmed, offered back by the snackbar's Undo (0.11.0). */
    val undo: UndoOffer? = null,
    /** A row an Undo put back: the list scrolls to it once. */
    val restored: Long? = null,
    /** A read/unread or star change made by a swipe (0.12.0), offered back by the snackbar's Undo. */
    val flip: FlipUndo? = null,
) {
    /** The rows the list shows: every row, or under Unread the unread ones (and those just read from here). */
    val shown: List<MailHeader> get() = if (unreadOnly && hits == null) items.filter { !it.flags.seen || it.uid in keptRead } else items
    /** Under Unread, older pages are asked for by themselves until this many rows are on the phone; then a button. */
    val autoLoadsMore: Boolean get() = !unreadOnly || serverUnread || items.size < UNREAD_AUTOLOAD_ROWS

    val selecting: Boolean get() = selected.isNotEmpty()
    val canLoadMore: Boolean get() = next != null && !loadingMore && !loading && hits == null
    val current: Mailbox? get() = mailboxes.firstOrNull { it.name == mailbox }
    val searching: Boolean get() = query.isNotBlank()

    companion object { const val UNREAD_AUTOLOAD_ROWS = 600 }
}

/**
 * What a message can become elsewhere in the app (0.9.0, the long press): a note, a calendar entry. Each null when the
 * suite (or the app) has no such tab.
 */
class MessageActions(
    /** Makes a note (notes-create) and answers its id. */
    val createNote: (suspend (title: String, body: String) -> Long)? = null,
    val openNote: (id: Long, edit: Boolean) -> Unit = { _, _ -> },
    /** The new-event form, filled in; nothing is saved until Save. */
    val openEvent: ((EventPrefill) -> Unit)? = null,
)

class MailListViewModel(private val repo: MailRepository, initialMailbox: String = "INBOX", private val actions: MessageActions = MessageActions()) : ViewModel() {
    private val _state = MutableStateFlow(MailListState(mailbox = initialMailbox, unreadOnly = runCatching { repo.prefs.unreadOnly(initialMailbox) }.getOrDefault(false)))
    val state: StateFlow<MailListState> = _state.asStateFlow()
    private var loadJob: Job? = null

    init {
        viewModelScope.launch { repo.cache.outboxWatch().collect { rows -> _state.update { it.copy(outboxPending = rows.count { r -> !r.isSent }) } } }
        viewModelScope.launch {
            repo.live.events.collect { e ->
                _state.update { it.applyEvent(e) }
                // a folder the suite has just made (the first Archive of an account without one): the folder list learns it
                if (e is MailEvent.Confirmed && e.undo != null && _state.value.mailboxes.isNotEmpty() && _state.value.mailboxes.none { it.name == e.undo.to })
                    runCatching { repo.mailboxes() }.onSuccess { boxes -> _state.update { it.copy(mailboxes = boxes) } }
            }
        }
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
            val unseen = _state.value.unreadOnly && _state.value.query.isBlank() && repo.hasServerUnread
            val page = runCatching { repo.page(_state.value.mailbox, q = _state.value.query, unseen = unseen) }
            _state.update {
                val ok = page.isSuccess
                it.copy(
                    serverUnread = if (ok) unseen else it.serverUnread,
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
            runCatching { repo.page(s.mailbox, before = before, q = s.query, unseen = s.serverUnread) }
                .onSuccess { page -> _state.update { it.copy(loadingMore = false, items = it.items + it.withoutPending(page.items).filter { p -> it.items.none { h -> h.uid == p.uid } }, next = page.next) } }
                .onFailure { e -> _state.update { it.copy(loadingMore = false, error = e.userMessage()) } }
        }
    }

    fun openMailbox(name: String) {
        if (name == _state.value.mailbox) return
        _state.update { it.copy(mailbox = name, items = emptyList(), next = null, query = "", hits = null, fetchedAt = null, fromCache = false, error = null, selected = emptySet(),
            unreadOnly = runCatching { repo.prefs.unreadOnly(name) }.getOrDefault(false), keptRead = emptySet()) }
        openFromCacheThenRefresh()
    }

    /** All or Unread (0.9.0): kept for this folder of this account. */
    fun setUnreadOnly(on: Boolean) {
        val s = _state.value
        if (s.unreadOnly == on) return
        runCatching { repo.prefs.setUnreadOnly(s.mailbox, on) }
        _state.update { it.copy(unreadOnly = on, keptRead = emptySet()) }
        // the suite lists the unread ones itself (hearthd 0.122.0): ask it; until it answers the phone's rows are filtered
        if (repo.hasServerUnread && s.query.isBlank()) { _state.update { it.copy(next = null) }; refresh() }
    }

    /** A row opened from the Unread view stays there, read, until the filter or the folder changes. */
    fun keep(uid: Long) { if (_state.value.unreadOnly) _state.update { it.copy(keptRead = it.keptRead + uid) } }

    fun search(q: String) {
        _state.update { it.copy(query = q, hits = if (q.isBlank()) null else it.hits) }
        if (q.isBlank()) openFromCacheThenRefresh() else refresh()
    }

    /** The list's own view of a change made on the message screen. */
    fun applyFlags(uid: Long, seen: Boolean? = null, flagged: Boolean? = null) {
        _state.update { s -> s.copy(items = s.items.map { h -> if (h.uid == uid) h.copy(flags = h.flags.copy(seen = seen ?: h.flags.seen, flagged = flagged ?: h.flags.flagged)) else h }) }
    }

    fun removed(uid: Long) { _state.update { s -> s.copy(items = s.items.filterNot { it.uid == uid }, total = (s.total - 1).coerceAtLeast(0)) } }

    fun toggleFlag(header: MailHeader) = setFlagged(header.uid, !header.flags.flagged)

    private fun setFlagged(uid: Long, want: Boolean) {
        val mailbox = _state.value.mailbox
        applyFlags(uid, flagged = want)
        viewModelScope.launch {
            runCatching { repo.flag(mailbox, uid, want) }.onFailure { e -> applyFlags(uid, flagged = !want); _state.update { it.copy(notice = "Could not ${if (want) "star" else "unstar"} it: ${e.userMessage()}") } }
        }
    }

    // ---- swipes (0.12.0): what each side does is the phone's choice (Settings > Swipe actions) ----

    val swipeRight: SwipeKind get() = runCatching { repo.prefs.swipeRight() }.getOrDefault(SwipeKind.ARCHIVE)
    val swipeLeft: SwipeKind get() = runCatching { repo.prefs.swipeLeft() }.getOrDefault(SwipeKind.TRASH)

    /** Whether [kind] can be done on a row of the folder shown (no Archive inside the archive folder). */
    fun swipeAllowed(kind: SwipeKind): Boolean = when (kind) {
        SwipeKind.NONE -> false
        SwipeKind.ARCHIVE -> _state.value.mailbox != archiveTarget
        else -> true
    }

    /** True when a trash from the folder shown deletes for good (the Trash itself): never on a full swipe, and no Undo. */
    val trashIsForGood: Boolean get() = _state.value.mailbox == trashFolder(_state.value.mailboxes)

    /** A swipe's action on one row: said at once, confirmed or put back by the suite; Undo offered for each. */
    fun swipe(kind: SwipeKind, h: MailHeader) {
        val cur = _state.value.items.firstOrNull { it.uid == h.uid } ?: h
        when (kind) {
            SwipeKind.ARCHIVE -> archive(cur)
            SwipeKind.TRASH -> trash(cur)
            SwipeKind.READ -> {
                val seen = !cur.flags.seen
                if (seen) keep(cur.uid)   // under Unread, the row just read stays until the filter or folder changes
                repo.setSeen(_state.value.mailbox, mapOf(cur.uid to cur.flags.seen), seen)
                _state.update { it.copy(flip = FlipUndo(System.nanoTime(), if (seen) "Marked read" else "Marked unread", cur.uid, seen = !seen)) }
            }
            SwipeKind.FLAG -> {
                val want = !cur.flags.flagged
                setFlagged(cur.uid, want)
                _state.update { it.copy(flip = FlipUndo(System.nanoTime(), if (want) "Starred" else "Star removed", cur.uid, flagged = !want)) }
            }
            SwipeKind.NONE -> Unit
        }
    }

    fun flipShown(op: Long) { _state.update { if (it.flip?.op == op) it.copy(flip = null) else it } }

    /** Undo of a read/unread or star swipe: the old state back, the same way (at once, then the suite). */
    fun undoFlip(f: FlipUndo) {
        val now = _state.value.items.firstOrNull { it.uid == f.uid }
        f.seen?.let { seen -> repo.setSeen(_state.value.mailbox, mapOf(f.uid to (now?.flags?.seen ?: !seen)), seen) }
        f.flagged?.let { setFlagged(f.uid, it) }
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

    /** The snackbar of a move was shown (taken or not): it is not offered again. */
    fun restoredShown() { _state.update { it.copy(restored = null) } }
    fun undoShown(op: Long) { _state.update { if (it.undo?.op == op) it.copy(undo = null) else it } }

    /** Undo of a move: the messages go back where they were and show there again once the suite has moved them. */
    fun undo(offer: UndoOffer) { repo.moveBack(offer.undo, offer.headers) }

    /** Where Archive goes for this account, and whether the folder shown is that one (no swipe to archive there). */
    val archiveTarget: String get() = archiveFolder(_state.value.mailboxes)

    // ---- the long press (0.9.0): the row is selected as before, and a menu offers the message's other lives ----

    private var suggestions: Pair<Long, List<CalendarSuggestion>>? = null

    /**
     * The suite's calendar proposals for one message: since hearthd 0.124.0 asked for that message alone (uid + folder);
     * an older suite's whole list is asked at most once in two minutes. None when the calendar's AI is off.
     */
    private suspend fun suggestionsNow(mailbox: String? = null, uid: Long? = null, messageId: String? = null): List<CalendarSuggestion> {
        if (actions.openEvent == null || !repo.hasSuggestions) return emptyList()
        if (mailbox != null && uid != null && repo.filtersSuggestions)
            runCatching { repo.calendarSuggestionsFor(mailbox, uid, messageId) }.getOrNull()?.let { return it }
        suggestions?.takeIf { System.currentTimeMillis() - it.first < 120_000 }?.let { return it.second }
        val list = runCatching { repo.calendarSuggestions() }.getOrDefault(emptyList())
        suggestions = System.currentTimeMillis() to list
        return list
    }

    fun longPress(h: MailHeader) {
        if (_state.value.selecting) { select(h.uid); return }
        _state.update { it.toggleSelected(h.uid).copy(menuFor = h.uid, menuSuggestion = null) }
        if (actions.openEvent != null) viewModelScope.launch {
            val box = _state.value.mailbox
            val found = MailToEvent.match(h, suggestionsNow(box, h.uid), mailbox = box)
            _state.update { if (it.menuFor == h.uid) it.copy(menuSuggestion = found) else it }
        }
    }

    /** The menu closed without a choice: the row stays selected, so more rows can be picked as before. */
    fun closeMenu() { _state.update { it.copy(menuFor = null) } }

    private fun headerOf(uid: Long) = _state.value.items.firstOrNull { it.uid == uid }

    /** A note from the message: subject, sender, date, text; [edit] opens the notes editor on it at once. */
    fun addToNotes(uid: Long, edit: Boolean) {
        val create = actions.createNote ?: return
        val mailbox = _state.value.mailbox
        _state.update { it.clearSelection().copy(menuFor = null, working = true) }
        viewModelScope.launch {
            runCatching {
                val m = repo.read(mailbox, uid)
                create(MailToNote.title(m), MailToNote.body(m))
            }.onSuccess { id ->
                _state.update { it.copy(working = false, noteMade = if (edit) null else id) }
                if (edit) actions.openNote(id, true)
            }.onFailure { e -> _state.update { it.copy(working = false, error = "Could not add it to Notes: " + e.userMessage()) } }
        }
    }

    /** The calendar entry: the suite's proposal for this message when there is one, else the form filled by rules. */
    fun calendarEntry(uid: Long) {
        val open = actions.openEvent ?: return
        val mailbox = _state.value.mailbox
        val known = _state.value.menuSuggestion
        _state.update { it.clearSelection().copy(menuFor = null, working = true) }
        viewModelScope.launch {
            val m = runCatching { repo.read(mailbox, uid) }
            val h = headerOf(uid)
            val sugg = known ?: h?.let { MailToEvent.match(it, suggestionsNow(mailbox, uid, m.getOrNull()?.messageId), m.getOrNull()?.messageId, mailbox) }
            _state.update { it.copy(working = false) }
            when {
                sugg != null -> open(MailToEvent.fromSuggestion(sugg, m.getOrNull()))
                m.isSuccess -> open(MailToEvent.byRules(m.getOrThrow()))
                else -> _state.update { it.copy(error = "Could not read the message: " + m.exceptionOrNull()!!.userMessage()) }
            }
        }
    }

    fun noteShown() { _state.update { it.copy(noteMade = null) } }
    fun openNote(id: Long) { actions.openNote(id, false) }
    val canNote: Boolean get() = actions.createNote != null
    val canCalendar: Boolean get() = actions.openEvent != null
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
    /** This message's remote content is allowed (Allow tapped, or the Remote content setting lets this sender's load). */
    val imagesOn: Boolean = false,
    /** 0.13.0: this message is shown as its plain text (Settings' default, or the Plain text / HTML switch). */
    val asText: Boolean = false,
    /** Save to Drive (0.9.0): each attachment's progress, 0..1, while it goes. */
    val toDrive: Map<Int, Float> = emptyMap(),
    /** The last save to the drive: what went where; the snackbar offers Open in Drive. */
    val savedToDrive: DriveSaveResult? = null,
    /** 0.10.0: the last Download into the phone's Downloads (the snackbar offers Open); the attachments being opened. */
    val downloaded: SavedFile? = null,
    val opening: Set<Int> = emptySet(),
    /** 0.14.0: the parts (by id) being fetched for Open with / Save, and Forward as attachment's fetch of the .eml. */
    val partsBusy: Set<String> = emptySet(),
    val forwarding: Boolean = false,
    /** Forward as attachment: the .eml kept for the outbox, ready to be attached to a new message. */
    val forwardReady: ForwardAttachment? = null,
) {
    /** A draft: the screen offers to go on writing it. */
    val isDraft: Boolean get() = message?.flags?.draft == true ||
        mailboxes.firstOrNull { it.name == message?.mailbox }?.role.equals("drafts", ignoreCase = true) ||
        message?.mailbox.equals("Drafts", ignoreCase = true)
}

/** Save to Drive's answer for the screen: the sentence, and the folder to open. */
data class DriveSaveResult(val sentence: String, val folderId: Long?, val folder: String, val fileId: Long? = null)

/** Where an opened attachment lies in the app's cache: a folder per message and part, the file under its own name (what the opening app shows). */
object AttachmentFiles {
    fun safe(s: String): String = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().ifEmpty { "attachment" }.take(160)
    fun cacheName(mailbox: String, uid: Long, a: MailAttachment): String = "${safe(mailbox)}-$uid-${a.index}/${safe(a.name ?: "attachment-${a.index}")}"
}

/** Save to Drive (0.9.0): the app's bridge to the drive, which this module does not know. */
interface DriveSaver {
    /** Saves the bytes [fill] writes as [name] into the drive folder at [folder] (made when missing, the name numbered when taken). */
    suspend fun save(folder: String, name: String, type: String?, size: Long?, fill: suspend (java.io.OutputStream, hearth.android.core.api.Progress?) -> Unit, progress: hearth.android.core.api.Progress?): SavedToDrive
}

data class SavedToDrive(val fileId: Long?, val name: String, val folderId: Long?, val folder: String)

class MessageViewModel(private val repo: MailRepository, private val mailbox: String, private val uid: Long, private val downloader: Downloader, private val driveSaver: DriveSaver? = null) : ViewModel() {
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
                    val first = _state.value.message == null
                    val sender = m.fromAddress ?: MailRepository.addressOf(m.from)
                    val policy = runCatching { repo.prefs.remotePolicy() }.getOrDefault(RemotePolicy.DEFAULT)
                    val trusted = runCatching { repo.prefs.imagesAllowed(sender) }.getOrDefault(false)
                    _state.update { it.copy(message = m, loading = false, imagesOn = it.imagesOn || RemoteContent.allowedWithoutContacts(policy, trusted),
                        asText = if (first) runCatching { repo.prefs.showAs() == ShowAs.TEXT }.getOrDefault(false) else it.asText) }
                    // "from my contacts": the suite's contacts are asked; a match lets the content load
                    if (RemoteContent.asksContacts(policy, trusted) && sender != null && !_state.value.imagesOn)
                        viewModelScope.launch { if (repo.isContact(sender)) _state.update { it.copy(imagesOn = true) } }
                    // read: the list and its badge change at once; the suite is told after (and the change undone if it refuses)
                    if (!m.flags.seen) { repo.setSeen(mailbox, mapOf(uid to false), true); _state.update { s -> s.copy(message = s.message?.copy(flags = s.message.flags.copy(seen = true))) } }
                    // 0.14.0: mail-read cut the HTML at 1 MiB -- the whole HTML part by its id (mail-part, as UTF-8)
                    WholeMessage.fullHtmlPart(m)?.takeIf { repo.hasParts }?.let { p -> viewModelScope.launch { fullHtml(p) } }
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

    /** Download (0.10.0): into the phone's Downloads (a taken name numbered), said by a snackbar that offers Open; nothing opens by itself. */
    fun save(attachment: MailAttachment, onSaved: (SavedFile) -> Unit = {}) {
        viewModelScope.launch {
            _state.update { it.copy(saving = it.saving + attachment.index) }
            runCatching { repo.saveAttachment(mailbox, uid, attachment, downloader) }
                .onSuccess { f -> _state.update { it.copy(saving = it.saving - attachment.index, downloaded = f) }; onSaved(f) }
                .onFailure { e -> _state.update { it.copy(saving = it.saving - attachment.index, error = e.userMessage()) } }
        }
    }

    fun downloadedShown() { _state.update { it.copy(downloaded = null) } }

    /** Open (0.10.0): the attachment into the app's cache (not Downloads) and handed to [onReady], which asks which app opens it. */
    fun open(attachment: MailAttachment, cacheDir: java.io.File, onReady: (java.io.File) -> Unit) {
        if (attachment.index in _state.value.opening) return
        viewModelScope.launch {
            _state.update { it.copy(opening = it.opening + attachment.index) }
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = java.io.File(cacheDir, "open").apply { mkdirs() }
                    val f = java.io.File(dir, AttachmentFiles.cacheName(mailbox, uid, attachment)).also { it.parentFile?.mkdirs() }
                    if (!f.exists() || f.length() == 0L) {
                        val tmp = java.io.File(dir, f.name + ".part")
                        tmp.outputStream().use { out -> repo.attachmentBytes(mailbox, uid, attachment.index, out) }
                        if (!tmp.renameTo(f)) throw java.io.IOException("could not keep ${f.name}")
                    }
                    f
                }
            }.onSuccess { f -> _state.update { it.copy(opening = it.opening - attachment.index) }; onReady(f) }
                .onFailure { e -> _state.update { it.copy(opening = it.opening - attachment.index, error = e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }

    // ---- 0.9.0: images, inline parts, Save to Drive ----

    /** Allow once (0.13.0): this message's remote content loads now; the next one asks again. */
    fun loadImages() { _state.update { it.copy(imagesOn = true) } }
    /** Always allow from <sender> (0.13.0): the sender becomes a trusted sender (on this phone, for this account) and this message's content loads. */
    fun alwaysImages() {
        val from = _state.value.message?.let { it.fromAddress ?: MailRepository.addressOf(it.from) } ?: return
        runCatching { repo.prefs.allowImages(from) }
        val never = runCatching { repo.prefs.remotePolicy() == RemotePolicy.NEVER }.getOrDefault(false)
        _state.update { it.copy(imagesOn = true, notice = if (never) "$from is a trusted sender; Remote content is set to Never in Settings" else "Remote content from $from loads from now on") }
    }
    /** The Plain text / HTML switch (0.13.0): for this message only. */
    fun toggleText() { _state.update { it.copy(asText = !it.asText) } }

    private val parts = java.util.concurrent.ConcurrentHashMap<Int, ByteArray>()
    /** One part's bytes (an inline image), fetched once and kept while the screen lives. */
    suspend fun partBytes(a: MailAttachment): ByteArray? {
        parts[a.index]?.let { return it }
        val out = java.io.ByteArrayOutputStream()
        return runCatching { repo.attachmentBytes(mailbox, uid, a.index, out); out.toByteArray() }.getOrNull()?.also { parts[a.index] = it }
    }

    /**
     * The part an HTML mail names by `cid:`: its type and bytes -- from the attachments by index, else (hearthd 0.126.0)
     * from `parts` by its id through mail-part, so an inline image the attachments list leaves out still shows.
     */
    suspend fun cidPart(url: String): Pair<String, ByteArray>? {
        val m = _state.value.message ?: return null
        HtmlMail.partFor(url, m.attachments)?.let { a -> val b = partBytes(a) ?: return null; return (a.type ?: "application/octet-stream") to b }
        if (!repo.hasParts || !url.startsWith(HtmlMail.CID_PREFIX)) return null
        val cid = runCatching { java.net.URLDecoder.decode(url.removePrefix(HtmlMail.CID_PREFIX), "UTF-8") }.getOrNull() ?: return null
        val p = WholeMessage.partForCid(cid, m.parts) ?: return null
        p.attachment?.let { n -> m.attachments.firstOrNull { it.index == n }?.let { a -> val b = partBytes(a) ?: return null; return (a.type ?: p.mime) to b } }
        partById[p.id]?.let { return p.mime to it }
        val out = java.io.ByteArrayOutputStream()
        return runCatching { repo.partBytes(mailbox, uid, p.id, out); out.toByteArray() }.getOrNull()?.also { partById[p.id] = it }?.let { p.mime to it }
    }
    private val partById = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** The whole HTML when mail-read cut it (`html_truncated`): read as UTF-8 through mail-part, at most 16 MB. */
    private suspend fun fullHtml(p: hearth.android.core.api.MailPart) {
        val out = java.io.ByteArrayOutputStream()
        runCatching { repo.partBytes(mailbox, uid, p.id, out, utf8 = true) }.onSuccess {
            if (out.size() in 1..(16 * 1024 * 1024)) {
                val html = out.toString("UTF-8")
                _state.update { s -> s.copy(message = s.message?.copy(html = html, htmlTruncated = false)) }
            }
        }
    }

    // ---- 0.14.0: the whole message ----

    val hasRaw: Boolean get() = repo.hasRaw
    val hasParts: Boolean get() = repo.hasParts
    val canForwardAsAttachment: Boolean get() = repo.canForwardAsAttachment

    /** One part into the app's cache (Open with): `cacheDir/open/<mailbox>-<uid>-p<id>/<name>`. */
    fun openPart(p: hearth.android.core.api.MailPart, cacheDir: java.io.File, onReady: (java.io.File) -> Unit) {
        if (p.id in _state.value.partsBusy) return
        viewModelScope.launch {
            _state.update { it.copy(partsBusy = it.partsBusy + p.id) }
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val dir = java.io.File(java.io.File(cacheDir, "open"), "${AttachmentFiles.safe(mailbox)}-$uid-p${p.id}").apply { mkdirs() }
                    val f = java.io.File(dir, WholeMessage.partFileName(p))
                    if (!f.exists() || f.length() == 0L) {
                        val tmp = java.io.File(dir, f.name + ".part")
                        tmp.outputStream().use { out -> repo.partBytes(mailbox, uid, p.id, out) }
                        if (!tmp.renameTo(f)) throw java.io.IOException("could not keep ${f.name}")
                    }
                    f
                }
            }.onSuccess { f -> _state.update { it.copy(partsBusy = it.partsBusy - p.id) }; onReady(f) }
                .onFailure { e -> _state.update { it.copy(partsBusy = it.partsBusy - p.id, error = e.userMessage()) } }
        }
    }

    /** One part into the phone's Downloads (as 0.10.0's Download), said by the snackbar. */
    fun savePart(p: hearth.android.core.api.MailPart) {
        if (p.id in _state.value.partsBusy) return
        viewModelScope.launch {
            _state.update { it.copy(partsBusy = it.partsBusy + p.id) }
            runCatching { repo.savePart(mailbox, uid, p, downloader) }
                .onSuccess { f -> _state.update { it.copy(partsBusy = it.partsBusy - p.id, downloaded = f) } }
                .onFailure { e -> _state.update { it.copy(partsBusy = it.partsBusy - p.id, error = e.userMessage()) } }
        }
    }

    /**
     * Forward as attachment: the message as stored (mail-raw) into `filesDir/forward/` (kept while the outbox holds it),
     * checked against the suite's SHA-256, then handed to a new message as `<subject>.eml`, message/rfc822.
     */
    fun forwardAsAttachment(filesDir: java.io.File) {
        val m = _state.value.message ?: return
        if (_state.value.forwarding) return
        viewModelScope.launch {
            _state.update { it.copy(forwarding = true) }
            runCatching {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    WholeMessageFiles.prune(filesDir)
                    val f = WholeMessageFiles.forward(filesDir, mailbox, uid, WholeMessage.emlName(m.subject)).also { it.parentFile?.mkdirs() }
                    var expected: String? = null
                    val actual = f.outputStream().buffered().use { raw -> val out = WholeMessage.Sha256Stream(raw); expected = repo.rawMessage(mailbox, uid, out).sha256; out.flush(); out.hex() }
                    if (WholeMessage.verified(expected, actual) == false) { f.parentFile?.deleteRecursively(); throw java.io.IOException("the message did not arrive whole (SHA-256 differs); try again") }
                    ForwardAttachment(f, MailRepository.forwardSubject(m.subject), ReplyFrom.replyFrom(m, _state.value.rules))
                }
            }.onSuccess { fa -> _state.update { it.copy(forwarding = false, forwardReady = fa) } }
                .onFailure { e -> _state.update { it.copy(forwarding = false, error = "Not forwarded: " + e.userMessage()) } }
        }
    }

    fun forwardTaken() { _state.update { it.copy(forwardReady = null) } }

    val savesToDrive: Boolean get() = driveSaver != null
    val attachmentFolder: String get() = runCatching { repo.prefs.attachmentFolder() }.getOrDefault(MailPrefs.DEFAULT_ATTACHMENT_FOLDER)

    /** Save to Drive: each attachment into the attachment folder, one after another, each with its progress. */
    fun saveToDrive(list: List<MailAttachment>) {
        val saver = driveSaver ?: return
        val todo = list.filter { it.index !in _state.value.toDrive }
        if (todo.isEmpty()) return
        val folder = attachmentFolder
        _state.update { s -> s.copy(toDrive = s.toDrive + todo.associate { it.index to 0f }) }
        viewModelScope.launch {
            val done = mutableListOf<SavedToDrive>()
            var failure: String? = null
            for (a in todo) {
                runCatching {
                    saver.save(folder, a.name ?: "attachment-${a.index}", a.type, a.size,
                        fill = { into, p -> repo.attachmentBytes(mailbox, uid, a.index, into, p) },
                        progress = { d, t -> if (t > 0) _state.update { s -> s.copy(toDrive = s.toDrive + (a.index to (d.toFloat() / t).coerceIn(0f, 1f))) } })
                }.onSuccess { done += it }.onFailure { e -> failure = (failure?.let { "$it; " } ?: "") + (a.name ?: "attachment ${a.index}") + ": " + e.userMessage() }
                _state.update { s -> s.copy(toDrive = s.toDrive - a.index) }
            }
            val last = done.lastOrNull()
            val sentence = when {
                done.isEmpty() -> null
                done.size == 1 -> "Saved ${done[0].name} to ${done[0].folder}"
                else -> "Saved ${done.size} files to ${done[0].folder}"
            }
            _state.update { s -> s.copy(savedToDrive = sentence?.let { DriveSaveResult(it, last?.folderId, last?.folder ?: folder, last?.fileId.takeIf { done.size == 1 }) }, error = failure?.let { "Not saved to the drive: $it" } ?: s.error) }
        }
    }

    fun savedShown() { _state.update { it.copy(savedToDrive = null) } }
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
    /** 0.14.0: files the message starts with (Forward as attachment: the .eml). */
    val attachments: List<OutboxAttachment> = emptyList(),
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

/** Forward as attachment's .eml, kept in the app's files until the outbox has sent it. */
data class ForwardAttachment(val file: java.io.File, val subject: String, val from: String?)

/** A seed's attachments in a route: one per line, `size<TAB>type<TAB>name<TAB>uri` (names never hold a tab or a line end). */
object SeedAttachments {
    fun encode(list: List<OutboxAttachment>): String = list.joinToString("\n") { a -> listOf(a.size.toString(), a.type.orEmpty(), clean(a.name), a.uri).joinToString("\t") }
    fun decode(s: String?): List<OutboxAttachment> = s.orEmpty().split('\n').mapNotNull { line ->
        val f = line.split('\t', limit = 4)
        if (f.size < 4 || f[3].isBlank()) null else OutboxAttachment(uri = f[3], name = f[2], type = f[1].ifBlank { null }, size = f[0].toLongOrNull() ?: -1)
    }
    private fun clean(s: String) = s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ')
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
    /** 0.15.0: the To/Cc/Bcc suggestions (debounced, the stale lookup cancelled). */
    val recipients = RecipientLookup(viewModelScope, repo.recipients)

    init {
        loadChoices(refresh = false)
        if (seed.attachments.isNotEmpty()) addAttachments(seed.attachments)
    }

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

    /** The three address fields read leniently; the first field's problems in words, or null when all is well. */
    private fun problemOf(to: String, cc: String, bcc: String): String? {
        for ((label, text) in listOf("To" to to, "Cc" to cc, "Bcc" to bcc)) AddressList.parse(text).problems.firstOrNull()?.let { return "$label: $it. Fix it or take it out before sending." }
        return null
    }

    fun send(to: String, cc: String, bcc: String, subject: String, text: String, inReplyTo: String?) {
        val recipients = MailRepository.splitAddresses(to)
        problemOf(to, cc, bcc)?.let { p -> _state.update { it.copy(error = p) }; return }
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
                repo.saveDraft(hearth.android.core.api.DraftSaveRequest(uid = s.draftUid, to = AddressList.addresses(to), cc = AddressList.addresses(cc), bcc = AddressList.addresses(bcc),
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
