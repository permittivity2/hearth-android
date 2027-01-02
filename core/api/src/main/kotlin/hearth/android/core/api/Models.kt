package hearth.android.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// The API's answers as the records in Hearth::API::Abilities describe them (hearthd's cli/abilities.json carries the
// same). Hand-written in v1, shaped so tools/abilities_to_kotlin.py can grow into generating them. Timestamps stay
// strings (ISO 8601 UTC; the notes app writes "2026-12-20 10:00:00+00") and are formatted in the UI.

// ---- account -----------------------------------------------------------------------------------------------------------

@Serializable
data class Account(
    @SerialName("account_id") val accountId: Long = 0,
    val email: String = "",
    @SerialName("display_name") val displayName: String? = null,
    val roles: List<String> = emptyList(),
    val status: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("recovery_email") val recoveryEmail: String? = null,
    val domain: String? = null,
    val limits: Map<String, Limit> = emptyMap(),
    val usage: Map<String, Usage> = emptyMap(),
    val drive: AccountDrive? = null,
    val token: TokenInfo? = null,
    /** hearthd 0.120: "Your space" -- mail and drive use against the limit that holds, ready to draw (`docs/api.md`). */
    val space: Space? = null,
    /** The realm's own name ("MailMasker"), set by an administrator; null on an older suite (hearthd before the Vault model). */
    @SerialName("realm_name") val realmName: String? = null,
    /** What the suite says about the phone app; only `entry_code` is read here. */
    val app: AccountApp? = null,
) {
    /** The Entry Code's numbers from the suite, or the defaults (15 minutes, 28 days) when it sends none. */
    val entryCodeRules: EntryCodeRules get() = app?.entryCode ?: EntryCodeRules()
    val isAdmin: Boolean get() = "admin" in roles
}

@Serializable
data class AccountApp(@SerialName("entry_code") val entryCode: EntryCodeRules? = null)

/** The realm's Entry Code settings: the default timeout and the longest a person may choose, in minutes. */
@Serializable
data class EntryCodeRules(
    @SerialName("default_timeout_minutes") val defaultTimeoutMinutes: Long = 15,
    @SerialName("max_timeout_minutes") val maxTimeoutMinutes: Long = 40_320,
)

@Serializable
data class Limit(@SerialName("limit_mb") val limitMb: Long? = null, @SerialName("own_limit") val ownLimit: Boolean = false, val over: Boolean = false)

@Serializable
data class Usage(val bytes: Long? = null, val messages: Long? = null, val files: Long? = null, @SerialName("counted_ago") val countedAgo: Long? = null)

/** The account answer's `space` block: one [SpaceUse] per feature the suite runs; [countedAt] the older of the two counts. */
@Serializable
data class Space(val mail: SpaceUse? = null, val drive: SpaceUse? = null, @SerialName("counted_at") val countedAt: String? = null)

/**
 * One feature's use: [usedBytes] (null until the first count), [limitMb] the limit that holds (the account's own when
 * [ownLimit], else the suite's default; 0 with [unlimited]), [percent], [over], the count of messages or files.
 */
@Serializable
data class SpaceUse(
    @SerialName("used_bytes") val usedBytes: Long? = null,
    @SerialName("used_mb") val usedMb: Long? = null,
    @SerialName("limit_mb") val limitMb: Long? = null,
    val unlimited: Boolean = false,
    @SerialName("own_limit") val ownLimit: Boolean = false,
    val percent: Double? = null,
    val over: Boolean = false,
    val messages: Long? = null,
    val files: Long? = null,
    @SerialName("counted_at") val countedAt: String? = null,
)

@Serializable
data class AccountDrive(@SerialName("webdav_url") val webdavUrl: String? = null)

@Serializable
data class TokenInfo(val kind: String? = null, val scope: String? = null, val name: String? = null, @SerialName("expires_at") val expiresAt: String? = null)

// ---- mail --------------------------------------------------------------------------------------------------------------

@Serializable
data class Mailbox(val name: String, val role: String? = null, val messages: Long = 0, val unseen: Long = 0)

@Serializable
data class MailboxList(val items: List<Mailbox> = emptyList(), val total: Long = 0)

@Serializable
data class MailFlags(val seen: Boolean = false, val flagged: Boolean = false, val answered: Boolean = false, val draft: Boolean = false)

