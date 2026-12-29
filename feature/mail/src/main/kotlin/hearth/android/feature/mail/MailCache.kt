package hearth.android.feature.mail

import hearth.android.core.api.HearthJson
import hearth.android.core.api.MailHeader
import hearth.android.core.api.Mailbox
import hearth.android.core.cache.CacheJson
import hearth.android.core.cache.HearthCache
import hearth.android.core.cache.MailHeaderEntity
import hearth.android.core.cache.OutboxEntity
import hearth.android.core.cache.PollStateEntity
import hearth.android.core.cache.toEntity
import hearth.android.core.cache.toModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** A cached list and when it was fetched (epoch millis). */
data class CachedList<T>(val items: List<T>, val fetchedAt: Long)

/** A file picked on the phone for a queued message: its content URI (persistable), name, type, size. */
@Serializable
data class OutboxAttachment(val uri: String, val name: String, val type: String? = null, val size: Long = -1)

/** A message in the outbox, as the screens and the sender see it. */
data class OutboxItem(
    val id: Long = 0,
    val to: List<String>,
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val text: String = "",
    val from: String? = null,
    /** The person picked [from] in the menu (sent as `from_chosen`); false: the menu's default, which the suite may change. */
    val fromChosen: Boolean = false,
    val inReplyTo: String? = null,
    val attachments: List<OutboxAttachment> = emptyList(),
    val driveIds: List<Long> = emptyList(),
    val createdAt: Long = System.currentTimeMillis(),
    val state: String = OutboxEntity.QUEUED,
    val error: String? = null,
    val attempts: Int = 0,
    val lastTriedAt: Long? = null,
    val messageId: String? = null,
    val savedTo: String? = null,
) {
    val isPending: Boolean get() = state == OutboxEntity.QUEUED || state == OutboxEntity.SENDING
    val isFailed: Boolean get() = state == OutboxEntity.FAILED
    val isSent: Boolean get() = state == OutboxEntity.SENT
}

data class PollState(val mailbox: String, val lastUid: Long, val cursor: String? = null, val uidvalidity: Long? = null)

/**
 * What the mail feature keeps on the phone: the folders, each folder's newest headers, the outbox, the poll's
 * bookmarks. The Room implementation is [RoomMailCache]; [InMemoryMailCache] serves tests and a device without one.
 */
interface MailCache {
    suspend fun mailboxes(): CachedList<Mailbox>?
    suspend fun putMailboxes(list: List<Mailbox>, at: Long = System.currentTimeMillis())
    suspend fun headers(mailbox: String): CachedList<MailHeader>?
    /** The newest page replaces the folder's cache. */
    suspend fun putPage(mailbox: String, headers: List<MailHeader>, at: Long = System.currentTimeMillis())
    /** New or changed headers on top of what is there (the poll), trimmed to [keep]. */
    suspend fun addHeaders(mailbox: String, headers: List<MailHeader>, keep: Int = 200)
    suspend fun updateFlags(mailbox: String, uid: Long, seen: Boolean? = null, flagged: Boolean? = null)
    suspend fun remove(mailbox: String, uid: Long)
    /** Moves a folder's counts by what the phone just did; the suite's next answer replaces them. */
    suspend fun adjustCounts(mailbox: String, messages: Long = 0, unseen: Long = 0)
    suspend fun newestUid(mailbox: String): Long?
    /** The counts the poll learnt for a folder already on the phone. */
    suspend fun setCounts(mailbox: String, messages: Long, unseen: Long)
    /** A folder's unread count as it changes (null until the folder is on the phone): the account switcher shows it. */
    fun unseenWatch(mailbox: String = "INBOX"): Flow<Long?>

    suspend fun outboxAdd(item: OutboxItem): Long
    suspend fun outboxAll(): List<OutboxItem>
    suspend fun outboxPending(): List<OutboxItem>
    fun outboxWatch(): Flow<List<OutboxItem>>
    suspend fun outboxSetState(id: Long, state: String, error: String? = null, attemptsAdded: Int = 0, at: Long? = null)
    suspend fun outboxMarkSent(id: Long, messageId: String?, savedTo: String?, at: Long = System.currentTimeMillis())
    suspend fun outboxRemove(id: Long)
    suspend fun outboxForgetSentBefore(before: Long)

    suspend fun pollState(mailbox: String): PollState?
    suspend fun putPollState(state: PollState)
}

