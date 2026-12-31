package hearth.android.feature.mail

import hearth.android.core.api.ApiError
import hearth.android.core.api.SendMailRequest
import hearth.android.core.api.UploadPart
import hearth.android.core.api.userMessage
import hearth.android.core.cache.OutboxEntity

/** What one run of the outbox did. */
data class OutboxRun(val sent: Int = 0, val failed: Int = 0, val waiting: Int = 0) {
    /** Something could not be sent for want of a connection or a server: try again later. */
    val shouldRetry: Boolean get() = waiting > 0
}

/**
 * Sends what the outbox holds, one message at a time, in the order written. A message the server refuses with a
 * sentence (4xx) is marked failed with that sentence and left for the person; one that could not reach the server
 * (no connection, a 5xx, a 429) stays queued for the next run. The API appends a copy to Sent itself: `saved_to`
 * says where, and the row keeps it.
 */
class OutboxSender(private val repo: MailRepository, private val openAttachment: (OutboxAttachment) -> UploadPart?) {

    suspend fun drain(): OutboxRun {
        repair(repo.cache)
        var run = OutboxRun()
        for (item in repo.cache.outboxPending()) {
            run = when (sendOne(item)) {
                Outcome.SENT -> run.copy(sent = run.sent + 1)
                Outcome.FAILED -> run.copy(failed = run.failed + 1)
                Outcome.WAIT -> { run.copy(waiting = run.waiting + 1).also { return it } }
            }
        }
        return run
    }

    enum class Outcome { SENT, FAILED, WAIT }

    suspend fun sendOne(item: OutboxItem): Outcome {
        val now = System.currentTimeMillis()
        repo.cache.outboxSetState(item.id, OutboxEntity.SENDING, null, attemptsAdded = 1, at = now)
        // 0.16.0: mail-send takes plain addresses; the row keeps what the person wrote (names included)
        val to = AddressList.parse(item.to); val cc = AddressList.parse(item.cc); val bcc = AddressList.parse(item.bcc)
        (to.problems + cc.problems + bcc.problems).firstOrNull()?.let { p ->
            repo.cache.outboxSetState(item.id, OutboxEntity.FAILED, "$p. Edit the message to fix it.", at = now); return Outcome.FAILED
        }
        if (to.addresses.isEmpty()) { repo.cache.outboxSetState(item.id, OutboxEntity.FAILED, "No recipient. Edit the message to add one.", at = now); return Outcome.FAILED }
        val request = SendMailRequest(to = to.addresses, cc = cc.addresses, bcc = bcc.addresses, subject = item.subject, text = item.text, from = item.from, inReplyTo = item.inReplyTo,
            // a From the person picked is kept as it is (hearthd 0.119.0); a default is said to be one, so the suite's reply identity may apply
            fromChosen = if (item.from != null) item.fromChosen else null)
        return try {
            val result = if (item.attachments.isEmpty() && item.driveIds.isEmpty()) repo.send(request) else {
                val parts = item.attachments.map { a -> openAttachment(a) ?: throw ApiError(400, "the file ${a.name} is no longer on this phone") }
                repo.sendWithAttachments(request, parts, item.driveIds)
            }
            repo.cache.outboxMarkSent(item.id, result.messageId, result.savedTo, System.currentTimeMillis())
            Outcome.SENT
        } catch (e: Throwable) {
            if (isTransient(e)) {
                repo.cache.outboxSetState(item.id, OutboxEntity.QUEUED, e.userMessage(), at = System.currentTimeMillis())
                Outcome.WAIT
            } else {
                repo.cache.outboxSetState(item.id, OutboxEntity.FAILED, e.userMessage(), at = System.currentTimeMillis())
                Outcome.FAILED
            }
        }
    }

    companion object {
        /**
         * 0.16.0: messages refused before because a recipient was sent as `Name <address>` (the server took bare addresses
         * only; Gardner's outbox showed `'Jeff Gardner <jeff@...>' is not an address`) go back in the queue when every
         * recipient now reads as an address; the person's text is kept as it was. Answers how many.
         */
        suspend fun repair(cache: MailCache): Int {
            var n = 0
            for (item in cache.outboxAll().filter { it.isFailed && (it.error ?: "").contains("is not an address") }) {
                val all = listOf(item.to, item.cc, item.bcc).map { AddressList.parse(it) }
                if (all.all { it.ok } && all[0].addresses.isNotEmpty()) { cache.outboxSetState(item.id, OutboxEntity.QUEUED, null, at = System.currentTimeMillis()); n++ }
            }
            return n
        }

        /** No connection, the suite down, or too many requests: not the message's fault. */
        fun isTransient(e: Throwable): Boolean = when (e) {
            is ApiError -> e.status == 0 || e.status == 429 || e.status >= 500
            is java.io.IOException -> true
            else -> false
        }
    }
}
