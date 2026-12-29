package hearth.android.app.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.AiAgreeRequest
import hearth.android.core.api.AiConsent
import hearth.android.core.api.AiConsents
import hearth.android.core.api.BlockRequest
import hearth.android.core.api.BlockResult
import hearth.android.core.api.BlockedAddress
import hearth.android.core.api.BlockedList
import hearth.android.core.api.HearthClient
import hearth.android.core.api.IdentityList
import hearth.android.core.api.IdentityRow
import hearth.android.core.api.IdentityWrite
import hearth.android.core.api.MailIdentities
import hearth.android.core.api.apiCall
import hearth.android.core.api.userMessage
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.formatStampLong
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * What the three Settings screens of 0.8.0 ask the suite (an interface, so the view models are tested without one):
 * the blocked addresses, the identities (the From lines with their name and signature) and the AI approvals.
 */
interface AccountSettingsSource {
    suspend fun blocked(q: String?): BlockedList
    suspend fun block(address: String): BlockResult
    suspend fun unblock(address: String): BlockResult
    suspend fun identities(q: String?, offset: Int, limit: Int): IdentityList
    suspend fun createIdentity(w: IdentityWrite): IdentityRow
    suspend fun updateIdentity(id: Long, w: IdentityWrite): IdentityRow
    suspend fun deleteIdentity(id: Long)
    /** The addresses the account may write from (mail-identities), for a new identity's address; null on an older suite. */
    suspend fun sendable(): MailIdentities?
    suspend fun consents(): AiConsents
    suspend fun agree(use: String, sha: String): AiConsent
    suspend fun withdraw(use: String): AiConsent

    companion object {
        fun of(client: () -> HearthClient, hasSendable: () -> Boolean): AccountSettingsSource = object : AccountSettingsSource {
            override suspend fun blocked(q: String?) = apiCall { client().api.blockedList(q?.takeIf { it.isNotBlank() }) }
            override suspend fun block(address: String) = apiCall { client().api.blockAddress(BlockRequest(address)) }
            override suspend fun unblock(address: String) = apiCall { client().api.unblockAddress(address) }
            override suspend fun identities(q: String?, offset: Int, limit: Int) = apiCall { client().api.identityList(q?.takeIf { it.isNotBlank() }, limit, offset) }
            override suspend fun createIdentity(w: IdentityWrite) = apiCall { client().api.identityCreate(w) }
            override suspend fun updateIdentity(id: Long, w: IdentityWrite) = apiCall { client().api.identityUpdate(id, w) }
            override suspend fun deleteIdentity(id: Long) { apiCall { client().api.identityDelete(id) } }
            override suspend fun sendable() = if (hasSendable()) apiCall { client().api.mailIdentities() } else null
            override suspend fun consents() = apiCall { client().api.aiConsents() }
            override suspend fun agree(use: String, sha: String) = apiCall { client().api.aiConsentAgree(use, AiAgreeRequest(sha)) }
            override suspend fun withdraw(use: String) = apiCall { client().api.aiConsentWithdraw(use) }
        }
    }
}

// ==== blocked addresses ===============================================================================================

data class BlockedState(
    val query: String = "", val loading: Boolean = true, val items: List<BlockedAddress> = emptyList(), val total: Int = 0,
    val error: String? = null, val notice: String? = null, val working: Set<String> = emptySet(),
)

/** The block list: searched by part of an address (the suite's `q`), each row with the block in words and Unblock. */
class BlockedViewModel(private val src: AccountSettingsSource) : ViewModel() {
    private val _state = MutableStateFlow(BlockedState())
    val state: StateFlow<BlockedState> = _state.asStateFlow()
    private var job: Job? = null

    init { load() }

