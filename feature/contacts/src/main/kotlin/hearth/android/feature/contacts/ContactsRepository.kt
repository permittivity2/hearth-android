package hearth.android.feature.contacts

import hearth.android.core.api.ApiError
import hearth.android.core.api.apiCall
import hearth.android.core.api.userMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID

/** What one drain of the waiting changes did. */
data class SyncRun(val sent: Int = 0, val failed: Int = 0, val waiting: Int = 0) {
    /** Something could not reach the suite (no connection, the suite down): the background job tries again. */
    val shouldRetry: Boolean get() = waiting > 0
}

data class CachedContacts(val contacts: List<Contact>, val fetchedAt: Long?)

/**
 * The address book through the API's `contacts-*` family, the phone's copy first. A list opens from [cached] and
 * [refresh] replaces it with the suite's; every change ([create], [update], [delete], [setStar]) is made on the copy at
 * once, written down as a [PendingOp] and sent by [sync] -- now when there is a network, else by the background job
 * ([onQueued]) once there is. A change the suite refuses keeps its sentence for the person (Retry / Discard).
 */
class ContactsRepository(
    private val apiOf: () -> ContactsApi,
    val store: ContactsStore,
    /** The contacts imported from this phone: shown beside the suite's cards, never sent (see [PhoneContactsStore]). */
    val phone: PhoneContactsStore = InMemoryPhoneContactsStore(),
    /** What the suite's index offers (photos, deleting for good); everything in tests. */
    private val abilitiesOf: () -> ContactsAbilities = { ContactsAbilities.ALL },
    /** A photo made small for the phone's copy (the app: a JPEG of [PhotoBytes.THUMB] px at most). */
    private val shrink: (ByteArray) -> ByteArray = PhotoBytes::thumbnail,
    /** 0.16.0: which phone contacts went up as which cards, and the upload waiting to go. */
    val uploads: PhoneUploadStore = InMemoryPhoneUploadStore(),
    private val onQueued: () -> Unit = {},
) {
    val abilities: ContactsAbilities get() = abilitiesOf()
    /** A few photos fetched at a time while the list scrolls. */
    private val photoGate = Semaphore(3)
    private val api: ContactsApi get() = apiOf()
    /** A card made on the phone, by the uid the suite gave it once sent: screens still holding the local one follow it. */
    private val renamed = java.util.concurrent.ConcurrentHashMap<String, String>()
    fun current(uid: String): String = renamed[uid] ?: uid
    val version: Flow<Long> get() = store.version

    suspend fun cached(): CachedContacts = CachedContacts(store.contacts(), store.fetchedAt())

    /** Every card from the suite (a page of 500 at a time), with what is still waiting to be sent laid over it. */
    suspend fun refresh(): List<Contact> {
        val all = mutableListOf<Contact>()
        var offset: Int? = 0
        var guard = 0
        while (offset != null && guard++ < 200) {
            val page = apiCall { api.list(limit = PAGE, offset = offset) }
            all += page.items
            offset = page.next?.takeIf { it > (offset ?: 0) && page.items.isNotEmpty() }
        }
        store.replaceAll(ContactOps.applyPending(all, store.ops()))
        return store.contacts()
    }

    suspend fun cachedContact(uid: String): Contact? = if (uid.startsWith(Contact.PHONE_PREFIX)) phone.get(uid) else store.contact(uid)

    /** The whole card from the suite (a card still waiting to be created is the phone's own; a phone import too). */
    suspend fun get(uid: String): Contact {
        if (uid.startsWith(Contact.PHONE_PREFIX)) return phone.get(uid) ?: throw ApiError(404, "That contact is no longer imported on this phone.")
        if (uid.startsWith(Contact.LOCAL_PREFIX)) return store.contact(uid) ?: throw ApiError(404, "not found")
        val c = apiCall { api.get(uid) }
        val shown = ContactOps.applyPending(listOf(c), store.ops()).firstOrNull() ?: c
        store.put(shown)
        return shown
    }

    /** The labels in use; from the phone's copy when the suite cannot be reached. */
    suspend fun labels(): List<LabelCount> = runCatching { apiCall { api.labels() }.items }.getOrElse { ContactFilter.labels(store.contacts()) }

    suspend fun trash(): List<Contact> = apiCall { api.trash() }.items

    /** Every card in the suite's trash deleted for good (contacts-empty-trash). */
    suspend fun emptyTrash(): EmptyTrashResult = apiCall { api.emptyTrash(ConfirmBody(true)) }

    /** One card of the trash deleted for good (contacts-destroy). */
    suspend fun destroy(uid: String) { apiCall { api.destroy(uid, true) }; store.removePhoto(uid) }

    // ---- photos (contacts-photo, contacts-set-photo, contacts-remove-photo) ----

    /** A photo already on the phone for this card as it is now (its etag), or null; never asks the suite. */
    suspend fun cachedPhoto(c: Contact): ByteArray? =
        if (c.isPhoneOnly || c.isLocal) null else store.photo(c.uid, c.etag)?.takeIf { it.isNotEmpty() }

    /**
     * The card's photo: the phone's copy while the card's etag has not moved, else fetched once and kept small. A card
     * without a stored photo (or a suite without contacts-photo) has none; "none" is remembered per etag too.
     */
    suspend fun photo(c: Contact): ByteArray? {
        if (c.isPhoneOnly || c.isLocal) return null
        store.photo(c.uid, c.etag)?.let { return it.takeIf { b -> b.isNotEmpty() } }
        if (!c.photoStored || !abilities.photo) return null
        return photoGate.withPermit {
            store.photo(c.uid, c.etag)?.let { return@withPermit it.takeIf { b -> b.isNotEmpty() } }
            val bytes = try {
                apiCall { api.photo(c.uid).use { it.bytes() } }
            } catch (e: ApiError) {
                if (e.isNotFound) { store.putPhoto(c.uid, c.etag, ByteArray(0)); return@withPermit null }
                throw e
            }
            val small = runCatching { shrink(bytes) }.getOrDefault(bytes)
            store.putPhoto(c.uid, c.etag, small)
            small
        }
    }

    /**
     * A new photo for a card on the suite (needs a connection: photos do not wait in the queue). [bytes] is what the
     * suite takes -- JPEG, PNG, GIF or WebP, 2 MB at most ([PhotoBytes.forUpload] makes a picked image fit).
     */
    suspend fun setPhoto(uid: String, bytes: ByteArray, mime: String = "image/jpeg"): Contact {
        require(!uid.startsWith(Contact.PHONE_PREFIX) && !uid.startsWith(Contact.LOCAL_PREFIX)) { "This contact is not on the suite yet." }
        val a = apiCall { api.setPhoto(uid, bytes.toRequestBody(mime.toMediaType())) }
        val before = store.contact(uid) ?: Contact(uid = uid)
        val after = before.copy(etag = a.etag ?: before.etag, hasPhoto = true, photo = a.photo ?: PhotoInfo(mime = mime, bytes = bytes.size.toLong()))
        store.putPhoto(uid, after.etag, runCatching { shrink(bytes) }.getOrDefault(bytes))
        store.put(after)
        return after
    }

    suspend fun removePhoto(uid: String): Contact {
        require(!uid.startsWith(Contact.PHONE_PREFIX) && !uid.startsWith(Contact.LOCAL_PREFIX)) { "This contact is not on the suite yet." }
        val a = apiCall { api.removePhoto(uid) }
        val before = store.contact(uid) ?: Contact(uid = uid)
        val after = before.copy(etag = a.etag ?: before.etag, hasPhoto = false, photo = null)
        store.putPhoto(uid, after.etag, ByteArray(0))
        store.put(after)
        return after
    }

    // ---- the phone's contacts into the Hearth address book (0.16.0) ----

    /** What an earlier version imported to be kept on this phone only (offered for upload once, removed once uploaded). */
    suspend fun importFromPhone(read: List<Contact>): Int { phone.replaceAll(read); return phone.count() }
    suspend fun removePhoneImports() = phone.clear()
    suspend fun phoneContacts(): List<Contact> = phone.all()
    /** The old on-this-phone contacts as a book for the upload preview (no accounts: they were read before). */
    suspend fun legacyBook(): PhoneBook = PhoneBook(phone.all().map { PhoneEntry(it.uid.removePrefix(Contact.PHONE_PREFIX), it) }, emptyList())

    /** The preview of [book]: everything ticked, each contact new, changed or the same as uploaded before. */
    suspend fun preview(book: PhoneBook, photos: Boolean = false): PhoneSelection =
        PhoneSelection(book, PhoneSelection.kinds(book.entries, uploads.uploaded(), photos), photos = photos)
    /** The kinds again for photos on or off (a photo changes what counts as changed). */
    suspend fun rekind(sel: PhoneSelection, photos: Boolean): PhoneSelection = sel.copy(photos = photos, kinds = PhoneSelection.kinds(sel.book.entries, uploads.uploaded(), photos))
    /** Whether anything was ever uploaded from this phone (the menu then says Update). */
    suspend fun everUploaded(): Boolean = uploads.uploaded().isNotEmpty()

    /** The confirmed preview: its chosen contacts become the queue (nothing is sent before this). Answers how many. */
    suspend fun queueUpload(sel: PhoneSelection): Int {
        val rows = PhoneUploader.queueRows(sel.chosen, sel.kinds, uploads.uploaded(), sel.photos)
        uploads.replaceQueue(rows)
        return rows.size
    }
    val uploadProgress: Flow<UploadProgress> get() = uploads.progress

    /** Sends the queue (the app's background job calls this); then the old phone-only copies that went up are removed. */
    suspend fun runUpload(stop: () -> Boolean = { false }, onBatch: suspend (UploadProgress) -> Unit = {}): PhoneUploader.Outcome {
        val out = PhoneUploader({ api }, uploads).run(stop, onBatch)
        val up = uploads.uploaded()
        val left = phone.all()
        if (left.any { it.uid.removePrefix(Contact.PHONE_PREFIX) in up }) phone.replaceAll(left.filterNot { it.uid.removePrefix(Contact.PHONE_PREFIX) in up })
        if (out.done > 0) runCatching { refresh() }
        return out
    }
    /** Cancel: what is not sent yet is forgotten (what went up stays up, and is remembered). */
    suspend fun cancelUpload() = uploads.clearQueue()
    /** The finished run's summary was read: the queue goes. */
    suspend fun clearFinishedUpload() { if (!UploadProgress.of(uploads.queue()).active) uploads.clearQueue() }
    suspend fun restore(uid: String): Contact = apiCall { api.restore(uid) }.also { store.put(it) }
    suspend fun import(text: String, name: String?): ImportResult = apiCall { api.import(ImportRequest(text = text, name = name)) }

    // ---- changes: on the copy at once, sent in order ----

    suspend fun create(w: ContactWrite): Contact {
        val local = ContactOps.applyWrite(Contact(uid = Contact.LOCAL_PREFIX + UUID.randomUUID().toString().replace("-", "")), w.copy(etag = null))
        store.put(local)
        queue(PendingOp(kind = PendingOp.CREATE, uid = local.uid, body = PendingOp.bodyOf(w.copy(etag = null))))
        return local
    }

    suspend fun update(uid: String, w: ContactWrite): Contact {
        if (uid.startsWith(Contact.PHONE_PREFIX)) return phone.get(uid) ?: Contact(uid = uid)   // a phone import is never edited towards the suite
        val before = store.contact(uid) ?: Contact(uid = uid)
        val after = ContactOps.applyWrite(before, w)
        store.put(after)
        queue(PendingOp(kind = PendingOp.UPDATE, uid = uid, body = PendingOp.bodyOf(if (uid.startsWith(Contact.LOCAL_PREFIX)) w.copy(etag = null) else w)))
        return after
    }

    /** To the trash; a card that never reached the suite is simply forgotten with its waiting changes. */
    suspend fun delete(uid: String) {
        if (uid.startsWith(Contact.PHONE_PREFIX)) return   // "Remove phone imports" removes those
        store.remove(uid)
        if (uid.startsWith(Contact.LOCAL_PREFIX)) { store.ops().filter { it.uid == uid }.forEach { store.removeOp(it.id) }; return }
        queue(PendingOp(kind = PendingOp.DELETE, uid = uid))
    }

    suspend fun setStar(uid: String, on: Boolean) {
        if (uid.startsWith(Contact.PHONE_PREFIX)) return
        store.contact(uid)?.let { store.put(it.copy(starred = on)) }
        queue(PendingOp(kind = if (on) PendingOp.STAR else PendingOp.UNSTAR, uid = uid))
    }

    private suspend fun queue(op: PendingOp) {
        require(!op.uid.startsWith(Contact.PHONE_PREFIX)) { "a phone import is never sent" }
        store.addOp(op); onQueued()
    }

    suspend fun pending(): List<PendingOp> = store.ops()

    /** Sends the failed change again; [force] drops the etag, so a change refused as made elsewhere goes over it. */
    suspend fun retry(id: Long, force: Boolean = false) {
        val op = store.ops().firstOrNull { it.id == id } ?: return
        val body = if (force) op.write?.copy(etag = null)?.let { PendingOp.bodyOf(it) } ?: op.body else op.body
        store.updateOp(op.copy(state = PendingOp.QUEUED, error = null, conflict = false, body = body))
        onQueued()
    }

    /** Forgets a waiting change; the copy is put right by the next [refresh] (a card never created goes at once). */
    suspend fun discard(id: Long) {
        val op = store.ops().firstOrNull { it.id == id } ?: return
        store.removeOp(id)
        if (op.kind == PendingOp.CREATE) { store.remove(op.uid); store.ops().filter { it.uid == op.uid }.forEach { store.removeOp(it.id) } }
    }

    /**
     * Sends what waits, in the order made. A refusal (4xx) marks that change failed with the suite's sentence and the
     * rest go on (a change to a card whose create failed waits behind it); no connection or the suite down (0, 429,
     * 5xx) stops the run for the background job to try again.
     */
    suspend fun sync(): SyncRun = store.syncLock.withLock {
        var run = SyncRun()
        val blocked = mutableSetOf<String>()
        for (op0 in store.ops()) {
            val op = store.ops().firstOrNull { it.id == op0.id } ?: continue   // a create's success rewrote the later ops' uid
            if (op.failed) { blocked += op.uid; continue }
            if (op.uid in blocked) continue
            try {
                send(op)
                store.removeOp(op.id)
                run = run.copy(sent = run.sent + 1)
            } catch (e: Throwable) {
                // a screen closed while its save was on the way (0.8.0): the change stays waiting for the next run, never refused
                if (e is kotlinx.coroutines.CancellationException) throw e
                if (isTransient(e)) {
                    store.updateOp(op.copy(attempts = op.attempts + 1, error = e.userMessage()))
                    return@withLock run.copy(waiting = run.waiting + store.ops().count { !it.failed })
                }
                val conflict = e is ApiError && e.isConflict
                store.updateOp(op.copy(state = PendingOp.FAILED, attempts = op.attempts + 1, error = if (conflict) "Changed elsewhere meanwhile: ${e.userMessage()}" else e.userMessage(), conflict = conflict))
                blocked += op.uid
                run = run.copy(failed = run.failed + 1)
            }
        }
        run
    }

    private suspend fun send(op: PendingOp) {
        when (op.kind) {
            PendingOp.CREATE -> {
                val made = apiCall { api.create(op.write ?: ContactWrite()) }
                renamed[op.uid] = made.uid
                store.remove(op.uid)
                // the later changes to this card name it by the suite's uid from now on
                store.ops().filter { it.uid == op.uid && it.id != op.id }.forEach { store.updateOp(it.copy(uid = made.uid)) }
                store.put(ContactOps.applyPending(listOf(made), store.ops().filter { it.id != op.id }).firstOrNull() ?: made)
            }
            PendingOp.UPDATE -> {
                val w = op.write ?: ContactWrite()
                val saved = apiCall { api.update(op.uid, w) }
                store.put(ContactOps.applyPending(listOf(saved), store.ops().filter { it.id != op.id }).firstOrNull() ?: saved)
            }
            PendingOp.DELETE -> try { apiCall { api.delete(op.uid) } } catch (e: ApiError) { if (!e.isNotFound) throw e }
            PendingOp.STAR -> apiCall { api.star(op.uid) }
            PendingOp.UNSTAR -> apiCall { api.unstar(op.uid) }
        }
    }

    companion object {
        const val PAGE = 500
        fun isTransient(e: Throwable): Boolean = when (e) {
            is ApiError -> e.status == 0 || e.status == 429 || e.status >= 500
            is java.io.IOException -> true
            else -> false
        }
    }
}

