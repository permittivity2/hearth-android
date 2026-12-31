package hearth.android.feature.contacts

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import hearth.android.core.api.ApiError
import hearth.android.core.api.HearthJson
import hearth.android.core.api.apiCall
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import java.security.MessageDigest

/**
 * 0.16.0, Gardner's decision: the phone's contacts are uploaded INTO the Hearth address book (they used to stay on the
 * phone only). Nothing is uploaded without the preview's confirmation. Every card carries a UID made from the phone
 * contact's lookup key, and the phone remembers which lookup key went up as which card with which content, so running
 * the import again updates instead of adding twice (and contacts-import itself skips a UID that is there already).
 */
const val SERVER_NOTICE = "These contacts will be stored on your Hearth server in your address book."

/** The words of the one-time offer for contacts kept the old way (before 0.16.0) on this phone only. */
fun legacyOffer(n: Int): String = if (n == 1) "You have 1 contact saved only on this phone. Upload it to Hearth?" else "You have $n contacts saved only on this phone. Upload them to Hearth?"

/** An account the phone's address book holds contacts of (Google, Samsung, the SIM, the phone itself). */
data class PhoneAccount(val type: String, val name: String, val count: Int = 0) {
    val key: String get() = "$type\u0000$name"
    /** In words: "Google · ann@gmail.com", "Samsung account", "SIM", "This phone". */
    val label: String get() {
        val kind = when {
            type.isBlank() -> "This phone"
            type == "com.google" -> "Google"
            type.startsWith("com.osp.app.signin") || type.contains("samsung", true) -> "Samsung"
            type.contains("sim", true) || type.contains("icc", true) -> "SIM"
            type.contains("exchange", true) || type.contains("eas", true) -> "Exchange"
            type.contains("whatsapp", true) -> "WhatsApp"
            type.contains("telegram", true) -> "Telegram"
            type.contains("local", true) || type.contains("phone", true) -> "This phone"
            else -> type.substringAfterLast('.').replaceFirstChar { it.uppercase() }
        }
        return if (name.isBlank() || name.equals(kind, true) || type.isBlank()) kind else "$kind · $name"
    }
}

/** One contact of the phone as the preview lists it: the card, the accounts it comes from, its photo when asked for. */
data class PhoneEntry(val key: String, val contact: Contact, val accounts: Set<String> = emptySet(), val photo: ByteArray? = null) {
    val name: String get() = contact.shownName
    override fun equals(other: Any?): Boolean = other is PhoneEntry && other.key == key && other.contact == contact && other.accounts == accounts && other.photo.contentEqualsOrNull(photo)
    override fun hashCode(): Int = key.hashCode()
}
private fun ByteArray?.contentEqualsOrNull(o: ByteArray?) = if (this == null) o == null else o != null && contentEquals(o)

/** What the phone's address book holds: the contacts and the accounts they come from. */
data class PhoneBook(val entries: List<PhoneEntry>, val accounts: List<PhoneAccount>)

object PhoneUid {
    /** The card's UID on the server for a phone contact: stable for its lookup key, so an import is never added twice. */
    fun of(key: String): String = "android-" + sha1(key).take(32)
    fun sha1(s: String): String = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
    fun sha256(b: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
}

/** A phone contact as a vCard 3.0 card (what contacts-import takes) and as a contacts-update body. */
object VCardWriter {
    fun esc(s: String): String = s.replace("\\", "\\\\").replace("\r\n", "\n").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")

    /** Long lines folded at 75 octets as RFC 6350 asks (continuation lines start with a space). */
    private fun fold(line: String): String {
        val b = line.toByteArray()
        if (b.size <= 75) return line
        val out = StringBuilder(); var cur = StringBuilder(); var n = 0
        for (ch in line) {
            val w = ch.toString().toByteArray().size
            if (n + w > (if (out.isEmpty()) 75 else 74)) { out.append(cur).append("\r\n "); cur = StringBuilder(); n = 0 }
            cur.append(ch); n += w
        }
        return out.append(cur).toString()
    }

