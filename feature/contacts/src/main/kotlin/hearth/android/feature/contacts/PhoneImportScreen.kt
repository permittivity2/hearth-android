package hearth.android.feature.contacts

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.userMessage
import hearth.android.core.ui.LoadingBox
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class PhoneImportState(
    val reading: Boolean = false,
    val selection: PhoneSelection? = null,
    val error: String? = null,
    val denied: Boolean = false,
    val progress: UploadProgress = UploadProgress(),
    /** Upload was pressed in this preview (or a run was going when the screen opened). */
    val started: Boolean = false,
)

/**
 * The preview of the phone's contacts and the upload's progress. [reader] reads the phone (the system's merged address
 * book; for the old on-this-phone contacts, the app's own list). Nothing is sent until [upload] -- the Upload button.
 */
class PhoneImportViewModel(
    private val repo: ContactsRepository,
    private val reader: suspend (photos: Boolean) -> PhoneBook,
    private val start: () -> Unit,
    private val stop: () -> Unit,
) : ViewModel() {
    private val _state = MutableStateFlow(PhoneImportState())
    val state: StateFlow<PhoneImportState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            repo.uploadProgress.collect { p -> _state.update { it.copy(progress = p, started = it.started || p.active) } }
        }
    }

    fun read(photos: Boolean = _state.value.selection?.photos ?: false) {
        if (_state.value.reading) return
        viewModelScope.launch {
            _state.update { it.copy(reading = true, error = null, denied = false) }
            runCatching { withContext(Dispatchers.IO) { reader(photos) } }
                .onSuccess { book ->
                    val old = _state.value.selection
                    var sel = repo.preview(book, photos)
                    if (old != null) sel = sel.copy(accounts = old.accounts.intersect(book.accounts.map { it.key }.toSet()).ifEmpty { sel.accounts }, unticked = old.unticked, query = old.query)
                    _state.update { it.copy(reading = false, selection = sel) }
                }
                .onFailure { e -> _state.update { it.copy(reading = false, error = "Could not read this phone's contacts: ${e.message ?: e}") } }
        }
    }

    fun denied() = _state.update { it.copy(denied = true) }
    private fun change(f: (PhoneSelection) -> PhoneSelection) = _state.update { s -> s.copy(selection = s.selection?.let(f)) }
    fun toggle(key: String) = change { it.toggle(key) }
    fun toggleAccount(key: String) = change { it.toggleAccount(key) }
    fun setAll(on: Boolean) = change { it.setAllShown(on) }
    fun search(q: String) = change { it.search(q) }
    /** Photos are read only when asked for (they make the upload bigger). */
    fun photos(on: Boolean) { if (on && _state.value.selection?.book?.entries?.none { it.photo != null } != false) read(photos = true) else viewModelScope.launch { _state.value.selection?.let { s -> val k = repo.rekind(s, on); _state.update { it.copy(selection = k) } } } }

    /** The confirmation: the chosen contacts are queued and the background job starts. */
    fun upload() {
        val sel = _state.value.selection ?: return
        if (sel.chosen.isEmpty()) return
        viewModelScope.launch {
            repo.queueUpload(sel)
            _state.update { it.copy(started = true) }
            start()
        }
    }
    fun cancel() { stop(); viewModelScope.launch { repo.cancelUpload() } }
    fun finished() { viewModelScope.launch { repo.clearFinishedUpload() } }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PhoneImportScreen(
    repo: ContactsRepository,
    onBack: () -> Unit,
    /** Starts the upload in the background (the app's WorkManager job); runs [ContactsRepository.runUpload]. */
    startUpload: () -> Unit,
    stopUpload: () -> Unit = {},
    /** True: the contacts an earlier version kept on this phone only; false: the phone's own address book. */
    legacy: Boolean = false,
    /** Tests hand a fake book in; null reads the phone (READ_CONTACTS asked here, and only here). */
    reader: (suspend (Boolean) -> PhoneBook)? = null,
) {
    val context = LocalContext.current
    val resolver = context.contentResolver
    val read: suspend (Boolean) -> PhoneBook = reader ?: { photos -> if (legacy) repo.legacyBook() else PhoneContactsReader.readBook(resolver, photos) }
    val vm: PhoneImportViewModel = viewModel(key = "phone-import-$legacy", factory = viewModelFactory { initializer { PhoneImportViewModel(repo, read, startUpload, stopUpload) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val needsPermission = reader == null && !legacy
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) vm.read() else vm.denied() }
    LaunchedEffect(Unit) {
        if (state.selection != null || state.progress.active) return@LaunchedEffect
        if (needsPermission && ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) ask.launch(Manifest.permission.READ_CONTACTS)
        else vm.read()
    }
    val uploading = state.started || state.progress.active

    Scaffold(topBar = {
        TopAppBar(title = { Text(if (legacy) "Upload to Hearth" else "Import into Hearth") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // said plainly, before anything else (Gardner, 2026-12-31)
            Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.CloudUpload, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    Spacer(Modifier.width(12.dp))
                    Text(SERVER_NOTICE, color = MaterialTheme.colorScheme.onSecondaryContainer, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("server-notice"))
                }
            }
            when {
                uploading -> ProgressPane(state.progress, onCancel = vm::cancel, onDone = { vm.finished(); onBack() })
                state.denied -> Column(Modifier.padding(16.dp)) {
                    Text("Hearth may not read this phone's contacts, so nothing was read and nothing was uploaded. Allow it in the phone's settings for this app, then try again.", modifier = Modifier.testTag("import-denied"))
                    TextButton(onClick = { ask.launch(Manifest.permission.READ_CONTACTS) }) { Text("Try again") }
                }
                state.error != null -> Text(state.error!!, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(16.dp))
                state.reading || state.selection == null -> LoadingBox(label = "Reading this phone's contacts")
                else -> Preview(state.selection!!, vm)
            }
        }
    }
}

@Composable
private fun Preview(sel: PhoneSelection, vm: PhoneImportViewModel) {
    Column(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.weight(1f).testTag("import-list")) {
            if (sel.book.accounts.size > 1) {
                item { Text("Accounts on this phone", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp)) }
                items(sel.book.accounts, key = { "a:" + it.key }) { a ->
                    Row(Modifier.fillMaxWidth().clickable { vm.toggleAccount(a.key) }.padding(horizontal = 8.dp).testTag("import-account"), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = a.key in sel.accounts, onCheckedChange = { vm.toggleAccount(a.key) })
                        Text(a.label, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${a.count}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(end = 8.dp))
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth().clickable { vm.photos(!sel.photos) }.padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Include photos")
                        Text("Off by default: photos make the upload much bigger.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = sel.photos, onCheckedChange = { vm.photos(it) }, modifier = Modifier.testTag("import-photos"))
                }
                OutlinedTextField(sel.query, onValueChange = vm::search, placeholder = { Text("Search these contacts") }, singleLine = true,
                    trailingIcon = { if (sel.query.isNotEmpty()) IconButton(onClick = { vm.search("") }) { Icon(Icons.Default.Close, "Clear") } },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("import-search"))
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${sel.chosen.size} of ${sel.inAccounts.size} selected" + (if (sel.unchanged > 0) " · ${sel.unchanged} already in Hearth" else ""),
                        style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f).testTag("import-count"))
                    TextButton(onClick = { vm.setAll(true) }, modifier = Modifier.testTag("import-all")) { Text("All") }
                    TextButton(onClick = { vm.setAll(false) }, modifier = Modifier.testTag("import-none")) { Text("None") }
                }
                HorizontalDivider()
            }
            items(sel.shown, key = { "c:" + it.key }) { e ->
                val kind = sel.kinds[e.key] ?: UploadKind.NEW
                val on = sel.ticked(e.key)
                val second = listOfNotNull(e.contact.firstEmail, e.contact.firstTel).joinToString(" · ")
                val tag = when (kind) { UploadKind.NEW -> "new"; UploadKind.CHANGED -> "update"; UploadKind.SAME -> "already in Hearth" }
                Row(
                    Modifier.fillMaxWidth().clickable(enabled = kind != UploadKind.SAME) { vm.toggle(e.key) }.padding(horizontal = 8.dp, vertical = 2.dp).testTag("import-row")
                        .semantics(mergeDescendants = true) { contentDescription = "${e.name}, $tag, " + if (on) "selected" else "not selected" },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(checked = on, enabled = kind != UploadKind.SAME, onCheckedChange = { vm.toggle(e.key) })
                    Column(Modifier.weight(1f)) {
                        Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (second.isNotEmpty()) Text(second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(tag, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 8.dp))
                }
            }
        }
        HorizontalDivider()
        val n = sel.chosen.size
        val words = listOfNotNull(sel.news.takeIf { it > 0 }?.let { "$it new" }, sel.updates.takeIf { it > 0 }?.let { "$it to update" }).joinToString(", ")
        Button(onClick = vm::upload, enabled = n > 0, modifier = Modifier.fillMaxWidth().padding(16.dp).testTag("import-upload")) {
            Text(if (n == 0) "Nothing to upload" else "Upload $n contact${if (n == 1) "" else "s"} to Hearth" + if (words.isNotEmpty()) " ($words)" else "")
        }
    }
}

@Composable
private fun ProgressPane(p: UploadProgress, onCancel: () -> Unit, onDone: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val frac = if (p.total == 0) 0f else (p.done + p.failed).toFloat() / p.total
        Text(when {
            p.total == 0 -> "Nothing is waiting to go up."
            p.finished -> "Uploaded ${p.done} of ${p.total} contacts to Hearth" + if (p.failed > 0) "; ${p.failed} refused" else "."
            else -> "Uploading: ${p.done + p.failed} of ${p.total}"
        }, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("import-progress-text"))
        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().testTag("import-progress"))
        if (!p.finished) Text("It goes on in the background if you leave this screen, and picks up where it was after a lost connection.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        p.errors.forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp))
        if (p.finished || p.total == 0) Button(onClick = onDone, modifier = Modifier.testTag("import-done")) { Text("Done") }
        else OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("import-cancel")) { Text("Cancel the rest") }
    }
}