    fun load(q: String = _state.value.query, debounceMs: Long = 0) {
        job?.cancel()
        _state.update { it.copy(query = q, loading = true, error = null) }
        job = viewModelScope.launch {
            if (debounceMs > 0) delay(debounceMs)
            runCatching { src.blocked(q) }
                .onSuccess { r -> _state.update { it.copy(loading = false, items = r.items.filter { b -> b.blocked }, total = r.total) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    /** Blocks [address]: the suite's own answer said back ("blocked", "was blocked already"), its refusal in its words. */
    fun block(address: String, done: () -> Unit = {}) {
        val a = address.trim()
        if (a.isEmpty()) return
        viewModelScope.launch {
            _state.update { it.copy(working = it.working + a.lowercase(), error = null) }
            runCatching { src.block(a) }
                .onSuccess { r -> _state.update { it.copy(working = it.working - a.lowercase(), notice = if (r.how == "already") "${r.address.ifBlank { a }} was blocked already" else "Blocked ${r.address.ifBlank { a }}: mail to it is refused from now on") }; done(); load() }
                .onFailure { e -> _state.update { it.copy(working = it.working - a.lowercase(), error = e.userMessage()) } }
        }
    }

    fun unblock(address: String) {
        viewModelScope.launch {
            _state.update { it.copy(working = it.working + address.lowercase(), error = null) }
            runCatching { src.unblock(address) }
                .onSuccess { _state.update { s -> s.copy(working = s.working - address.lowercase(), items = s.items.filterNot { it.address.equals(address, true) }, notice = "Unblocked $address: mail to it is let through again") } }
                .onFailure { e -> _state.update { it.copy(working = it.working - address.lowercase(), error = e.userMessage()) } }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockedScreen(src: AccountSettingsSource, onBack: () -> Unit) {
    val vm: BlockedViewModel = viewModel(factory = viewModelFactory { initializer { BlockedViewModel(src) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var query by rememberSaveable { mutableStateOf("") }
    var add by rememberSaveable { mutableStateOf("") }
    var confirm by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Blocked addresses") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            Text("Mail to a blocked address of yours is refused. Your own address cannot be blocked.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(add, { add = it }, label = { Text("Block an address of yours") }, singleLine = true, modifier = Modifier.weight(1f).testTag("block-field"))
                Spacer(Modifier.width(8.dp))
                Button(onClick = { vm.block(add) { add = "" } }, enabled = add.isNotBlank() && add.trim().lowercase() !in state.working, modifier = Modifier.testTag("block-button")) { Text("Block") }
            }
            OutlinedTextField(query, { query = it; vm.load(it, debounceMs = 300) }, placeholder = { Text("Search the block list") }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; vm.load("") }) { Icon(Icons.Default.Close, "Clear") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("blocked-search"))
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox(label = "Asking the suite")
                state.items.isEmpty() -> EmptyState(if (state.query.isBlank()) "Nothing is blocked" else "No blocked address matches \"${state.query}\"", icon = Icons.Default.Block)
                else -> LazyColumn(Modifier.fillMaxSize().testTag("blocked-list")) {
                    item { Text("${state.items.size} blocked" + if (state.total > state.items.size) " of ${state.total}" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp)) }
                    items(state.items, key = { it.address }) { b ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(b.address, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                (b.why ?: b.blockedAt?.let { "blocked " + formatStampLong(it) })?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            if (b.address.lowercase() in state.working) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else TextButton(onClick = { confirm = b.address }, modifier = Modifier.testTag("unblock-${b.address}")) { Text("Unblock") }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
    confirm?.let { a -> ConfirmDialog("Unblock $a?", "Mail to $a is let through again.", "Unblock", onConfirm = { confirm = null; vm.unblock(a) }, onDismiss = { confirm = null }) }
}

// ==== identities =====================================================================================================

data class IdentitiesState(
    val query: String = "", val loading: Boolean = true, val items: List<IdentityRow> = emptyList(), val total: Int = 0,
    val next: Int? = null, val loadingMore: Boolean = false, val error: String? = null,
)

/** Every identity of the account (an account with a thousand aliases has a thousand), a hundred at a time as the list scrolls. */
class IdentitiesViewModel(private val src: AccountSettingsSource, private val pageSize: Int = 100) : ViewModel() {
    private val _state = MutableStateFlow(IdentitiesState())
    val state: StateFlow<IdentitiesState> = _state.asStateFlow()
    private var job: Job? = null

    init { load() }

    fun load(q: String = _state.value.query, debounceMs: Long = 0) {
        job?.cancel()
        _state.update { it.copy(query = q, loading = true, error = null) }
        job = viewModelScope.launch {
            if (debounceMs > 0) delay(debounceMs)
            runCatching { src.identities(q, 0, pageSize) }
                .onSuccess { r -> _state.update { it.copy(loading = false, items = r.items, total = r.total, next = r.next) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    /** The next hundred, once; the list asks when its last rows show. */
    fun more() {
        val s = _state.value
        val from = s.next ?: return
        if (s.loadingMore || s.loading) return
        _state.update { it.copy(loadingMore = true) }
        viewModelScope.launch {
            runCatching { src.identities(s.query, from, pageSize) }
                .onSuccess { r -> _state.update { st -> st.copy(loadingMore = false, items = (st.items + r.items).distinctBy { it.id }, total = r.total, next = r.next) } }
                .onFailure { e -> _state.update { it.copy(loadingMore = false, error = e.userMessage()) } }
        }
    }

    /** A row changed or made on the edit screen, put in place without asking the list again (a default moves the badge). */
    fun changed(row: IdentityRow) {
        _state.update { s ->
            val items = s.items.map { if (it.id == row.id) row else if (row.default) it.copy(default = false) else it }
            val known = s.items.any { it.id == row.id }
            s.copy(items = if (known) items else listOf(row) + items, total = if (known) s.total else s.total + 1)
        }
    }
    fun removed(id: Long) { _state.update { s -> s.copy(items = s.items.filterNot { it.id == id }, total = (s.total - 1).coerceAtLeast(0)) } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentitiesScreen(vm: IdentitiesViewModel, onBack: () -> Unit, onOpen: (IdentityRow) -> Unit, onNew: () -> Unit) {
    val state by vm.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf(state.query) }
    val list = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { val total = list.layoutInfo.totalItemsCount; val last = list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0; total > 0 && last >= total - 10 } }
    LaunchedEffect(nearEnd, state.items.size) { if (nearEnd) vm.more() }
    Scaffold(
        topBar = { TopAppBar(title = { Text("Identities") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
        floatingActionButton = { FloatingActionButton(onClick = onNew, modifier = Modifier.testTag("identity-new")) { Icon(Icons.Default.Add, "New identity") } },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Text("The From lines your mail can go out with: a name, an organization, a reply-to, a Bcc and a signature each. The webmail shows the same.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            OutlinedTextField(query, { query = it; vm.load(it, debounceMs = 300) }, placeholder = { Text("Search by address or name") }, singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; vm.load("") }) { Icon(Icons.Default.Close, "Clear") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("identity-search"))
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox(label = "Asking the suite")
                state.items.isEmpty() -> EmptyState(if (state.query.isBlank()) "No identities" else "No identity matches \"${state.query}\"")
                else -> LazyColumn(Modifier.fillMaxSize().testTag("identity-list"), state = list) {
                    item { Text("${state.total} " + (if (state.total == 1) "identity" else "identities") + if (state.items.size < state.total) ", ${state.items.size} shown" else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp)) }
                    items(state.items, key = { it.id }) { r ->
                        Row(Modifier.fillMaxWidth().clickable { onOpen(r) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(r.email, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOfNotNull(r.name?.takeIf { it.isNotBlank() }, r.organization?.takeIf { it.isNotBlank() }, if (r.signature.isNullOrBlank()) null else "signature").joinToString(" · ").ifBlank { "no name" },
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (r.default) AssistChip(onClick = { onOpen(r) }, label = { Text("Default") })
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    if (state.loadingMore) item { Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.Center) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) } }
                }
            }
        }
    }
}

data class IdentityEditState(
    val row: IdentityRow? = null, val saving: Boolean = false, val error: String? = null, val done: IdentityRow? = null, val deleted: Long? = null,
    /** For a new one: the addresses the account may write from, and the suite's sentence of them. */
    val suggestions: List<String> = emptyList(), val rule: String? = null,
)

/**
 * One identity edited (or a new one): only the fields changed are sent; the default cannot be deleted (the sentence
 * is shown before asking, and the suite's 409 if it is asked anyway); a new address the account may not write from is
 * refused by the suite in its own words.
 */
class IdentityEditViewModel(private val src: AccountSettingsSource, row: IdentityRow?) : ViewModel() {
    private val _state = MutableStateFlow(IdentityEditState(row = row))
    val state: StateFlow<IdentityEditState> = _state.asStateFlow()

    init {
        if (row == null) viewModelScope.launch {
            runCatching { src.sendable() }.getOrNull()?.let { ids ->
                val addrs = ids.items.mapNotNull { it.identity ?: it.address.takeIf { a -> !a.startsWith("*@") } }.distinct()
                _state.update { it.copy(suggestions = addrs, rule = ids.rule) }
            }
        }
    }

    fun save(email: String, name: String, organization: String, replyTo: String, bcc: String, signature: String, default: Boolean) {
        val old = _state.value.row
        val write = if (old == null) IdentityWrite(email = email.trim(), name = name, organization = organization, replyTo = replyTo.trim(), bcc = bcc.trim(), signature = signature, default = default.takeIf { it })
        else changes(old, name, organization, replyTo, bcc, signature, default)
        if (old != null && write == IdentityWrite()) { _state.update { it.copy(done = old) }; return }
        if (old == null && email.isBlank()) { _state.update { it.copy(error = "Give the address this identity writes from.") }; return }
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null) }
            runCatching { if (old == null) src.createIdentity(write) else src.updateIdentity(old.id, write) }
                .onSuccess { r -> _state.update { it.copy(saving = false, row = r, done = r) } }
                .onFailure { e -> _state.update { it.copy(saving = false, error = e.userMessage()) } }
        }
    }

    fun delete() {
        val r = _state.value.row ?: return
        if (r.default) { _state.update { it.copy(error = DEFAULT_KEPT) }; return }
        viewModelScope.launch {
            _state.update { it.copy(saving = true, error = null) }
            runCatching { src.deleteIdentity(r.id) }
                .onSuccess { _state.update { it.copy(saving = false, deleted = r.id) } }
                .onFailure { e -> _state.update { it.copy(saving = false, error = e.userMessage()) } }
        }
    }

    companion object {
        const val DEFAULT_KEPT = "The default identity cannot be deleted: make another one the default first."

        /** The keys that differ from [old]; a key left null is kept by the suite. */
        fun changes(old: IdentityRow, name: String, organization: String, replyTo: String, bcc: String, signature: String, default: Boolean): IdentityWrite {
            fun d(new: String, was: String?) = new.takeIf { it != (was ?: "") }
            return IdentityWrite(
                name = d(name, old.name), organization = d(organization, old.organization), replyTo = d(replyTo.trim(), old.replyTo), bcc = d(bcc.trim(), old.bcc),
                signature = d(signature, old.signature), default = if (default && !old.default) true else null,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun IdentityEditScreen(src: AccountSettingsSource, row: IdentityRow?, onBack: () -> Unit, onSaved: (IdentityRow) -> Unit, onDeleted: (Long) -> Unit) {
    val vm: IdentityEditViewModel = viewModel(key = "identity-${row?.id ?: "new"}", factory = viewModelFactory { initializer { IdentityEditViewModel(src, row) } })
    val state by vm.state.collectAsStateWithLifecycle()
    var email by rememberSaveable { mutableStateOf(row?.email ?: "") }
    var name by rememberSaveable { mutableStateOf(row?.name ?: "") }
    var org by rememberSaveable { mutableStateOf(row?.organization ?: "") }
    var replyTo by rememberSaveable { mutableStateOf(row?.replyTo ?: "") }
    var bcc by rememberSaveable { mutableStateOf(row?.bcc ?: "") }
    var signature by rememberSaveable { mutableStateOf(row?.signature ?: "") }
    var default by rememberSaveable { mutableStateOf(row?.default ?: false) }
    var confirmDelete by remember { mutableStateOf(false) }
    LaunchedEffect(state.done) { state.done?.let { onSaved(it); onBack() } }
    LaunchedEffect(state.deleted) { state.deleted?.let { onDeleted(it); onBack() } }
    Scaffold(topBar = {
        TopAppBar(title = { Text(if (row == null) "New identity" else "Identity") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                if (row != null) IconButton(onClick = { if (row.default) vm.delete() else confirmDelete = true }, modifier = Modifier.testTag("identity-delete")) { Icon(Icons.Default.Delete, "Delete") }
                if (state.saving) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                else TextButton(onClick = { vm.save(email, name, org, replyTo, bcc, signature, default) }, modifier = Modifier.testTag("identity-save")) { Text("Save") }
            })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 8.dp).testTag("identity-error")) }
            if (row == null) {
                OutlinedTextField(email, { email = it }, label = { Text("Address") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("identity-email"))
                state.rule?.takeIf { it.length <= 240 }?.let { Text(it.replaceFirstChar { c -> c.uppercase() } + ".", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp)) }
                val t = email.trim().lowercase()
                val hits = if (t.length < 2) emptyList() else state.suggestions.filter { it.lowercase().contains(t) && !it.equals(email.trim(), true) }.take(6)
                hits.forEach { s -> Text(s, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxWidth().clickable { email = s }.padding(vertical = 6.dp)) }
                Text("Any address at your own domain may be typed too.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                Text(row.email, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 8.dp))
                Text(if (row.madeBy == "hearth") "Filled in by the suite" + (row.changed?.let { "; changed " + formatStampLong(it) } ?: "") else "Made by you" + (row.changed?.let { "; changed " + formatStampLong(it) } ?: ""),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            OutlinedTextField(name, { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("identity-name"))
            OutlinedTextField(org, { org = it }, label = { Text("Organization") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(replyTo, { replyTo = it }, label = { Text("Reply-to") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(bcc, { bcc = it }, label = { Text("Bcc") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(signature, { signature = it }, label = { Text("Signature") }, modifier = Modifier.fillMaxWidth().height(160.dp).testTag("identity-signature"))
            if (row?.htmlSignature == true) Text("This signature is HTML (the webmail's editor); it is shown here as written.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Default", style = MaterialTheme.typography.bodyLarge)
                    Text(if (row?.default == true) "New messages start from this one. Make another the default to change it." else "New messages start from the default identity.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = default, onCheckedChange = { default = it }, enabled = row?.default != true, modifier = Modifier.testTag("identity-default"))
            }
            if (row?.default == true) Text(IdentityEditViewModel.DEFAULT_KEPT, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(48.dp))
        }
    }
    if (confirmDelete && row != null) ConfirmDialog("Delete this identity?", "The From line ${row.email} with its name and signature goes. The address stays yours to write from.", "Delete",
        onConfirm = { confirmDelete = false; vm.delete() }, onDismiss = { confirmDelete = false }, destructive = true)
}

// ==== AI approvals ===================================================================================================

data class AiState(val loading: Boolean = true, val consents: AiConsents? = null, val error: String? = null, val working: Set<String> = emptySet(), val notice: String? = null)

/** The AI approvals: each use with its notice; Agree sends the sha of the words shown, Withdraw stops what is sent. */
class AiApprovalsViewModel(private val src: AccountSettingsSource) : ViewModel() {
    private val _state = MutableStateFlow(AiState())
    val state: StateFlow<AiState> = _state.asStateFlow()

    init { load() }

    fun load() {
        viewModelScope.launch {
            _state.update { it.copy(loading = true, error = null) }
            runCatching { src.consents() }
                .onSuccess { c -> _state.update { it.copy(loading = false, consents = c) } }
                .onFailure { e -> _state.update { it.copy(loading = false, error = e.userMessage()) } }
        }
    }

    fun agree(c: AiConsent) {
        val sha = c.sha ?: return
        change(c.use, "Agreed: ${c.name ?: c.use}") { src.agree(c.use, sha) }
    }
    fun withdraw(c: AiConsent) = change(c.use, "Withdrawn: nothing more is sent for ${c.name ?: c.use}") { src.withdraw(c.use) }

    private fun change(use: String, words: String, call: suspend () -> AiConsent) {
        viewModelScope.launch {
            _state.update { it.copy(working = it.working + use, error = null) }
            runCatching { call() }
                .onSuccess { r -> _state.update { s -> s.copy(working = s.working - use, notice = words, consents = s.consents?.let { cs -> cs.copy(items = cs.items.map { if (it.use == use) r else it }) }) } }
                .onFailure { e -> _state.update { it.copy(working = it.working - use, error = e.userMessage()) }; load() }
        }
    }

    fun clearNotice() { _state.update { it.copy(notice = null) } }

    companion object {
        /** A use's standing in words, for its row. */
        fun status(c: AiConsent, suiteHasAi: Boolean): String = when {
            !suiteHasAi -> "This suite has no AI service: nothing is sent to an AI."
            !c.available -> "Not set up in this suite, so nothing is sent for it."
            c.stale -> "You agreed to earlier words; the notice changed. Read it and agree again, or nothing is sent."
            c.agreed -> "Agreed" + (c.agreedAt?.let { " on " + formatStampLong(it) } ?: "") + "."
            else -> "Not agreed: nothing is sent to the AI for this."
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiApprovalsScreen(src: AccountSettingsSource, onBack: () -> Unit) {
    val vm: AiApprovalsViewModel = viewModel(factory = viewModelFactory { initializer { AiApprovalsViewModel(src) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var reading by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    Scaffold(
        topBar = { TopAppBar(title = { Text("AI approvals") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            val c = state.consents
            when {
                state.loading && c == null -> LoadingBox(label = "Asking the suite")
                c == null -> {}
                else -> {
                    Text(if (c.ai) "Nothing of yours goes to the suite's AI service for a use until you agree to its notice here (or on the web). Withdrawing stops what is sent from then on."
                         else "This suite has no AI service: nothing of yours is sent to an AI from it. The uses below would ask you first if it ever gets one.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp).testTag("ai-intro"))
                    c.items.forEach { item ->
                        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("ai-${item.use}")) {
                            Text(item.name ?: item.use, style = MaterialTheme.typography.titleMedium)
                            item.what?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                            Text(AiApprovalsViewModel.status(item, c.ai), style = MaterialTheme.typography.bodySmall,
                                color = if (item.inForce && c.ai && item.available) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp).testTag("ai-status-${item.use}"))
                            if (reading == item.use) item.notice?.let { n ->
                                androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(vertical = 8.dp)) { Text(n, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp).testTag("ai-notice-${item.use}")) }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (!item.notice.isNullOrBlank()) TextButton(onClick = { reading = if (reading == item.use) null else item.use }) { Text(if (reading == item.use) "Hide the notice" else "Read the notice") }
                                if (item.use in state.working) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                else if (c.ai && item.available) {
                                    // agreeing sends the sha of the words just read: the notice must be open first
                                    if (!item.inForce) Button(onClick = { if (reading == item.use) vm.agree(item) else reading = item.use }, enabled = item.sha != null, modifier = Modifier.testTag("ai-agree-${item.use}")) { Text(if (reading == item.use) "Agree" else "Read and agree") }
                                    if (item.agreed) OutlinedButton(onClick = { vm.withdraw(item) }, modifier = Modifier.testTag("ai-withdraw-${item.use}")) { Text("Withdraw") }
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}