    fun card(uid: String, c: Contact, photo: ByteArray? = null): String {
        val l = mutableListOf("BEGIN:VCARD", "VERSION:3.0", "UID:" + esc(uid))
        val n = c.n
        val fn = c.name.ifBlank { listOfNotNull(n?.given, n?.family).filter { it.isNotBlank() }.joinToString(" ") }.ifBlank { c.org ?: c.firstEmail ?: c.firstTel ?: "" }
        l += "FN:" + esc(fn)
        l += "N:" + listOf(n?.family, n?.given, n?.additional, n?.prefix, n?.suffix).joinToString(";") { esc(it.orEmpty()) }
        c.nickname?.takeIf { it.isNotBlank() }?.let { l += "NICKNAME:" + esc(it) }
        c.org?.takeIf { it.isNotBlank() }?.let { l += "ORG:" + esc(it) }
        c.title?.takeIf { it.isNotBlank() }?.let { l += "TITLE:" + esc(it) }
        c.emails.filter { it.value.isNotBlank() }.forEach { e -> l += "EMAIL;TYPE=" + listOfNotNull("INTERNET", e.type?.uppercase(), if (e.pref) "PREF" else null).joinToString(",") + ":" + esc(e.value.trim()) }
        c.tels.filter { it.value.isNotBlank() }.forEach { t -> l += "TEL;TYPE=" + listOfNotNull(t.type?.uppercase() ?: "VOICE", if (t.pref) "PREF" else null).joinToString(",") + ":" + esc(t.value.trim()) }
        c.addresses.forEach { a -> l += "ADR;TYPE=" + (a.type ?: "home").uppercase() + ":" + listOf(a.pobox, a.ext, a.street, a.city, a.region, a.code, a.country).joinToString(";") { esc(it.orEmpty()) } }
        c.urls.filter { it.value.isNotBlank() }.forEach { u -> l += "URL:" + esc(u.value) }
        c.birthday?.takeIf { it.isNotBlank() }?.let { l += "BDAY:" + it.trim() }
        c.note?.takeIf { it.isNotBlank() }?.let { l += "NOTE:" + esc(it) }
        if (photo != null && photo.isNotEmpty()) l += "PHOTO;ENCODING=b;TYPE=JPEG:" + java.util.Base64.getEncoder().encodeToString(photo)
        l += "END:VCARD"
        return l.joinToString("\r\n", postfix = "\r\n") { fold(it) }
    }

    /** The contacts-update body: every field the phone has, lists whole (what the phone holds now wins). */
    fun write(c: Contact, photo: ByteArray? = null): ContactWrite {
        val n = c.n
        return ContactWrite(
            given = n?.given.orEmpty(), family = n?.family.orEmpty(), prefix = n?.prefix.orEmpty(), additional = n?.additional.orEmpty(), suffix = n?.suffix.orEmpty(),
            name = if (n == null) c.name else null,
            nickname = c.nickname.orEmpty(), org = c.org.orEmpty(), title = c.title.orEmpty(), birthday = c.birthday.orEmpty(), note = c.note.orEmpty(),
            emails = c.emails.filter { it.value.isNotBlank() }.map { TypedWrite(it.value.trim(), it.type, it.pref) },
            tels = c.tels.filter { it.value.isNotBlank() }.map { TypedWrite(it.value.trim(), it.type, it.pref) },
            urls = c.urls.filter { it.value.isNotBlank() }.map { TypedWrite(it.value.trim(), it.type) },
            addresses = c.addresses.map { AddressWrite(it.street, it.city, it.region, it.code, it.country, it.type ?: "home") },
            photo = photo?.takeIf { it.isNotEmpty() }?.let { "data:image/jpeg;base64," + java.util.Base64.getEncoder().encodeToString(it) },
        )
    }

