package hearth.android.feature.contacts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import hearth.android.core.api.ApiError
import hearth.android.core.api.userMessage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class ContactsListState(
    val all: List<Contact> = emptyList(),
    val query: String = "",
    val label: String? = null,
    val favoritesOnly: Boolean = false,
    val labels: List<LabelCount> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val fetchedAt: Long? = null,
    val error: String? = null,
    val notice: String? = null,
    val pending: List<PendingOp> = emptyList(),
    /** What an earlier version imported to keep on this phone only, mixed into the list until uploaded (0.16.0). */
    val phone: List<Contact> = emptyList(),
    /** The one-time upload offer for [phone] was answered Not now. */
    val legacyDismissed: Boolean = true,
    /** Something was uploaded from this phone before: the menu says Update. */
    val everUploaded: Boolean = false,
) {
    val shown: List<Contact> get() = ContactFilter.apply(all + phone, query, label, favoritesOnly)
    val narrowed: Boolean get() = query.isNotBlank() || label != null || favoritesOnly
}

class ContactsListViewModel(private val repo: ContactsRepository) : ViewModel() {
    private val _state = MutableStateFlow(ContactsListState())
    val state: StateFlow<ContactsListState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val c = repo.cached()
            _state.update { it.copy(all = c.contacts, fetchedAt = c.fetchedAt, labels = ContactFilter.labels(c.contacts), pending = repo.pending(), loading = c.fetchedAt == null, phone = repo.phoneContacts(),
                legacyDismissed = repo.uploads.legacyOfferDismissed(), everUploaded = repo.everUploaded()) }
            refresh()
        }
        // a change made on another screen (or sent by the background job): read the copy again
        viewModelScope.launch { repo.version.drop(1).collect { reread() } }
        viewModelScope.launch { repo.phone.version.drop(1).collect { val p = repo.phoneContacts(); _state.update { it.copy(phone = p) } } }
        viewModelScope.launch { repo.uploadProgress.collect { val e = repo.everUploaded(); _state.update { it.copy(everUploaded = e) } } }
    }

    private suspend fun reread() {
        val c = repo.cached()
        _state.update { it.copy(all = c.contacts, fetchedAt = c.fetchedAt ?: it.fetchedAt, pending = repo.pending()) }
    }

    fun refresh() {
        viewModelScope.launch {
            _state.update { it.copy(refreshing = it.all.isNotEmpty() || it.fetchedAt != null, loading = it.all.isEmpty() && it.fetchedAt == null, error = null) }
            runCatching { repo.sync() }
            runCatching { repo.refresh() }
                .onSuccess { list -> _state.update { it.copy(all = list, loading = false, refreshing = false, fetchedAt = System.currentTimeMillis()) } }
                .onFailure { e -> _state.update { it.copy(loading = false, refreshing = false, error = e.userMessage()) } }
            val labels = repo.labels()
            _state.update { it.copy(labels = labels, pending = repo.pending()) }
        }
    }

    fun search(q: String) = _state.update { it.copy(query = q) }
    fun filterLabel(l: String?) = _state.update { it.copy(label = l, favoritesOnly = false) }
    fun favorites(on: Boolean) = _state.update { it.copy(favoritesOnly = on, label = null) }

    fun star(c: Contact, on: Boolean) = viewModelScope.launch { repo.setStar(c.uid, on); runCatching { repo.sync() } }
    fun retry(op: PendingOp, force: Boolean = false) = viewModelScope.launch { repo.retry(op.id, force); runCatching { repo.sync() }; reread() }
    fun discard(op: PendingOp) = viewModelScope.launch { repo.discard(op.id); reread(); runCatching { repo.refresh() } }

    fun imported(text: String, name: String?) {
        viewModelScope.launch {
            _state.update { it.copy(refreshing = true) }
            runCatching { repo.import(text, name) }
                .onSuccess { r -> _state.update { it.copy(notice = "Imported: ${r.added} added, ${r.existed} already there" + if (r.failed > 0) ", ${r.failed} failed" else "") }; refresh() }
                .onFailure { e -> _state.update { it.copy(refreshing = false, error = e.userMessage()) } }
        }
    }
    fun noticeShown() = _state.update { it.copy(notice = null) }

    fun dismissLegacyOffer() = viewModelScope.launch { repo.uploads.dismissLegacyOffer(); _state.update { it.copy(legacyDismissed = true) } }

    fun removePhoneImports() = viewModelScope.launch {
        val n = state.value.phone.size
        repo.removePhoneImports()
        _state.update { it.copy(phone = emptyList(), notice = if (n == 1) "1 phone import removed" else "$n phone imports removed") }
    }
}