@Serializable
data class MailHeader(
    val uid: Long,
    val from: String? = null,
    val to: String? = null,
    val cc: String? = null,
    val subject: String? = null,
    val date: String? = null,
    val flags: MailFlags = MailFlags(),
    @SerialName("from_parsed") val fromParsed: NameAddress? = null,
    @SerialName("to_list") val toList: List<NameAddress>? = null,
    @SerialName("cc_list") val ccList: List<NameAddress>? = null,
    val size: Long? = null,
    @SerialName("has_attachments") val hasAttachments: Boolean = false,
)

@Serializable
data class MailPage(
    val mailbox: String = "INBOX",
    val items: List<MailHeader> = emptyList(),
    val total: Long = 0,
    /** The last UID of the page when there are older ones (`before=` of the next call), null at the end. */
    val next: Long? = null,
)

/**
 * One part of a message that is not its text. [contentId] and [inline] are read when a suite's mail-read carries them
 * (none does yet, hearthd 0.120.1): an inline image an HTML body names as `cid:<contentId>`.
 */
@Serializable
data class MailAttachment(
    val index: Int, val name: String? = null, val type: String? = null, val size: Long? = null,
    @SerialName("content_id") val contentId: String? = null,
    val inline: Boolean? = null,
)

@Serializable
data class MailMessage(
    val uid: Long,
    val mailbox: String = "INBOX",
    val from: String? = null,
    @SerialName("from_address") val fromAddress: String? = null,
    val to: String? = null,
    val cc: String? = null,
    @SerialName("reply_to") val replyTo: String? = null,
    /** hearthd (being built 2026-12-31): the headers already read as {name, address}; null on an older suite (the app reads them itself). */
    @SerialName("from_parsed") val fromParsed: NameAddress? = null,
    @SerialName("to_list") val toList: List<NameAddress>? = null,
    @SerialName("cc_list") val ccList: List<NameAddress>? = null,
    @SerialName("reply_to_list") val replyToList: List<NameAddress>? = null,
    val subject: String? = null,
    val date: String? = null,
    @SerialName("message_id") val messageId: String? = null,
    @SerialName("in_reply_to") val inReplyTo: String? = null,
    val flags: MailFlags = MailFlags(),
    val size: Long? = null,
    val text: String? = null,
    @SerialName("text_from") val textFrom: String? = null,
    /**
     * The text/html part as it came, when a suite's mail-read carries it (none does yet, hearthd 0.120.1: `text` is the
     * plain part, else the HTML with its tags stripped). The app renders it sandboxed (HtmlMail) when present.
     */
    val html: String? = null,
    val attachments: List<MailAttachment> = emptyList(),
    /** Read when a suite's mail-read carries them (none does yet): the envelope's recipient, for the reply's From. */
    @SerialName("delivered_to") val deliveredTo: String? = null,
    @SerialName("original_to") val originalTo: String? = null,
    /** hearthd 0.119.0: the masked address a reply goes out from by default (null: the own address). The From menu starts there. */
    @SerialName("reply_from") val replyFrom: String? = null,
    /**
     * hearthd 0.126.0: the message's header section as received (folded lines kept, LF line ends, encoded words as
     * written). The Headers view shows it; an older suite leaves it out (the view then asks mail-headers, else shows
     * the fields above).
     */
    val headers: String? = null,
    @SerialName("html_truncated") val htmlTruncated: Boolean? = null,
    /** hearthd 0.126.0: the same header lines as `[{name, value}]` in order, unfolded and decoded. Empty from an older suite. */
    @SerialName("headers_list") val headersList: List<HeaderField> = emptyList(),
    /** hearthd 0.126.0: every MIME part, containers too (not the top one). Empty from an older suite. */
    val parts: List<MailPart> = emptyList(),
)

/** One header line of a message, unfolded and decoded (hearthd 0.126.0 `headers_list`). */
@Serializable
data class HeaderField(val name: String = "", val value: String = "")

/**
 * One MIME part of a message (hearthd 0.126.0 `parts`): [id] is the IMAP section number (`1`, `1.2`, `1.2.1`) that
 * mail-part takes; [parent] the containing part (null at the top); [size] the decoded bytes (null for a container);
 * [role] `text` | `html` | `attachment` | `multipart`; [attachment] the index in `attachments` when it is one.
 * A message/rfc822 part is one part: its bytes are the attached message.
 */