/** The cache over Room (core/cache). */
class RoomMailCache(private val cache: HearthCache) : MailCache {
    override suspend fun mailboxes(): CachedList<Mailbox>? {
        val at = cache.fetchedAt(HearthCache.MAILBOXES_KEY) ?: return null
        return CachedList(cache.mail.mailboxes().map { it.toModel() }, at)
    }
    override suspend fun putMailboxes(list: List<Mailbox>, at: Long) { cache.mail.replaceMailboxes(list.mapIndexed { i, m -> m.toEntity(i) }); cache.stamp(HearthCache.MAILBOXES_KEY, at) }
    override suspend fun headers(mailbox: String): CachedList<MailHeader>? {
        val at = cache.fetchedAt(HearthCache.mailKey(mailbox)) ?: return null
        return CachedList(cache.mail.headers(mailbox).map { it.toModel() }, at)
    }
    override suspend fun putPage(mailbox: String, headers: List<MailHeader>, at: Long) { cache.mail.replaceHeaders(mailbox, headers.map { it.toEntity(mailbox) }); cache.stamp(HearthCache.mailKey(mailbox), at) }
    override suspend fun addHeaders(mailbox: String, headers: List<MailHeader>, keep: Int) {
        if (headers.isEmpty()) return
        cache.mail.insertHeaders(headers.map { it.toEntity(mailbox) })
        cache.mail.trimTo(mailbox, keep)
        if (cache.fetchedAt(HearthCache.mailKey(mailbox)) == null) cache.stamp(HearthCache.mailKey(mailbox))
    }
    override suspend fun updateFlags(mailbox: String, uid: Long, seen: Boolean?, flagged: Boolean?) = cache.mail.updateFlags(mailbox, uid, seen, flagged)
    override suspend fun remove(mailbox: String, uid: Long) = cache.mail.remove(mailbox, uid)
    override suspend fun adjustCounts(mailbox: String, messages: Long, unseen: Long) = cache.mail.adjustCounts(mailbox, messages, unseen)
    override suspend fun newestUid(mailbox: String): Long? = cache.mail.newestUid(mailbox)
    override suspend fun setCounts(mailbox: String, messages: Long, unseen: Long) { cache.mail.setCounts(mailbox, messages, unseen) }
    override fun unseenWatch(mailbox: String): Flow<Long?> = cache.mail.watchUnseen(mailbox)

    override suspend fun outboxAdd(item: OutboxItem): Long = cache.outbox.insert(item.toEntity())
    override suspend fun outboxAll(): List<OutboxItem> = cache.outbox.all().map { it.toItem() }
    override suspend fun outboxPending(): List<OutboxItem> = cache.outbox.pending().map { it.toItem() }
    override fun outboxWatch(): Flow<List<OutboxItem>> = cache.outbox.watch().map { rows -> rows.map { it.toItem() } }
    override suspend fun outboxSetState(id: Long, state: String, error: String?, attemptsAdded: Int, at: Long?) = cache.outbox.setState(id, state, error, attemptsAdded, at)
    override suspend fun outboxMarkSent(id: Long, messageId: String?, savedTo: String?, at: Long) = cache.outbox.markSent(id, messageId, savedTo, at)
    override suspend fun outboxRemove(id: Long) = cache.outbox.remove(id)
    override suspend fun outboxForgetSentBefore(before: Long) = cache.outbox.forgetSentBefore(before)

    override suspend fun pollState(mailbox: String): PollState? = cache.poll.get(mailbox)?.let { PollState(it.mailbox, it.lastUid, it.cursor, it.uidvalidity) }
    override suspend fun putPollState(state: PollState) = cache.poll.put(PollStateEntity(state.mailbox, state.lastUid, state.cursor, state.uidvalidity))

    companion object {
        private val attachmentsSerializer = ListSerializer(OutboxAttachment.serializer())
        fun OutboxItem.toEntity() = OutboxEntity(
            id = id, to = CacheJson.encode(to), cc = CacheJson.encode(cc), bcc = CacheJson.encode(bcc), subject = subject, text = text, sender = from, inReplyTo = inReplyTo,
            attachments = HearthJson.encodeToString(attachmentsSerializer, this.attachments), driveIds = CacheJson.encodeLongs(driveIds), createdAt = createdAt, state = state, error = error,
            attempts = attempts, lastTriedAt = lastTriedAt, messageId = messageId, savedTo = savedTo, fromChosen = fromChosen,
        )
        fun OutboxEntity.toItem() = OutboxItem(
            id = id, to = CacheJson.decode(to), cc = CacheJson.decode(cc), bcc = CacheJson.decode(bcc), subject = subject, text = text, from = sender, inReplyTo = inReplyTo,
            attachments = runCatching { HearthJson.decodeFromString(attachmentsSerializer, this.attachments) }.getOrDefault(emptyList()), driveIds = CacheJson.decodeLongs(driveIds), createdAt = createdAt,
            state = state, error = error, attempts = attempts, lastTriedAt = lastTriedAt, messageId = messageId, savedTo = savedTo, fromChosen = fromChosen == true,
        )
    }
}

