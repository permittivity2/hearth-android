package hearth.android.core.cache

import androidx.room.Entity
import androidx.room.PrimaryKey

// What the phone keeps of the suite's answers so a list opens at once and the API refreshes it: the newest page of
// headers per folder, the folders, the notes (bodies once read), one drive listing per folder, the outbox and the
// poll's bookmarks. One session at a time: a sign-out clears every table. Never a password, never a token.

/** The folders as `mail-mailboxes` listed them, in its order. */
@Entity(tableName = "mailboxes")
data class MailboxEntity(@PrimaryKey val name: String, val role: String?, val messages: Long, val unseen: Long, val position: Int)

/** One header of `mail-list`; a folder keeps its newest page (and what the poll adds on top). */
@Entity(tableName = "mail_headers", primaryKeys = ["mailbox", "uid"])
data class MailHeaderEntity(
    val mailbox: String,
    val uid: Long,
    val sender: String?,
    val recipients: String?,
    val cc: String?,
    val subject: String?,
    val date: String?,
    val seen: Boolean,
    val flagged: Boolean,
    val answered: Boolean,
    val draft: Boolean,
    val size: Long?,
    val hasAttachments: Boolean,
)

/** When a list was last fetched: `mail:<folder>`, `mailboxes`, `notes`, `drive:<folder id or top>`. */
@Entity(tableName = "stamps")
data class StampEntity(@PrimaryKey val key: String, val fetchedAt: Long)

@Entity(tableName = "notes")
data class NoteEntity(
    @PrimaryKey val noteId: Long,
    val title: String?,
    val format: String?,
    val notebook: String?,
    val folder: String?,
    val pinned: Boolean,
    val revision: Long,
    val createdAt: String?,
    val updatedAt: String?,
    val preview: String?,
    val size: Long?,
    /** The body once the note was opened; null until then (the list answer carries previews only). */
    val body: String?,
    val bodyFetchedAt: Long?,
)

/** One row of a drive listing; [folderKey] is the folder's id, or "top". */
@Entity(tableName = "drive_items", primaryKeys = ["folderKey", "id"])
data class DriveItemEntity(
    val folderKey: String,
    val id: Long,
    val parentId: Long?,
    val name: String,
    val kind: String?,
    val size: Long?,
    val isDir: Boolean,
    val modified: String?,
    val created: String?,
    val position: Int,
)

/** A message written on the phone, waiting for the network or for the person to look at why it failed. */
@Entity(tableName = "outbox")
data class OutboxEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** JSON lists of addresses. */
    val to: String,
    val cc: String,
    val bcc: String,
    val subject: String,
    val text: String,
    val sender: String?,
    val inReplyTo: String?,
    /** JSON list of {uri, name, type, size}: files picked on the phone (persistable content URIs). */
    val attachments: String,
    /** JSON list of drive file ids to attach from the suite's drive. */
    val driveIds: String,
    val createdAt: Long,
    /** queued, sending, sent, failed. */
    val state: String,
    /** The server's sentence when [state] is failed, or the connection's. */
    val error: String?,
    val attempts: Int,
    val lastTriedAt: Long?,
    val messageId: String?,
    val savedTo: String?,
    /** The person picked the From (hearthd 0.119.0 `from_chosen`); null: the menu's default, or a row from before 0.8.0. Added in version 2. */
    val fromChosen: Boolean? = null,
) {
    companion object {
        const val QUEUED = "queued"
        const val SENDING = "sending"
        const val SENT = "sent"
        const val FAILED = "failed"
    }
}

/** Where the poll left off in a folder: the newest UID it has seen, the server's cursor when it has `mail-changes`. */
@Entity(tableName = "poll_state")
data class PollStateEntity(@PrimaryKey val mailbox: String, val lastUid: Long, val cursor: String?, val uidvalidity: Long?)