@Serializable
data class MailPart(
    val id: String,
    val parent: String? = null,
    val type: String? = null,
    val charset: String? = null,
    val encoding: String? = null,
    val size: Long? = null,
    val disposition: String? = null,
    val filename: String? = null,
    @SerialName("content_id") val contentId: String? = null,
    @Serializable(with = LooseBoolean::class) val inline: Boolean = false,
    val role: String? = null,
    val attachment: Int? = null,
    @Serializable(with = LooseBoolean::class) val alternative: Boolean = false,
) {
    val mime: String get() = (type ?: "application/octet-stream").substringBefore(';').trim().lowercase()
    val isContainer: Boolean get() = role == "multipart" || mime.startsWith("multipart/")
    val isMessage: Boolean get() = mime == "message/rfc822" || mime == "message/global"
    val isText: Boolean get() = mime.startsWith("text/") && mime != "text/html"
    val isImage: Boolean get() = mime.startsWith("image/") && mime != "image/svg+xml"
    /** How deep the part sits: `1` is 0, `1.2` is 1, `1.2.1` is 2. */
    val depth: Int get() = id.count { it == '.' }
}

/** `GET /mail/messages/{uid}/headers` (mail-headers, hearthd 0.126.0): the header section without the body. */
@Serializable
data class MailHeadersAnswer(
    val uid: Long = 0,
    val mailbox: String? = null,
    val headers: String? = null,
    @SerialName("headers_list") val headersList: List<HeaderField> = emptyList(),
)

@Serializable
data class SendMailRequest(
    val to: List<String>,
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val text: String = "",
    val from: String? = null,
    @SerialName("in_reply_to") val inReplyTo: String? = null,
    /** hearthd 0.119.0: true keeps [from] as picked (the reply identity leaves it alone); false: only a default. Null: not said. */
    @SerialName("from_chosen") val fromChosen: Boolean? = null,
)

@Serializable
data class SendMailResult(
    @SerialName("message_id") val messageId: String? = null,
    val from: String? = null,
    val to: List<String> = emptyList(),
    val queued: String? = null,
    @SerialName("saved_to") val savedTo: String? = null,
)

@Serializable
data class MoveMailRequest(val mailbox: String, val to: String)

@Serializable
data class MoveMailResult(val uid: Long = 0, val mailbox: String? = null, val to: String? = null, @SerialName("new_uid") val newUid: Long? = null)

@Serializable
data class FlagMailRequest(val mailbox: String, val seen: Boolean? = null, val flagged: Boolean? = null, val answered: Boolean? = null)

@Serializable
data class FlagMailResult(val uid: Long = 0, val mailbox: String? = null, val flags: MailFlags = MailFlags())

@Serializable
data class DeleteMailResult(val uid: Long = 0, val mailbox: String? = null, val trashed: Boolean = false, val to: String? = null, @SerialName("new_uid") val newUid: Long? = null, val deleted: Boolean = false)

// ---- drive -------------------------------------------------------------------------------------------------------------

@Serializable
data class DriveItem(
    val id: Long,
    @SerialName("parent_id") val parentId: Long? = null,
    val name: String,
    val rel: String? = null,
    /** folder, image, video, pdf, text, or null. */
    val kind: String? = null,
    val size: Long? = null,
    @SerialName("is_dir") val isDir: Boolean = false,
    val modified: String? = null,
    val created: String? = null,
    /** An upload's finish (hearthd 0.124.0): the name asked for, and whether `on_conflict=rename` gave another one. */
    @SerialName("requested_name") val requestedName: String? = null,
    @Serializable(with = LooseBoolean::class) val renamed: Boolean = false,
    @SerialName("on_conflict") val onConflict: String? = null,
)

@Serializable
data class DriveListing(val total: Long = 0, val truncated: Boolean = false, val items: List<DriveItem> = emptyList())

@Serializable
data class DriveMkdirRequest(val id: Long? = null, val dir: String? = null, val name: String)

@Serializable
data class DriveMkdirResult(val ok: Boolean = true, val path: String? = null, val id: Long? = null, @SerialName("parent_id") val parentId: Long? = null, val notice: String? = null)