    /** What decides "changed since the last upload": the card's text with the photo's hash in place of its bytes. */
    fun hash(c: Contact, photo: ByteArray?): String = PhoneUid.sha256((card("-", c) + (photo?.let { PhoneUid.sha256(it) } ?: "")).toByteArray())
}

// ---- what the phone remembers -------------------------------------------------------------------------------------------

/** A phone contact uploaded: its lookup key, the card's UID on the server, the content's hash then. */
@Entity(tableName = "phone_uploads")
data class UploadedRow(@PrimaryKey val key: String, val uid: String, val hash: String, val at: Long)

/** One card waiting to go up (the confirmed preview): processed in [seq] order, kept until done so a run resumes. */
@Entity(tableName = "upload_queue")
data class UploadQueueRow(
    @PrimaryKey val key: String,
    val seq: Int,
    val name: String,
    val uid: String,
    val vcard: String,
    /** The contacts-update body as JSON. */
    val write: String,
    val hash: String,
    /** True: it was uploaded before (an update), false: new. */
    val update: Boolean,
    val state: String = QUEUED,
    val error: String? = null,
) {
    companion object { const val QUEUED = "queued"; const val DONE = "done"; const val FAILED = "failed" }
}

@Dao
interface UploadDao {
    @Query("SELECT * FROM phone_uploads") suspend fun uploaded(): List<UploadedRow>
    @Upsert suspend fun putUploaded(rows: List<UploadedRow>)
    @Query("SELECT * FROM upload_queue ORDER BY seq") suspend fun queue(): List<UploadQueueRow>
    @Query("SELECT * FROM upload_queue ORDER BY seq") fun queueWatch(): Flow<List<UploadQueueRow>>
    @Upsert suspend fun putQueue(rows: List<UploadQueueRow>)
    @Query("DELETE FROM upload_queue") suspend fun clearQueue()
    @Transaction suspend fun replaceQueue(rows: List<UploadQueueRow>) { clearQueue(); putQueue(rows) }
}

/** Where a run's progress stands: how many of the queue are done, failed, waiting. */
data class UploadProgress(val total: Int = 0, val done: Int = 0, val failed: Int = 0, val errors: List<String> = emptyList()) {
    val waiting: Int get() = total - done - failed
    val active: Boolean get() = total > 0 && waiting > 0
    val finished: Boolean get() = total > 0 && waiting == 0
    companion object {
        fun of(rows: List<UploadQueueRow>) = UploadProgress(rows.size, rows.count { it.state == UploadQueueRow.DONE }, rows.count { it.state == UploadQueueRow.FAILED },
            rows.filter { it.state == UploadQueueRow.FAILED }.mapNotNull { r -> r.error?.let { "${r.name}: $it" } }.take(20))
    }
}

interface PhoneUploadStore {
    suspend fun uploaded(): Map<String, UploadedRow>
    suspend fun markUploaded(rows: List<UploadedRow>)
    suspend fun queue(): List<UploadQueueRow>
    suspend fun replaceQueue(rows: List<UploadQueueRow>)
    suspend fun updateQueue(rows: List<UploadQueueRow>)
    suspend fun clearQueue()
    val progress: Flow<UploadProgress>
    /** The one-time offer for the old on-this-phone contacts was answered "Not now". */
    suspend fun legacyOfferDismissed(): Boolean
    suspend fun dismissLegacyOffer()
}

class RoomPhoneUploadStore(private val db: ContactsDatabase) : PhoneUploadStore {
    private val dao get() = db.uploadDao()
    override suspend fun uploaded() = dao.uploaded().associateBy { it.key }
    override suspend fun markUploaded(rows: List<UploadedRow>) = dao.putUploaded(rows)
    override suspend fun queue() = dao.queue()
    override suspend fun replaceQueue(rows: List<UploadQueueRow>) = dao.replaceQueue(rows)
    override suspend fun updateQueue(rows: List<UploadQueueRow>) = dao.putQueue(rows)
    override suspend fun clearQueue() = dao.clearQueue()
    override val progress: Flow<UploadProgress> get() = dao.queueWatch().map { UploadProgress.of(it) }
    override suspend fun legacyOfferDismissed() = db.dao().meta(LEGACY_DISMISSED) != null
    override suspend fun dismissLegacyOffer() = db.dao().putMeta(MetaRow(LEGACY_DISMISSED, System.currentTimeMillis()))
    companion object { const val LEGACY_DISMISSED = "legacy_offer_dismissed" }
}

class InMemoryPhoneUploadStore : PhoneUploadStore {
    val mapping = linkedMapOf<String, UploadedRow>()
    private val q = MutableStateFlow<List<UploadQueueRow>>(emptyList())
    private var dismissed = false
    override suspend fun uploaded() = mapping.toMap()
    override suspend fun markUploaded(rows: List<UploadedRow>) { rows.forEach { mapping[it.key] = it } }
    override suspend fun queue() = q.value.sortedBy { it.seq }
    override suspend fun replaceQueue(rows: List<UploadQueueRow>) { q.value = rows }
    override suspend fun updateQueue(rows: List<UploadQueueRow>) { val by = rows.associateBy { it.key }; q.value = q.value.map { by[it.key] ?: it } + rows.filter { r -> q.value.none { it.key == r.key } } }
    override suspend fun clearQueue() { q.value = emptyList() }
    override val progress: Flow<UploadProgress> get() = q.asStateFlow().map { UploadProgress.of(it) }
    override suspend fun legacyOfferDismissed() = dismissed
    override suspend fun dismissLegacyOffer() { dismissed = true }
}

// ---- the preview ---------------------------------------------------------------------------------------------------------

/** How a phone contact stands against what was uploaded before. */
enum class UploadKind { NEW, CHANGED, SAME }

/**
 * The preview's choices, pure: which accounts are included, which contacts are ticked (all by default), the search,
 * photos (off by default). [kinds] says per contact whether it is new, changed or the same as uploaded before.
 */
data class PhoneSelection(
    val book: PhoneBook,
    val kinds: Map<String, UploadKind> = emptyMap(),
    val accounts: Set<String> = book.accounts.map { it.key }.toSet(),
    val unticked: Set<String> = emptySet(),
    val query: String = "",
    val photos: Boolean = false,
) {
    /** The contacts of the included accounts (one with no account the preview lists is always in). */
    val inAccounts: List<PhoneEntry> get() {
        val known = book.accounts.map { it.key }.toSet()
        return book.entries.filter { e -> e.accounts.none { it in known } || e.accounts.any { it in accounts } }
    }
    /** What the list shows: the included accounts' contacts matching the search (name, email, phone). */
    val shown: List<PhoneEntry> get() {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return inAccounts
        return inAccounts.filter { e -> e.name.lowercase().contains(q) || e.contact.emails.any { it.value.lowercase().contains(q) } || e.contact.tels.any { it.value.contains(q) } }
    }
    /** What Upload sends: ticked, in an included account, and not unchanged since the last upload. */
    val chosen: List<PhoneEntry> get() = inAccounts.filter { it.key !in unticked && kinds[it.key] != UploadKind.SAME }
    val unchanged: Int get() = inAccounts.count { kinds[it.key] == UploadKind.SAME }
    val updates: Int get() = chosen.count { kinds[it.key] == UploadKind.CHANGED }
    val news: Int get() = chosen.size - updates
    fun ticked(key: String) = key !in unticked && kinds[key] != UploadKind.SAME

    fun toggle(key: String) = copy(unticked = if (key in unticked) unticked - key else unticked + key)
    fun toggleAccount(key: String) = copy(accounts = if (key in accounts) accounts - key else accounts + key)
    /** Ticks or unticks every contact the list shows now (the search narrows what "all" means). */
    fun setAllShown(on: Boolean) = copy(unticked = if (on) unticked - shown.map { it.key }.toSet() else unticked + shown.map { it.key })
    fun search(q: String) = copy(query = q)
    fun withPhotos(on: Boolean) = copy(photos = on)

    companion object {
        fun kinds(entries: List<PhoneEntry>, uploaded: Map<String, UploadedRow>, photos: Boolean): Map<String, UploadKind> = entries.associate { e ->
            val before = uploaded[e.key]
            e.key to when { before == null -> UploadKind.NEW; before.hash == VCardWriter.hash(e.contact, if (photos) e.photo else null) -> UploadKind.SAME; else -> UploadKind.CHANGED }
        }
    }
}

// ---- the upload ----------------------------------------------------------------------------------------------------------

/**
 * Sends the queue: new cards by contacts-import in batches of [batch] vCards (a batch with a refusal is sent again card by
 * card to learn which; a batch whose cards partly existed already -- the phone forgot it had sent them -- is brought up
 * to date by contacts-update), changed cards by contacts-update (a card deleted on the server meanwhile is imported
 * again). Each finished batch is written down before the next, so a stopped run resumes where it was; [stop] is asked
 * between batches (Cancel, or the system stopping the job).
 */
class PhoneUploader(
    private val api: () -> ContactsApi,
    private val store: PhoneUploadStore,
    private val batch: Int = BATCH,
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Outcome(val done: Int, val failed: Int, val left: Int, val stopped: Boolean = false, val offline: Boolean = false)

    suspend fun run(stop: () -> Boolean = { false }, onBatch: suspend (UploadProgress) -> Unit = {}): Outcome {
        var waiting = store.queue().filter { it.state == UploadQueueRow.QUEUED }
        val news = waiting.filter { !it.update }.chunked(batch)
        val updates = waiting.filter { it.update }.chunked(batch)
        try {
            for (b in news) { if (stop()) return outcome(true); sendNew(b); onBatch(UploadProgress.of(store.queue())) }
            for (b in updates) { if (stop()) return outcome(true); b.forEach { sendUpdate(it) }; onBatch(UploadProgress.of(store.queue())) }
        } catch (e: ApiError) {
            if (e.status == 0) return outcome(false).copy(offline = true)
            throw e
        } catch (e: kotlinx.serialization.SerializationException) {
            // a cut-off answer: tried again later, like a lost connection (what was written down stays done)
            return outcome(false).copy(offline = true)
        }
        return outcome(false)
    }

    private suspend fun outcome(stopped: Boolean): Outcome {
        val q = store.queue()
        return Outcome(q.count { it.state == UploadQueueRow.DONE }, q.count { it.state == UploadQueueRow.FAILED }, q.count { it.state == UploadQueueRow.QUEUED }, stopped)
    }

    private suspend fun finish(rows: List<UploadQueueRow>) {
        store.markUploaded(rows.map { UploadedRow(it.key, it.uid, it.hash, now()) })
        store.updateQueue(rows.map { it.copy(state = UploadQueueRow.DONE, error = null) })
    }
    private suspend fun fail(r: UploadQueueRow, why: String) = store.updateQueue(listOf(r.copy(state = UploadQueueRow.FAILED, error = why)))

    private suspend fun import(rows: List<UploadQueueRow>): ImportResult =
        apiCall { api().import(ImportRequest(text = rows.joinToString("") { it.vcard }, name = "phone-contacts.vcf")) }

    private suspend fun sendNew(rows: List<UploadQueueRow>) {
        val r = try { import(rows) } catch (e: ApiError) { if (e.status == 0) throw e; if (rows.size == 1) { fail(rows[0], e.why); return }; null }
        when {
            r != null && r.failed == 0 && r.existed == 0 -> finish(rows)
            r != null && r.failed == 0 -> rows.forEach { sendUpdate(it, importIfGone = false) }  // some were there already: bring them up to date
            rows.size == 1 -> fail(rows[0], "the server refused this card")
            else -> for (one in rows) sendNew(listOf(one))                                    // learn which one was refused
        }
    }

    private suspend fun sendUpdate(row: UploadQueueRow, importIfGone: Boolean = true) {
        val w = runCatching { HearthJson.decodeFromString(ContactWrite.serializer(), row.write) }.getOrNull() ?: return fail(row, "unreadable")
        try {
            apiCall { api().update(row.uid, w) }
            finish(listOf(row))
        } catch (e: ApiError) {
            when {
                e.status == 0 -> throw e
                e.isNotFound && importIfGone -> {
                    // deleted on the server since: added again (or, in the trash, left there: the person deleted it)
                    val r = runCatching { import(listOf(row)) }.getOrElse { if (it is ApiError && it.status == 0) throw it; null }
                    if (r != null && r.failed == 0) finish(listOf(row)) else fail(row, e.why)
                }
                e.isNotFound -> finish(listOf(row))  // existed in the trash: the person deleted it there; left alone
                else -> fail(row, e.why)
            }
        }
    }

    companion object {
        const val BATCH = 100

        /** The confirmed preview as queue rows, in the list's order. */
        fun queueRows(entries: List<PhoneEntry>, kinds: Map<String, UploadKind>, uploaded: Map<String, UploadedRow>, photos: Boolean): List<UploadQueueRow> =
            entries.mapIndexed { i, e ->
                val photo = if (photos) e.photo else null
                val uid = uploaded[e.key]?.uid ?: PhoneUid.of(e.key)
                UploadQueueRow(
                    key = e.key, seq = i, name = e.name, uid = uid, vcard = VCardWriter.card(uid, e.contact, photo),
                    write = HearthJson.encodeToString(ContactWrite.serializer(), VCardWriter.write(e.contact, photo)),
                    hash = VCardWriter.hash(e.contact, photo), update = kinds[e.key] == UploadKind.CHANGED,
                )
            }
    }
}

private val ApiError.why: String get() = message ?: "refused ($status)"
