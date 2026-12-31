package hearth.android.feature.mail

import hearth.android.core.api.Ability
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.Abilities
import hearth.android.core.api.ApiError
import hearth.android.core.api.DeleteMailResult
import hearth.android.core.api.DownloadInfo
import hearth.android.core.api.Downloader
import hearth.android.core.api.FlagMailRequest
import hearth.android.core.api.HearthClient
import hearth.android.core.api.MailAttachment
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailChanges
import hearth.android.core.api.Progress
import hearth.android.core.api.UploadPart
import hearth.android.core.api.hasMailChanges
import hearth.android.core.api.hasMailIdentities
import hearth.android.core.api.hasMailRecipients
import hearth.android.core.api.hasDrafts
import hearth.android.core.api.DraftSaveRequest
import hearth.android.core.api.DraftSaveResult
import hearth.android.core.api.hasSearch
import hearth.android.core.api.mailSendTakesFiles
import hearth.android.core.api.MailMessage
import hearth.android.core.api.MailPage
import hearth.android.core.api.MailSearch
import hearth.android.core.api.MailSearchHit
import hearth.android.core.api.Mailbox
import hearth.android.core.api.MoveMailRequest
import hearth.android.core.api.SavedFile
import hearth.android.core.api.SendMailRequest
import hearth.android.core.api.SendMailResult
import hearth.android.core.api.apiCall
import hearth.android.core.api.userMessage
import kotlinx.coroutines.Job
import java.io.OutputStream

/**
 * Mail through the API's `mail-*` family (`docs/api.md`, "Mail"): the folders, pages of headers by UID, one message,
 * its attachments' bytes, send, move, flags, trash. The API opens the mailbox as the person over IMAP for each call.
 */