@Serializable
data class DriveRenameRequest(val id: Long, val name: String)

@Serializable
data class DriveRenameResult(val ok: Boolean = true, val path: String? = null, val id: Long? = null, val notice: String? = null)

@Serializable
data class DriveDeleteResult(
    val ok: Boolean = true,
    val done: List<String> = emptyList(),
    val ids: List<Long> = emptyList(),
    val count: Int = 0,
    val failed: List<JsonElement> = emptyList(),
    val notice: String? = null,
    val trashed: Int = 0,
)

/**
 * `drive-move` / `drive-copy` (hearthd 0.123.0): the items by id into the folder [toId] (null: the top, sent as `to: "/"`).
 * A move refuses a name already there unless [onConflict] is `rename`; a copy always takes the next free name.
 */
@Serializable
data class DriveMoveRequest(val ids: List<Long>, @SerialName("to_id") val toId: Long? = null, val to: String? = null, @SerialName("on_conflict") val onConflict: String? = null)

@Serializable
data class DriveCopyRequest(val ids: List<Long>, @SerialName("to_id") val toId: Long? = null, val to: String? = null)

/** One row a move or a copy answered: as drive-list spells it, with `renamed` (a free name taken) and a copy's `source_id`. */
@Serializable
data class DriveMovedItem(
    val id: Long,
    @SerialName("parent_id") val parentId: Long? = null,
    val name: String = "",
    val path: String? = null,
    val kind: String? = null,
    val size: Long? = null,
    @SerialName("is_dir") val isDir: Boolean = false,
    @Serializable(with = LooseBoolean::class) val renamed: Boolean = false,
    @SerialName("source_id") val sourceId: Long? = null,
)

/** An item that did not go, and the server's words for why. */
@Serializable
data class DriveFailedItem(val path: String? = null, val why: String? = null) {
    val name: String get() = path?.substringAfterLast('/').orEmpty()
    /** "there is already something called a.jpg there": a move's name clash, which Keep both answers. */
    val nameTaken: Boolean get() = why?.contains("already something called", ignoreCase = true) == true
}

@Serializable
data class DriveMoveResult(
    @Serializable(with = LooseBoolean::class) val ok: Boolean = true,
    val done: List<String> = emptyList(),
    val ids: List<Long> = emptyList(),
    @SerialName("source_ids") val sourceIds: List<Long> = emptyList(),
    val count: Int = 0,
    val failed: List<DriveFailedItem> = emptyList(),
    val notice: String? = null,
    val items: List<DriveMovedItem> = emptyList(),
    val to: String? = null,
    @SerialName("to_id") val toId: Long? = null,
    val files: Long? = null,
    val bytes: Long? = null,
)

@Serializable
data class DriveShareRequest(val id: Long, @SerialName("expires_days") val expiresDays: Int = 7)

@Serializable
data class DriveShareResult(val ok: Boolean = true, val id: Long? = null, val token: String? = null, val url: String? = null, val notice: String? = null)

@Serializable
data class DriveUploadedItem(
    val id: Long? = null, val path: String? = null, val name: String? = null, val size: Long? = null,
    /** hearthd 0.124.0 (`on_conflict=rename`): the name asked for, and whether the suite gave the file another one. */
    @SerialName("requested_name") val requestedName: String? = null,
    @Serializable(with = LooseBoolean::class) val renamed: Boolean = false,
)

@Serializable
data class DriveUploadResult(
    val ok: Boolean = true,
    val uploaded: Int = 0,
    val folders: Int = 0,
    val skipped: List<JsonElement> = emptyList(),
    val notice: String? = null,
    val items: List<DriveUploadedItem> = emptyList(),
)

// ---- notes -------------------------------------------------------------------------------------------------------------

@Serializable
data class Note(
    @SerialName("note_id") val noteId: Long,
    val title: String? = null,
    val format: String? = "markdown",
    val notebook: String? = null,
    val folder: String? = null,
    val pinned: Boolean = false,
    val revision: Long = 0,
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("updated_at") val updatedAt: String? = null,
    val preview: String? = null,
    val size: Long? = null,
    val body: String? = null,
)

@Serializable
data class NotesList(val notes: List<Note> = emptyList())

@Serializable
data class Notebook(val name: String, val notes: Long = 0, val folders: List<String> = emptyList())

