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
import hearth.android.core.api.MailMessage
import hearth.android.core.api.MailPage
import hearth.android.core.api.Mailbox
import hearth.android.core.api.MoveMailRequest
import hearth.android.core.api.SavedFile
import hearth.android.core.api.SendMailRequest
import hearth.android.core.api.SendMailResult
import hearth.android.core.api.apiCall
import java.io.OutputStream

/**
 * Mail through the API's `mail-*` family (`docs/api.md`, "Mail"): the folders, pages of headers by UID, one message,
 * its attachments' bytes, send, move, flags, trash. The API opens the mailbox as the person over IMAP for each call.
 */
class MailRepository(private val client: HearthClient, private val index: () -> AbilityIndex) {

    suspend fun mailboxes(): List<Mailbox> = apiCall { client.api.mailboxes().items }

    /** One page, newest first; pass the page's `next` as [before] for the older ones. */
    suspend fun page(mailbox: String, before: Long? = null, q: String? = null, limit: Int = 50): MailPage =
        apiCall { client.api.mailList(mailbox = mailbox, limit = limit, before = before, q = q?.takeIf { it.isNotBlank() }) }

    suspend fun read(mailbox: String, uid: Long): MailMessage = apiCall { client.api.mailRead(uid, mailbox) }

    suspend fun markSeen(mailbox: String, uid: Long, seen: Boolean = true) = apiCall { client.api.mailFlag(uid, FlagMailRequest(mailbox = mailbox, seen = seen)) }
    suspend fun flag(mailbox: String, uid: Long, flagged: Boolean) = apiCall { client.api.mailFlag(uid, FlagMailRequest(mailbox = mailbox, flagged = flagged)) }
    suspend fun move(mailbox: String, uid: Long, to: String) = apiCall { client.api.mailMove(uid, MoveMailRequest(mailbox = mailbox, to = to)) }
    suspend fun trash(mailbox: String, uid: Long): DeleteMailResult = apiCall { client.api.mailDelete(uid, mailbox) }
    suspend fun send(request: SendMailRequest): SendMailResult = apiCall { client.api.mailSend(request) }

    /** The ability record of mail-send, for what the suite's send takes (attachments appear here the day it grows them). */
    fun sendAbility(): Ability? = index()[Abilities.Ids.MAIL_SEND]

    /** Whether this suite's `mail-send` takes attachments (a `file` or `attachments` body part). */
    fun sendTakesAttachments(): Boolean = sendAbility()?.let { it.takes("file") || it.takes("attachments") } == true

    suspend fun saveAttachment(mailbox: String, uid: Long, attachment: MailAttachment, downloader: Downloader): SavedFile =
        downloader.save(attachment.name ?: "attachment-${attachment.index}", attachment.type, attachment.size) { into, progress ->
            client.files.downloadAttachment(uid, attachment.index, mailbox, into, progress)
        }

    suspend fun attachmentBytes(mailbox: String, uid: Long, index: Int, into: OutputStream): DownloadInfo = client.files.downloadAttachment(uid, index, mailbox, into)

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
        fun splitAddresses(s: String): List<String> = s.split(',', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

        fun isNotFound(e: Throwable) = e is ApiError && e.isNotFound
    }
}