/** The pure part of the changes: a write laid over a card, the waiting changes laid over the suite's list. */
object ContactOps {
    fun applyWrite(c: Contact, w: ContactWrite): Contact {
        val parts = listOf(w.prefix, w.given, w.additional, w.family, w.suffix)
        val n0 = c.n ?: NameParts()
        val n = if (parts.any { it != null }) NameParts(w.prefix ?: n0.prefix, w.given ?: n0.given, w.additional ?: n0.additional, w.family ?: n0.family, w.suffix ?: n0.suffix) else c.n
        val name = when {
            parts.any { it != null } && n != null -> listOf(n.prefix, n.given, n.additional, n.family, n.suffix).filter { it.isNotBlank() }.joinToString(" ").ifBlank { w.name ?: c.name }
            w.name != null -> w.name
            else -> c.name
        }
        val emails = w.emails?.map { Typed(it.value, it.type, it.pref == true) } ?: c.emails
        val tels = w.tels?.map { Typed(it.value, it.type, it.pref == true) } ?: c.tels
        return c.copy(
            name = name, n = n ?: c.n,
            nickname = w.nickname ?: c.nickname, org = w.org ?: c.org, title = w.title ?: c.title, birthday = w.birthday ?: c.birthday, note = w.note ?: c.note,
            emails = emails, email = emails.firstOrNull { it.pref }?.value ?: emails.firstOrNull()?.value,
            tels = tels, tel = tels.firstOrNull { it.pref }?.value ?: tels.firstOrNull()?.value,
            urls = w.urls?.map { Typed(it.value, it.type) } ?: c.urls,
            addresses = w.addresses?.map { PostalAddress(type = it.type, street = it.street, city = it.city, region = it.region, code = it.code, country = it.country) } ?: c.addresses,
            labels = w.labels ?: c.labels, starred = w.starred ?: c.starred,
        )
    }

    /** The suite's cards with the phone's waiting changes over them: made, changed, starred, deleted. */
    fun applyPending(list: List<Contact>, ops: List<PendingOp>): List<Contact> {
        val byUid = LinkedHashMap<String, Contact>().apply { list.forEach { put(it.uid, it) } }
        for (op in ops) {
            when (op.kind) {
                PendingOp.CREATE -> op.write?.let { w -> byUid[op.uid] = applyWrite(byUid[op.uid] ?: Contact(uid = op.uid), w) }
                PendingOp.UPDATE -> { val c = byUid[op.uid]; val w = op.write; if (c != null && w != null) byUid[op.uid] = applyWrite(c, w) }
                PendingOp.DELETE -> byUid.remove(op.uid)
                PendingOp.STAR -> byUid[op.uid]?.let { byUid[op.uid] = it.copy(starred = true) }
                PendingOp.UNSTAR -> byUid[op.uid]?.let { byUid[op.uid] = it.copy(starred = false) }
            }
        }
        return byUid.values.toList()
    }
}