class MailRepository(
    private val client: HearthClient,
    private val index: () -> AbilityIndex,
    val cache: MailCache = InMemoryMailCache(),
    val live: MailLive = MailLive(),
    /** The account's own address as the app knows it (the default From); null when not known. */
    val account: () -> String? = { null },
    book: IdentityBook? = null,
    /** What the screens remember for this account on the phone (0.9.0): the list's filter, image senders, the attachment folder. */
    val prefs: MailPrefs = InMemoryMailPrefs(),
    /** 0.13.0: whether an address is in the suite's contacts (Remote content "from my contacts"); false when it cannot say. */
    private val contactLookup: suspend (String) -> Boolean = { false },
    /**
     * 0.15.0: the compose screen's recipient suggestions. The app hands in the account's own (it outlives a screen, so the
     * suite's answers are kept for the session, and it carries the phone's sources); null: the suite and the Sent copy only.
     */
    recipients: RecipientSuggester? = null,
) {
    /** The suggester the compose screen asks (see [RecipientSuggester]). */
    val recipients: RecipientSuggester by lazy {
        recipients ?: RecipientSuggester(ApiRecipientSource(client, index), listOf(SentCopyRecipients(cache)), localWhen = { !index().hasMailRecipients },
            isOwn = { ownAddressFilter(fromRules()) })
    }

    private val contactAnswers = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    /** [contactLookup], asked once per address while this account's mail lives; a failure is "not a contact" and asked again next time. */
    suspend fun isContact(address: String): Boolean {
        val a = address.trim().lowercase()
        if (a.isEmpty()) return false
        contactAnswers[a]?.let { return it }
        return runCatching { contactLookup(a) }.getOrNull()?.also { contactAnswers[a] = it } ?: false
    }

    /** The From menu's list, asked once per account (the app hands the account's own book in, so it outlives a screen). */
    val identities: IdentityBook = book ?: IdentityBook { if (index().hasMailIdentities) apiCall { client.api.mailIdentities() } else null }

    /** The base domain of this account's suite: a link under it is the suite's own (MailLink). */
    val baseDomain: String get() = client.suite.baseDomain
    /** Whether the suite takes block-address (a footer's block link is then handled in the app). */
    val canBlock: Boolean get() = index().has(hearth.android.core.api.Abilities.Ids.BLOCK_ADDRESS)
    /** Blocks one masked address of the account (block-address): mail to it is refused from then on. */
    suspend fun block(address: String): hearth.android.core.api.BlockResult = apiCall { client.api.blockAddress(hearth.android.core.api.BlockRequest(address)) }
    /** The block list filtered by [q] (blocked-list), to say which of a message's addresses are blocked already. */
    suspend fun blocked(q: String? = null): List<hearth.android.core.api.BlockedAddress> = apiCall { client.api.blockedList(q) }.items.filter { it.blocked }

    /** The rules a reply's From is chosen by and a typed From is checked against. */
    suspend fun fromRules(refresh: Boolean = false): FromRules = FromRules.of(identities.get(refresh), account())

    /** Whether this suite keeps drafts over the API. */
    val hasDrafts: Boolean get() = index().hasDrafts

    /** Saves a draft (over [DraftSaveRequest.uid] when given): the answer's uid is the one to save over next. */
    suspend fun saveDraft(request: DraftSaveRequest): DraftSaveResult = apiCall { client.api.mailDraftSave(request) }

    suspend fun deleteDraft(uid: Long) { apiCall { client.api.mailDraftDelete(uid) } }

    /** The folders from the suite; the cache is refreshed with them. */
    suspend fun mailboxes(): List<Mailbox> = apiCall { client.api.mailboxes().items }.also { runCatching { cache.putMailboxes(it) } }

    /** The folders as the phone last saw them, with their age; null before the first answer. */
    suspend fun cachedMailboxes(): CachedList<Mailbox>? = runCatching { cache.mailboxes() }.getOrNull()

    /** A folder's newest headers as the phone last saw them, with their age; null before the first answer. */
    suspend fun cachedHeaders(mailbox: String): CachedList<MailHeader>? = runCatching { cache.headers(mailbox) }.getOrNull()

    /**
     * One page, newest first; pass the page's `next` as [before] for the older ones. The first page of a folder
     * (no `before`, no search) replaces the folder's cache.
     */
    suspend fun page(mailbox: String, before: Long? = null, q: String? = null, limit: Int = 50, unseen: Boolean = false): MailPage {
        val onlyUnseen = unseen && hasServerUnread
        val page = apiCall { client.api.mailList(mailbox = mailbox, limit = limit, before = before, q = q?.takeIf { it.isNotBlank() }, unseen = if (onlyUnseen) 1 else null) }
        if (before == null && q.isNullOrBlank() && !onlyUnseen) runCatching { cache.putPage(mailbox, page.items) }
        return page
    }

    /** hearthd 0.122.0: mail-list's `unseen=1` (the Unread view asked of the suite); older suites: the phone filters what it has. */
    val hasServerUnread: Boolean get() = index()[hearth.android.core.api.Abilities.Ids.MAIL_LIST]?.takes("unseen") == true

    /** The newest [limit] headers of a folder without touching the cache's page (the poll's fallback). */
    suspend fun newest(mailbox: String, limit: Int = 20): MailPage = apiCall { client.api.mailList(mailbox = mailbox, limit = limit) }

    suspend fun read(mailbox: String, uid: Long): MailMessage = apiCall { client.api.mailRead(uid, mailbox) }

    suspend fun markSeen(mailbox: String, uid: Long, seen: Boolean = true) =
        apiCall { client.api.mailFlag(uid, FlagMailRequest(mailbox = mailbox, seen = seen)) }.also { runCatching { cache.updateFlags(mailbox, uid, seen = seen) } }
    suspend fun flag(mailbox: String, uid: Long, flagged: Boolean) =
        apiCall { client.api.mailFlag(uid, FlagMailRequest(mailbox = mailbox, flagged = flagged)) }.also { runCatching { cache.updateFlags(mailbox, uid, flagged = flagged) } }
    suspend fun move(mailbox: String, uid: Long, to: String) =
        apiCall { client.api.mailMove(uid, MoveMailRequest(mailbox = mailbox, to = to)) }.also { runCatching { cache.remove(mailbox, uid) } }
    suspend fun trash(mailbox: String, uid: Long): DeleteMailResult =
        apiCall { client.api.mailDelete(uid, mailbox) }.also { runCatching { cache.remove(mailbox, uid) } }

    // ---- changes said at once, confirmed by the suite after (MailLive) ----

    /**
     * Marks messages read or unread: the screens and the phone's copy change at once, the suite is asked after; a
     * refusal puts the old state back with the suite's sentence. [current] is each message's seen state as shown now
     * (only those that change are sent).
     */
    fun setSeen(mailbox: String, current: Map<Long, Boolean>, seen: Boolean): Job? {
        val changed = current.filterValues { it != seen }.keys
        if (changed.isEmpty()) return null
        val delta = if (seen) -changed.size else changed.size
        live.emit(MailEvent.Flags(mailbox, changed, seen = seen, unseenDelta = delta))
        return live.launch {
            changed.forEach { runCatching { cache.updateFlags(mailbox, it, seen = seen) } }
            runCatching { cache.adjustCounts(mailbox, unseen = delta.toLong()) }
            var why: Throwable? = null
            val refused = changed.filter { uid -> runCatching { apiCall { client.api.mailFlag(uid, FlagMailRequest(mailbox = mailbox, seen = seen)) } }.onFailure { why = why ?: it }.isFailure }.toSet()
            if (refused.isNotEmpty()) {
                val back = if (seen) refused.size else -refused.size
                refused.forEach { runCatching { cache.updateFlags(mailbox, it, seen = !seen) } }
                runCatching { cache.adjustCounts(mailbox, unseen = back.toLong()) }
                live.emit(MailEvent.Flags(mailbox, refused, seen = !seen, unseenDelta = back))
                live.emit(MailEvent.Failed("Could not mark ${plural(refused.size)} ${if (seen) "read" else "unread"}: ${why?.userMessage()}"))
            }
        }
    }

    /** Moves messages to [to] (Archive is a move): gone from the list at once, back with the reason if the suite refuses. */
    fun moveAway(mailbox: String, uids: Set<Long>, unseen: Int, to: String, done: String = "Moved to $to"): Long =
        removeAway(mailbox, uids, unseen, to, done, undoable = true) { uid -> apiCall { client.api.mailMove(uid, MoveMailRequest(mailbox = mailbox, to = to)) }.newUid }

    /** Trashes messages (`mail-delete`: to the Trash, or gone for good from the Trash itself), the same way. [mailboxes] names the Trash. */
    fun trashAway(mailbox: String, uids: Set<Long>, unseen: Int, mailboxes: List<Mailbox>): Long {
        val trash = trashFolder(mailboxes)
        val forGood = trash != null && trash == mailbox
        // 0.12.0: the suite answers where each message went and its uid there (mail-delete's `to`, `new_uid`), so a
        // trash is taken back like a move; from the Trash itself it is gone for good and offers nothing
        var wentTo: String? = null
        return removeAway(mailbox, uids, unseen, if (forGood) null else (trash ?: "Trash"), if (forGood) "Deleted" else "Moved to ${trash ?: "Trash"}", undoable = !forGood,
            undoTo = { wentTo }) { uid -> val r = apiCall { client.api.mailDelete(uid, mailbox) }; if (r.to != null) wentTo = r.to; if (r.trashed) r.newUid else null }
    }

    /**
     * Takes messages off [mailbox] at once and asks the suite after. [call] answers the message's new uid where it went
     * (mail-move's `new_uid`), so an [undoable] change offers Undo once every message's new uid is known.
     */
    private fun removeAway(mailbox: String, uids: Set<Long>, unseen: Int, to: String?, done: String, undoable: Boolean = false, undoTo: () -> String? = { null }, call: suspend (Long) -> Long?): Long {
        val op = live.nextOp()
        if (uids.isEmpty()) return op
        live.emit(MailEvent.Removed(op, mailbox, uids, to, unseen))
        live.launch {
            val kept = runCatching { cache.headers(mailbox)?.items?.filter { it.uid in uids } }.getOrNull().orEmpty()
            uids.forEach { runCatching { cache.remove(mailbox, it) } }
            runCatching { cache.adjustCounts(mailbox, messages = -uids.size.toLong(), unseen = -unseen.toLong()) }
            if (to != null) runCatching { cache.adjustCounts(to, messages = uids.size.toLong(), unseen = unseen.toLong()) }
            var why: Throwable? = null
            val moved = HashMap<Long, Long>()
            val refused = uids.filter { uid -> runCatching { call(uid) }.onSuccess { n -> if (n != null) moved[uid] = n }.onFailure { why = why ?: it }.isFailure }.toSet()
            if (refused.isEmpty()) {
                val undo = if (undoable && to != null && moved.size == uids.size) UndoMove(from = mailbox, to = undoTo() ?: to, moved = moved) else null
                live.emit(MailEvent.Confirmed(op, if (uids.size == 1) done else "$done: ${plural(uids.size)}", undo))
                return@launch
            }
            val back = kept.filter { it.uid in refused }
            runCatching { cache.addHeaders(mailbox, back) }
            val unseenBack = if (kept.isEmpty()) unseen.toLong() else back.count { !it.flags.seen }.toLong()
            runCatching { cache.adjustCounts(mailbox, messages = refused.size.toLong(), unseen = unseenBack) }
            if (to != null) runCatching { cache.adjustCounts(to, messages = -refused.size.toLong(), unseen = -unseenBack) }
            live.emit(MailEvent.RolledBack(op, refused, "Could not do it for ${plural(refused.size)}: ${why?.userMessage()}"))
        }
        return op
    }

    /**
     * Undo of a move (0.11.0): each message goes back from [UndoMove.to] to [UndoMove.from] by mail-move and shows in
     * that list again with the uid it has there now; one the suite refuses is said in its words and stays where it is.
     */
    fun moveBack(undo: UndoMove, headers: List<MailHeader>): kotlinx.coroutines.Job = live.launch {
        val byUid = headers.associateBy { it.uid }
        var why: Throwable? = null
        val back = ArrayList<MailHeader>()
        var unknown = 0
        for ((old, now) in undo.moved) {
            runCatching { apiCall { client.api.mailMove(now, MoveMailRequest(mailbox = undo.to, to = undo.from)) } }
                .onSuccess { r -> val h = byUid[old]; val n = r.newUid; if (h != null && n != null) back += h.copy(uid = n) else unknown++ }
                .onFailure { why = why ?: it }
        }
        if (back.isNotEmpty()) {
            runCatching { cache.addHeaders(undo.from, back) }
            val unseenBack = back.count { !it.flags.seen }.toLong()
            runCatching { cache.adjustCounts(undo.from, messages = back.size.toLong(), unseen = unseenBack) }
            runCatching { cache.adjustCounts(undo.to, messages = -back.size.toLong(), unseen = -unseenBack) }
            live.emit(MailEvent.Restored(undo.from, back, undo.to))
        }
        val failed = undo.moved.size - back.size - unknown
        when {
            failed > 0 -> live.emit(MailEvent.Failed("Could not put back ${plural(failed)}: ${why?.userMessage()}"))
            unknown > 0 -> live.emit(MailEvent.Failed("Back in ${undo.from}; refresh to see ${if (unknown == 1) "it" else "them"}."))
            else -> live.emit(MailEvent.Failed(if (back.size == 1) "Back in ${undo.from}" else "Back in ${undo.from}: ${plural(back.size)}"))
        }
    }

    /** Plain text out, JSON (`mail-send`). */
    suspend fun send(request: SendMailRequest): SendMailResult = apiCall { client.api.mailSend(request) }

    /** With attachments, `multipart/form-data` (`mail-send` once the suite's record lists `file`). */
    suspend fun sendWithAttachments(request: SendMailRequest, files: List<UploadPart>, driveIds: List<Long> = emptyList(), progress: Progress? = null): SendMailResult =
        apiCall { client.files.sendMailMultipart(request, files, driveIds, progress) }

    /** The ability record of mail-send, for what the suite's send takes (attachments appear here the day it grows them). */
    fun sendAbility(): Ability? = index()[Abilities.Ids.MAIL_SEND]

    /** Whether this suite's `mail-send` takes attachments (a `file` or `attachments` body part). */
    fun sendTakesAttachments(): Boolean = index().mailSendTakesFiles

    // ---- the poll ----

    /** Whether the suite has `mail-changes` (UpcomingAbilities); the poll reads `mail-list` otherwise. */
    val hasChanges: Boolean get() = index().hasMailChanges

    suspend fun changes(since: String?, mailboxes: List<String>): MailChanges =
        apiCall { client.api.mailChanges(since = since, mailboxes = mailboxes.joinToString(",").takeIf { it.isNotBlank() }) }

    // ---- the calendar's AI proposals (the long press's "Edit calendar entry") ----

    val hasSuggestions: Boolean get() = index().has(Abilities.Ids.CALENDAR_SUGGESTIONS)

    /** The events the suite's calendar AI proposed from incoming mail; empty while its AI is off (the suite answers 404). */
    suspend fun calendarSuggestions(): List<hearth.android.core.api.CalendarSuggestion> =
        try { apiCall { client.api.calendarSuggestions() }.items } catch (e: ApiError) { if (e.isNotFound) emptyList() else throw e }

    /** hearthd 0.124.0: calendar-suggestions answers one message's alone (`uid` + `mailbox`, or `message_id`). */
    val filtersSuggestions: Boolean get() = index()[Abilities.Ids.CALENDAR_SUGGESTIONS]?.let { it.takes("uid") || it.takes("message_id") } == true

    /** The proposals for one message (by uid + mailbox, else its Message-ID); null when this suite cannot filter. */
    suspend fun calendarSuggestionsFor(mailbox: String, uid: Long, messageId: String? = null): List<hearth.android.core.api.CalendarSuggestion>? {
        val a = index()[Abilities.Ids.CALENDAR_SUGGESTIONS] ?: return null
        val byUid = a.takes("uid") && a.takes("mailbox")
        val byId = a.takes("message_id") && !messageId.isNullOrBlank()
        if (!byUid && !byId) return null
        return try {
            apiCall { if (byUid) client.api.calendarSuggestions(uid = uid, mailbox = mailbox) else client.api.calendarSuggestions(messageId = messageId) }.items
        } catch (e: ApiError) { if (e.isNotFound) emptyList() else throw e }
    }

    // ---- search ----

    /** Whether the suite has the one-box `search`; the list searches the folder with `q` otherwise. */
    val hasSearch: Boolean get() = index().hasSearch

    /** The suite's search, mail only: the hits that name a message (folder and UID). */
    suspend fun searchMail(q: String): MailSearch {
        val answer = apiCall { client.api.search(q = q, sources = listOf("mail")) }
        val source = answer.mail ?: return MailSearch(emptyList(), 0, error = "the suite searched no mail")
        return MailSearch(source.hits.mapNotNull { h -> h.mailTarget()?.let { (box, uid) -> MailSearchHit(box, uid, h.title ?: "(no subject)", h.snippet, h.`when`) } }, source.total, source.more, source.error, source.note)
    }

    suspend fun saveAttachment(mailbox: String, uid: Long, attachment: MailAttachment, downloader: Downloader): SavedFile =
        downloader.save(attachment.name ?: "attachment-${attachment.index}", attachment.type, attachment.size) { into, progress ->
            client.files.downloadAttachment(uid, attachment.index, mailbox, into, progress)
        }

    suspend fun attachmentBytes(mailbox: String, uid: Long, index: Int, into: OutputStream, progress: Progress? = null): DownloadInfo = apiCall { client.files.downloadAttachment(uid, index, mailbox, into, progress) }

    // ---- the whole message (hearthd 0.126.0: mail-raw, mail-part, mail-headers) ----

    /** The suite serves the message as stored (an .eml): View source, Save .eml, Share, Forward as attachment. */
    val hasRaw: Boolean get() = index().hasMailRaw
    /** The suite serves any MIME part by its id: the All parts list. */
    val hasParts: Boolean get() = index().hasMailPart
    /** The suite serves the header section alone. */
    val hasHeaders: Boolean get() = index().hasMailHeaders
    /** Forward as attachment needs the .eml and a mail-send that takes files. */
    val canForwardAsAttachment: Boolean get() = hasRaw && sendTakesAttachments()

    /** The message exactly as stored into [into]; the answer carries the server's SHA-256 ([DownloadInfo.sha256]). */
    suspend fun rawMessage(mailbox: String, uid: Long, into: OutputStream, progress: Progress? = null): DownloadInfo =
        apiCall { client.files.downloadRaw(uid, mailbox, into, progress) }

    /** One MIME part's decoded bytes by its id ([utf8]: a text part converted to UTF-8). */
    suspend fun partBytes(mailbox: String, uid: Long, partId: String, into: OutputStream, utf8: Boolean = false, download: Boolean = false, progress: Progress? = null): DownloadInfo =
        apiCall { client.files.downloadPart(uid, partId, mailbox, into, utf8 = utf8, download = download, progress = progress) }

    /** The header section without the body (mail-headers). */
    suspend fun headers(mailbox: String, uid: Long): hearth.android.core.api.MailHeadersAnswer = apiCall { client.api.mailHeaders(uid, mailbox) }

    /** Saves one part into the phone's Downloads (mail-part with download=1). */
    suspend fun savePart(mailbox: String, uid: Long, part: hearth.android.core.api.MailPart, downloader: Downloader): SavedFile =
        downloader.save(WholeMessage.partFileName(part), part.mime, part.size) { into, progress ->
            client.files.downloadPart(uid, part.id, mailbox, into, download = true, progress = progress)
        }

    companion object {
        /** The address inside `Ann <ann@example.com>`, or the string itself. */
        fun addressOf(header: String?): String? {
            if (header.isNullOrBlank()) return null
            val m = Regex("<([^>]+)>").find(header)
            return (m?.groupValues?.get(1) ?: header).trim().takeIf { it.isNotEmpty() }
        }

        /** The display name of `Ann <ann@example.com>`, else the address. */
        fun nameOf(header: String?): String {
            if (header.isNullOrBlank()) return ""
            // 0.16.0: the lenient reader (encoded words decoded, quotes and comments off); the old cut when it finds no address
            AddressList.parse(header).mailboxes.firstOrNull()?.let { return it.name.ifBlank { it.address } }
            val before = header.substringBefore('<').trim().trim('"')
            return before.ifEmpty { addressOf(header) ?: header }
        }

        fun replySubject(subject: String?): String {
            val s = subject?.trim().orEmpty()
            return if (s.startsWith("re:", ignoreCase = true)) s else "Re: $s"
        }

        fun forwardSubject(subject: String?): String {
            val s = subject?.trim().orEmpty()
            return if (s.startsWith("fwd:", ignoreCase = true) || s.startsWith("fw:", ignoreCase = true)) s else "Fwd: $s"
        }

        fun quoted(message: MailMessage): String {
            val head = "On ${message.date ?: ""}, ${message.from ?: ""} wrote:"
            val body = (message.text ?: "").trimEnd().lines().joinToString("\n") { "> $it" }
            return "\n\n$head\n$body\n"
        }

        fun forwarded(message: MailMessage): String = buildString {
            append("\n\n---------- Forwarded message ----------\n")
            append("From: ${message.from ?: ""}\nDate: ${message.date ?: ""}\nSubject: ${message.subject ?: ""}\nTo: ${message.to ?: ""}\n\n")
            append(message.text ?: "")
            if (message.attachments.isNotEmpty()) append("\n\n(${message.attachments.size} attachment(s) not forwarded: this suite's API sends text only.)\n")
        }

        /** "a@x, b@y" -> ["a@x", "b@y"]; the API refuses what is not an address with its own words. */
        /**
         * What the suggestions leave out: the account's masked addresses, aliases and catch-all domains (its own plain
         * address stays: people write to themselves).
         */
        fun ownAddressFilter(rules: FromRules): (String) -> Boolean = { a -> rules.allows(a) && !a.trim().equals(rules.own, ignoreCase = true) }

        /**
         * The recipients of a To/Cc/Bcc text, each as `Name <address>` or the address (0.16.0: read by [AddressList],
         * so a name with a comma -- Outlook's `Gardner, Jeff <jeff@x.com>` -- stays one recipient). Pieces that are no
         * address are left out here; [AddressList.parse] names them.
         */
        fun splitAddresses(s: String): List<String> = AddressList.parse(s).mailboxes.map { it.shown }

        fun plural(n: Int) = if (n == 1) "1 message" else "$n messages"

        fun isNotFound(e: Throwable) = e is ApiError && e.isNotFound
    }
}