data class ContactState(
    val contact: Contact? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val deleted: Boolean = false,
    val pending: List<PendingOp> = emptyList(),
    /** The card's photo (a small copy), when it has one. */
    val photo: ByteArray? = null,
    val photoBusy: Boolean = false,
    val notice: String? = null,
)

/** One card: the phone's copy at once, the whole card from the suite after. */
class ContactViewModel(private val repo: ContactsRepository, private val uid: String) : ViewModel() {
    private val _state = MutableStateFlow(ContactState())
    val state: StateFlow<ContactState> = _state.asStateFlow()

    init {
        load()
        viewModelScope.launch {
            repo.version.drop(1).collect {
                val u = currentUid()
                val c = repo.cachedContact(u)
                _state.update { it.copy(contact = c ?: it.contact, pending = repo.pending().filter { o -> o.uid == u }) }
            }
        }
    }

    /** A card made on the phone gets the suite's uid once sent: follow it. */
    private fun currentUid(): String = repo.current(_state.value.contact?.uid ?: uid)

    fun load() {
        viewModelScope.launch {
            val uid = currentUid()
            repo.cachedContact(uid)?.let { c -> _state.update { it.copy(contact = c, loading = !c.isFull) }; showPhoto(c, fetch = false) }
            runCatching { repo.get(uid) }
                .onSuccess { c -> _state.update { it.copy(contact = c, loading = false, error = null, pending = repo.pending().filter { o -> o.uid == c.uid }) }; showPhoto(c, fetch = true) }
                .onFailure { e -> _state.update { it.copy(loading = false, error = if (it.contact != null && e is ApiError && e.status == 0) null else e.userMessage()) } }
        }
    }

    private suspend fun showPhoto(c: Contact, fetch: Boolean) {
        val p = if (fetch) runCatching { repo.photo(c) }.getOrNull() else repo.cachedPhoto(c)
        if (p != null || (fetch && !c.photoStored)) _state.update { it.copy(photo = p) }
    }

    /** A picked image, made to fit already ([PhotoBytes.forUpload]), as the card's photo on the suite. */
    fun setPhoto(bytes: ByteArray?) {
        val c = _state.value.contact ?: return
        if (bytes == null) { _state.update { it.copy(error = "That picture could not be read.") }; return }
        viewModelScope.launch {
            _state.update { it.copy(photoBusy = true, error = null) }
            runCatching { repo.setPhoto(repo.current(c.uid), bytes) }
                .onSuccess { after -> _state.update { it.copy(contact = after.takeIf { a -> a.isFull } ?: it.contact?.copy(etag = after.etag, hasPhoto = true, photo = after.photo), photoBusy = false, photo = repo.cachedPhoto(after), notice = "Photo saved") } }
                .onFailure { e -> _state.update { it.copy(photoBusy = false, error = e.userMessage()) } }
        }
    }

    fun removePhoto() {
        val c = _state.value.contact ?: return
        viewModelScope.launch {
            _state.update { it.copy(photoBusy = true, error = null) }
            runCatching { repo.removePhoto(repo.current(c.uid)) }
                .onSuccess { after -> _state.update { it.copy(contact = it.contact?.copy(etag = after.etag, hasPhoto = false, photo = null), photoBusy = false, photo = null, notice = "Photo removed") } }
                .onFailure { e -> _state.update { it.copy(photoBusy = false, error = e.userMessage()) } }
        }
    }
    fun noticeShown() = _state.update { it.copy(notice = null) }