@Serializable
data class NotebooksList(val notebooks: List<Notebook> = emptyList())

@Serializable
data class NoteCreateRequest(
    val title: String? = null,
    val body: String? = null,
    val format: String = "markdown",
    val notebook: String? = null,
    val folder: String? = null,
    val pinned: Boolean? = null,
)

@Serializable
data class NoteUpdateRequest(
    val revision: Long,
    val title: String? = null,
    val body: String? = null,
    val format: String? = null,
    val notebook: String? = null,
    val folder: String? = null,
    val pinned: Boolean? = null,
)

// ---- the connected apps ------------------------------------------------------------------------------------------------

@Serializable
data class ConnectedApp(
    @SerialName("client_id") val clientId: String,
    val name: String? = null,
    val scope: String? = null,
    @SerialName("granted_at") val grantedAt: String? = null,
    @SerialName("last_used_at") val lastUsedAt: String? = null,
    val tokens: Int? = null,
)

@Serializable
data class ConnectedApps(val items: List<ConnectedApp> = emptyList(), val total: Long = 0)

// ---- mail changes (the poll; `mail-changes`, UpcomingAbilities) --------------------------------------------------------

@Serializable
data class MailChange(
    val uid: Long,
    @Serializable(with = LooseBooleanOrNull::class) val seen: Boolean? = null,
    val flags: MailFlags? = null,
    val date: String? = null,
    val from: String? = null,
    val subject: String? = null,
    /** Set when the message left the folder (deleted or moved); absent for a new or changed one. */
    @Serializable(with = LooseBoolean::class) val gone: Boolean = false,
) {
    val isSeen: Boolean get() = seen ?: flags?.seen ?: false
    fun asHeader(): MailHeader = MailHeader(uid = uid, from = from, subject = subject, date = date, flags = flags ?: MailFlags(seen = isSeen))
}

@Serializable
data class MailboxChanges(
    val name: String,
    /** The folder's counts now; null when the answer left them out. */
    val total: Long? = null,
    val unseen: Long? = null,
    val uidvalidity: Long? = null,
    val uidnext: Long? = null,
    val changed: List<MailChange> = emptyList(),
)

@Serializable
data class MailChanges(val cursor: String? = null, val mailboxes: List<MailboxChanges> = emptyList())

// ---- chunked uploads (`drive-upload-start|part|finish|cancel`, UpcomingAbilities) -------------------------------------

@Serializable
data class UploadStartRequest(@SerialName("parent_id") val parentId: Long? = null, val name: String, val size: Long, val sha256: String? = null, @SerialName("on_conflict") val onConflict: String? = null)

/** drive-upload-finish's body (hearthd 0.124.0): the choice for a name already there, made at the finish. */
@Serializable
data class UploadFinishRequest(@SerialName("on_conflict") val onConflict: String? = null)

@Serializable
data class UploadStartResult(@SerialName("upload_id") val uploadId: String, @SerialName("part_size") val partSize: Long = 8L * 1024 * 1024, val expires: String? = null)

@Serializable
data class UploadPartResult(val ok: Boolean = true, val part: Int? = null, val received: Long? = null)

// ---- search (`search`: one box over everything the suite runs) ----------------------------------------------------------