/** Everything in memory: tests, previews. */
class InMemoryMailCache(private val clock: () -> Long = { System.currentTimeMillis() }) : MailCache {
    private val boxesFlow = MutableStateFlow<CachedList<Mailbox>?>(null)
    private var boxes: CachedList<Mailbox>?
        get() = boxesFlow.value
        set(v) { boxesFlow.value = v }
    private val pages = mutableMapOf<String, CachedList<MailHeader>>()
    private val outbox = MutableStateFlow<List<OutboxItem>>(emptyList())
    private var nextId = 1L
    private val polls = mutableMapOf<String, PollState>()

    override suspend fun mailboxes() = boxes
    override suspend fun putMailboxes(list: List<Mailbox>, at: Long) { boxes = CachedList(list, at) }
    override suspend fun headers(mailbox: String) = pages[mailbox]
    override suspend fun putPage(mailbox: String, headers: List<MailHeader>, at: Long) { pages[mailbox] = CachedList(headers.sortedByDescending { it.uid }, at) }
    override suspend fun addHeaders(mailbox: String, headers: List<MailHeader>, keep: Int) {
        val old = pages[mailbox]
        val merged = ((old?.items ?: emptyList()).filter { h -> headers.none { it.uid == h.uid } } + headers).sortedByDescending { it.uid }.take(keep)
        pages[mailbox] = CachedList(merged, old?.fetchedAt ?: clock())
    }
    override suspend fun updateFlags(mailbox: String, uid: Long, seen: Boolean?, flagged: Boolean?) {
        val old = pages[mailbox] ?: return
        pages[mailbox] = old.copy(items = old.items.map { h -> if (h.uid == uid) h.copy(flags = h.flags.copy(seen = seen ?: h.flags.seen, flagged = flagged ?: h.flags.flagged)) else h })
    }
    override suspend fun remove(mailbox: String, uid: Long) { pages[mailbox]?.let { old -> pages[mailbox] = old.copy(items = old.items.filterNot { it.uid == uid }) } }
    override suspend fun newestUid(mailbox: String): Long? = pages[mailbox]?.items?.maxOfOrNull { it.uid }
    override suspend fun setCounts(mailbox: String, messages: Long, unseen: Long) {
        val old = boxes ?: return
        boxes = old.copy(items = old.items.map { b -> if (b.name == mailbox) b.copy(messages = messages, unseen = unseen) else b })
    }
    override fun unseenWatch(mailbox: String): Flow<Long?> = boxesFlow.map { l -> l?.items?.firstOrNull { it.name == mailbox }?.unseen }
    override suspend fun adjustCounts(mailbox: String, messages: Long, unseen: Long) {
        val old = boxes ?: return
        boxes = old.copy(items = old.items.map { b -> if (b.name == mailbox) b.copy(messages = (b.messages + messages).coerceAtLeast(0), unseen = (b.unseen + unseen).coerceAtLeast(0)) else b })
    }

    override suspend fun outboxAdd(item: OutboxItem): Long { val id = nextId++; outbox.value = outbox.value + item.copy(id = id); return id }
    override suspend fun outboxAll() = outbox.value.sortedByDescending { it.createdAt }
    override suspend fun outboxPending() = outbox.value.filter { it.isPending }.sortedBy { it.createdAt }
    override fun outboxWatch(): Flow<List<OutboxItem>> = outbox.map { it.sortedByDescending { i -> i.createdAt } }
    override suspend fun outboxSetState(id: Long, state: String, error: String?, attemptsAdded: Int, at: Long?) {
        outbox.value = outbox.value.map { if (it.id == id) it.copy(state = state, error = error, attempts = it.attempts + attemptsAdded, lastTriedAt = at ?: it.lastTriedAt) else it }
    }
    override suspend fun outboxMarkSent(id: Long, messageId: String?, savedTo: String?, at: Long) {
        outbox.value = outbox.value.map { if (it.id == id) it.copy(state = OutboxEntity.SENT, error = null, messageId = messageId, savedTo = savedTo, lastTriedAt = at) else it }
    }
    override suspend fun outboxRemove(id: Long) { outbox.value = outbox.value.filterNot { it.id == id } }
    override suspend fun outboxForgetSentBefore(before: Long) { outbox.value = outbox.value.filterNot { it.isSent && (it.lastTriedAt ?: 0) < before } }

    override suspend fun pollState(mailbox: String) = polls[mailbox]
    override suspend fun putPollState(state: PollState) { polls[state.mailbox] = state }
}