    fun star(on: Boolean) { val c = _state.value.contact ?: return; viewModelScope.launch { repo.setStar(repo.current(c.uid), on); _state.update { it.copy(contact = c.copy(starred = on)) }; runCatching { repo.sync() } } }
    fun delete() { val c = _state.value.contact ?: return; viewModelScope.launch { repo.delete(repo.current(c.uid)); _state.update { it.copy(deleted = true) }; runCatching { repo.sync() } } }
}

data class ContactEditState(val form: ContactForm = ContactForm(), val etag: String? = null, val loading: Boolean = false, val saved: String? = null, val error: String? = null)

/** The form for a new card ([uid] null) or a card's edit. Save writes to the phone's copy and queues the change. */
class ContactEditViewModel(private val repo: ContactsRepository, uid0: String?) : ViewModel() {
    private val uid: String? = uid0?.let { repo.current(it) }
    private val _state = MutableStateFlow(ContactEditState(loading = uid != null))
    val state: StateFlow<ContactEditState> = _state.asStateFlow()

    init {
        if (uid != null) viewModelScope.launch {
            val c = repo.cachedContact(uid)?.takeIf { it.isFull || it.isLocal } ?: runCatching { repo.get(uid) }.getOrNull() ?: repo.cachedContact(uid)
            if (c == null) _state.update { it.copy(loading = false, error = "That contact is not on this phone and the suite did not answer.") }
            else _state.update { it.copy(form = ContactForm.of(c), etag = c.etag, loading = false) }
        }
    }

    fun edit(f: (ContactForm) -> ContactForm) = _state.update { it.copy(form = f(it.form)) }

    fun save() {
        val s = _state.value
        if (s.form.isEmpty) { _state.update { it.copy(error = "Give the contact a name, a phone or an email.") }; return }
        if (!s.form.birthdayOk) { _state.update { it.copy(error = "The birthday is YYYY-MM-DD (or --MM-DD without the year).") }; return }
        viewModelScope.launch {
            val c = if (uid == null) repo.create(s.form.toWrite()) else repo.update(repo.current(uid), s.form.toWrite(s.etag))
            _state.update { it.copy(saved = c.uid) }
            runCatching { repo.sync() }
        }
    }
}

data class TrashState(val items: List<Contact> = emptyList(), val loading: Boolean = true, val error: String? = null, val notice: String? = null)

class ContactsTrashViewModel(private val repo: ContactsRepository) : ViewModel() {
    private val _state = MutableStateFlow(TrashState())
    val state: StateFlow<TrashState> = _state.asStateFlow()
    init { load() }
    fun load() = viewModelScope.launch {
        _state.update { it.copy(loading = true, error = null) }
        runCatching { repo.trash() }.onSuccess { l -> _state.update { it.copy(items = l, loading = false) } }.onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
    }
    /** Every card in the trash, for good: the suite says how many went and how many could not. */
    fun emptyTrash() = viewModelScope.launch {
        _state.update { it.copy(loading = true, error = null) }
        runCatching { repo.emptyTrash() }
            .onSuccess { r -> _state.update { it.copy(notice = "Deleted for good: ${r.deleted}" + if (r.failed > 0) ", ${r.failed} could not be deleted" else "") }; load() }
            .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
    }

    fun destroy(c: Contact) = viewModelScope.launch {
        runCatching { repo.destroy(c.uid) }
            .onSuccess { _state.update { s -> s.copy(items = s.items.filterNot { it.uid == c.uid }, notice = "${c.shownName} deleted for good") } }
            .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
    }

    fun restore(c: Contact) = viewModelScope.launch {
        runCatching { repo.restore(c.uid) }
            .onSuccess { _state.update { s -> s.copy(items = s.items.filterNot { it.uid == c.uid }, notice = "${c.shownName} is back") }; runCatching { repo.refresh() } }
            .onFailure { e -> _state.update { it.copy(error = e.userMessage()) } }
    }
    fun noticeShown() = _state.update { it.copy(notice = null) }
}
