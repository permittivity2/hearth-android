package hearth.android.core.cache

import hearth.android.core.api.DriveItem
import hearth.android.core.api.HearthJson
import hearth.android.core.api.MailFlags
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Mailbox
import hearth.android.core.api.Note
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer

// The API's models to rows and back. The rows carry the fields the lists show; a model's other fields come back
// as their defaults.

fun Mailbox.toEntity(position: Int) = MailboxEntity(name, role, messages, unseen, position)
fun MailboxEntity.toModel() = Mailbox(name, role, messages, unseen)

fun MailHeader.toEntity(mailbox: String) = MailHeaderEntity(
    mailbox = mailbox, uid = uid, sender = from, recipients = to, cc = cc, subject = subject, date = date,
    seen = flags.seen, flagged = flags.flagged, answered = flags.answered, draft = flags.draft, size = size, hasAttachments = hasAttachments,
)
fun MailHeaderEntity.toModel() = MailHeader(
    uid = uid, from = sender, to = recipients, cc = cc, subject = subject, date = date,
    flags = MailFlags(seen = seen, flagged = flagged, answered = answered, draft = draft), size = size, hasAttachments = hasAttachments,
)

fun Note.toEntity(bodyFetchedAt: Long? = null) = NoteEntity(
    noteId = noteId, title = title, format = format, notebook = notebook, folder = folder, pinned = pinned, revision = revision,
    createdAt = createdAt, updatedAt = updatedAt, preview = preview, size = size, body = body, bodyFetchedAt = if (body != null) bodyFetchedAt else null,
)
fun NoteEntity.toModel() = Note(
    noteId = noteId, title = title, format = format, notebook = notebook, folder = folder, pinned = pinned, revision = revision,
    createdAt = createdAt, updatedAt = updatedAt, preview = preview, size = size, body = body,
)

fun DriveItem.toEntity(folderKey: String, position: Int) = DriveItemEntity(
    folderKey = folderKey, id = id, parentId = parentId, name = name, kind = kind, size = size, isDir = isDir, modified = modified, created = created, position = position,
)
fun DriveItemEntity.toModel() = DriveItem(id = id, parentId = parentId, name = name, kind = kind, size = size, isDir = isDir, modified = modified, created = created)

/** The JSON lists the outbox row keeps. */
object CacheJson {
    private val strings = ListSerializer(String.serializer())
    private val longs = ListSerializer(Long.serializer())
    fun encode(list: List<String>): String = HearthJson.encodeToString(strings, list)
    fun decode(s: String?): List<String> = if (s.isNullOrBlank()) emptyList() else runCatching { HearthJson.decodeFromString(strings, s) }.getOrDefault(emptyList())
    fun encodeLongs(list: List<Long>): String = HearthJson.encodeToString(longs, list)
    fun decodeLongs(s: String?): List<Long> = if (s.isNullOrBlank()) emptyList() else runCatching { HearthJson.decodeFromString(longs, s) }.getOrDefault(emptyList())
}