@Serializable
data class SearchHit(
    val kind: String? = null,
    val title: String? = null,
    val snippet: String? = null,
    @SerialName("snippet_html") @Serializable(with = LooseBoolean::class) val snippetHtml: Boolean = false,
    val `when`: String? = null,
    val url: String? = null,
    /** Mail hits: the folder, and the UID when the suite spells it (else it is read off the webmail link). */
    val folder: String? = null,
    /** A mail hit's UID (a number); a contact's or an event's uid (text) since hearthd 0.120.0: read through [mailUid] / [uidText]. */
    val uid: kotlinx.serialization.json.JsonElement? = null,
    val size: Long? = null,
    /** The item's id when the suite spells it (a note's `note_id`, a file's `id`); older suites carry it only in [url]. */
    val id: kotlinx.serialization.json.JsonElement? = null,
    @SerialName("note_id") val noteId: Long? = null,
    /** hearthd 0.120.0: a contact's `uid` (= its id) and `book_id`; an event's `calendar_id` and `file`; an Ask citation's `source` and number. */
    @SerialName("book_id") val bookId: String? = null,
    @SerialName("calendar_id") val calendarId: String? = null,
    val file: String? = null,
    val source: String? = null,
    val n: Int? = null,
) {
    /** A mail hit's UID. */
    val mailUid: Long? get() = (uid as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
    /** A contact's or an event's uid. */
    val uidText: String? get() = (uid as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }
    /** The numeric id (a note's, a file's), whether the suite wrote it as a number or a string. */
    val numericId: Long? get() = (id as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull()
    /** The id as text: a contact's uid, an event's uid. */
    val textId: String? get() = (id as? kotlinx.serialization.json.JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "null" }

    /** The message a mail hit names: (folder, uid), from the fields or the `_mbox`/`_uid` of its webmail link. */
    fun mailTarget(): Pair<String, Long>? {
        val box = folder ?: url?.let { Regex("[?&]_mbox=([^&]+)").find(it)?.groupValues?.get(1) }?.let { runCatching { java.net.URLDecoder.decode(it, "UTF-8") }.getOrNull() }
        val id = mailUid ?: url?.let { Regex("[?&]_uid=(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() }
        return if (box != null && id != null) box to id else null
    }
}

@Serializable
data class SearchSource(
    val total: Long = 0,
    @Serializable(with = LooseBoolean::class) val more: Boolean = false,
    val hits: List<SearchHit> = emptyList(),
    val error: String? = null,
    val note: String? = null,
    @Serializable(with = LooseBoolean::class) val truncated: Boolean = false,
)

@Serializable
data class SearchAnswer(
    val q: String = "",
    val sources: List<String> = emptyList(),
    val results: Map<String, SearchSource> = emptyMap(),
    /** Ask's answer (`ai=1`, hearthd 0.120.0): beside the results it relied on. */
    val answer: SearchAsk? = null,
) {
    val mail: SearchSource? get() = results["mail"]
}

/** `answer` of an Ask: `state` answered | off_topic | capped | busy | error; [cited] the hits the answer rests on, each with its `source`. */
@Serializable
data class SearchAsk(
    val state: String? = null,
    val answer: String? = null,
    val error: String? = null,
    val cited: List<SearchHit> = emptyList(),
    val queries: List<String> = emptyList(),
    val sources: List<String> = emptyList(),
) {
    /** What to say when there is no answer, in words. */
    val stateWords: String? get() = when (state) {
        "answered" -> null
        "off_topic" -> "The AI found nothing in your things to answer that with."
        "capped" -> "That is all the questions for today; the AI answers again tomorrow."
        "busy" -> "The AI is busy; ask again in a moment."
        "error" -> error ?: "The AI did not answer."
        null -> null
        else -> error ?: "No answer ($state)."
    }
}

/** The mail hits of a `search`, each naming the message it found. */
data class MailSearchHit(val mailbox: String, val uid: Long, val title: String, val snippet: String?, val `when`: String?)
data class MailSearch(val hits: List<MailSearchHit>, val total: Long, val more: Boolean = false, val error: String? = null, val note: String? = null)

// ---- the calendar's suggestions (`calendar-suggestions`: the events the AI found in incoming mail) ------------------------

/**
 * One proposal waiting to be saved or dismissed: [title], [when] ("2026-12-31 15:00", or a date alone for a whole day,
 * "" when the AI found no date), [where]; matched to a message by its [subject] and [sender] (the answer carries no
 * message id, hearthd 0.120.1).
 */
@Serializable
data class CalendarSuggestion(
    val token: String,
    val title: String? = null,
    @SerialName("when") val whenText: String? = null,
    val where: String? = null,
    val kind: String? = null,
    val why: String? = null,
    val subject: String? = null,
    val sender: String? = null,
    val dated: Int? = null,
    /** hearthd 0.122.0: the mail it came from -- its Message-ID, and where the API found it (INBOX or the Archive; null: in neither). */
    @SerialName("message_id") val messageId: String? = null,
    val mailbox: String? = null,
    val uid: Long? = null,
)

@Serializable
data class CalendarSuggestions(val items: List<CalendarSuggestion> = emptyList(), val total: Long = 0)


/** One recipient as the suite reads a header (`from_parsed`, `to_list`, `cc_list`, `reply_to_list`). */
@Serializable
data class NameAddress(val name: String? = null, val address: String = "")
