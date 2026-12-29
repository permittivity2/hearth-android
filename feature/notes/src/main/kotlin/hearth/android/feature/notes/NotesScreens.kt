package hearth.android.feature.notes

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.Note
import hearth.android.core.ui.CacheAgeLine
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.formatStamp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesListScreen(repo: NotesRepository, onOpen: (Long) -> Unit, onNew: () -> Unit, modifier: Modifier = Modifier, invites: hearth.android.core.ui.InviteBoxModel? = null) {
    val vm: NotesListViewModel = viewModel(factory = viewModelFactory { initializer { NotesListViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var trashing by remember { mutableStateOf<Note?>(null) }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    LaunchedEffect(Unit) { vm.resumed() }
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    hearth.android.core.ui.OnTabReselect("notes") { listState.animateScrollToItem(0) }

    Scaffold(
        modifier = modifier,
        topBar = { TopAppBar(title = { Text("Notes") }, actions = { invites?.let { hearth.android.core.ui.InviteAction(it) }; IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") } }) },
        floatingActionButton = { FloatingActionButton(onClick = onNew) { Icon(Icons.Default.Add, "New note") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(value = state.query, onValueChange = { vm.search(it) }, placeholder = { Text("Search notes") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                trailingIcon = { if (state.query.isNotEmpty()) IconButton(onClick = { vm.search("") }) { Icon(Icons.Default.Close, "Clear") } })
            CacheAgeLine(fetchedAt = state.fetchedAt, refreshing = state.refreshing, failed = state.error?.takeIf { state.notes.isNotEmpty() })
            state.error?.takeIf { state.notes.isEmpty() }?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            when {
                state.loading && state.notes.isEmpty() -> LoadingBox(label = "Loading notes")
                state.notes.isEmpty() && state.error == null -> EmptyState(if (state.query.isBlank()) "No notes yet" else "No note matches", detail = if (state.query.isBlank()) "Write the first one with the + button." else null, icon = Icons.AutoMirrored.Filled.Note)
                else -> LazyColumn(Modifier.fillMaxSize(), state = listState) {
                    items(state.notes, key = { it.noteId }) { n ->
                        Column(Modifier.fillMaxWidth().clickable { onOpen(n.noteId) }) {
                            Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (n.pinned) { Icon(Icons.Default.PushPin, "Pinned", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(4.dp)) }
                                        Text(n.title?.takeIf { it.isNotBlank() } ?: "(untitled)", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        Spacer(Modifier.width(8.dp))
                                        Text(formatStamp(n.updatedAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text(listOfNotNull(n.notebook?.takeIf { it.isNotBlank() }, n.preview?.replace('\n', ' ')?.trim()?.takeIf { it.isNotBlank() }).joinToString(" · "),
                                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { trashing = n }) { Icon(Icons.Default.Delete, "Trash", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
    trashing?.let { n -> ConfirmDialog("Move to the trash?", "The note can be restored from the notes page for 30 days.", "Trash", onConfirm = { trashing = null; vm.trash(n) }, onDismiss = { trashing = null }, destructive = true) }
}

/** Read a note; Edit turns the same screen into the editor. A null [id] starts a new note in the editor. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NoteScreen(repo: NotesRepository, id: Long?, onBack: () -> Unit, startEditing: Boolean = false) {
    val vm: NoteViewModel = viewModel(key = "note/$id", factory = viewModelFactory { initializer { NoteViewModel(repo, id) } })
    val state by vm.state.collectAsStateWithLifecycle()
    var editing by rememberSaveable { mutableStateOf(id == null || startEditing) }
    var title by rememberSaveable { mutableStateOf("") }
    var body by rememberSaveable { mutableStateOf("") }
    var seeded by rememberSaveable { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val context = androidx.compose.ui.platform.LocalContext.current

    LaunchedEffect(state.note) { val n = state.note; if (n != null && !seeded && (id == null || n.noteId != 0L)) { title = n.title ?: ""; body = n.body ?: ""; seeded = true } }
    LaunchedEffect(state.saved) { if (state.saved) { snackbar.showSnackbar("Saved"); vm.savedShown(); editing = false; if (id == null) onBack() } }
    LaunchedEffect(state.trashed) { if (state.trashed) onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (editing) (if (id == null) "New note" else "Edit") else (state.note?.title?.takeIf { it.isNotBlank() } ?: "Note"), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { if (editing && id != null) { editing = false; state.note?.let { title = it.title ?: ""; body = it.body ?: "" } } else onBack() }) { Icon(if (editing) Icons.Default.Close else Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (editing) {
                        if (state.saving) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                        else IconButton(onClick = { vm.save(title, body) }, enabled = title.isNotBlank() || body.isNotBlank()) { Icon(Icons.Default.Check, "Save") }
                    } else {
                        state.note?.takeIf { id != null }?.let { n -> IconButton(onClick = { hearth.android.core.ui.shareText(context, NoteShare.text(n), subject = NoteShare.subject(n), title = "Share the note") }) { Icon(Icons.Default.Share, "Share") } }
                        IconButton(onClick = { editing = true }) { Icon(Icons.Default.Edit, "Edit") }
                        if (id != null) IconButton(onClick = { confirmTrash = true }) { Icon(Icons.Default.Delete, "Trash") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (!editing && state.fromCache) CacheAgeLine(fetchedAt = state.fetchedAt, refreshing = state.loading, failed = state.error)
            state.error?.takeIf { !(state.fromCache && !editing) }?.let { ErrorBanner(it, onRetry = if (state.stale != null) null else ({ vm.load() })) }
            if (state.stale != null) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Reload the newer text and keep editing from it?", modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { vm.takeStale(); state.stale?.let { title = it.title ?: ""; body = it.body ?: "" } }) { Text("Reload") }
            }
            when {
                state.loading && state.note == null -> LoadingBox()
                // the editor ends at the keyboard's top edge: the text box shrinks above it and scrolls itself, so the line
                // being typed stays in sight
                editing -> Column(Modifier.fillMaxSize().imePadding().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp).testTag("note-editor")) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = body, onValueChange = { body = it }, label = { Text("Markdown") }, modifier = Modifier.fillMaxWidth().weight(1f).testTag("note-body"), textStyle = hearth.android.core.ui.MonoText)
                }
                else -> {
                    val n = state.note
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        if (n != null) {
                            Text(listOfNotNull(n.notebook?.takeIf { it.isNotBlank() }, n.folder?.takeIf { it.isNotBlank() }, "changed ${formatStamp(n.updatedAt)}", "revision ${n.revision}").joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(12.dp))
                            SelectionContainer {
                                if ((n.format ?: "markdown") == "markdown") Text(Markdown.render(n.body ?: "", linkColor = MaterialTheme.colorScheme.primary, codeColor = MaterialTheme.colorScheme.onSurface), style = MaterialTheme.typography.bodyLarge)
                                else Text(n.body ?: "", style = if (n.format == "text") hearth.android.core.ui.MonoText else MaterialTheme.typography.bodyLarge)
                            }
                            if (n.format == "html" || n.format == "wiki") Text("A ${n.format} note, shown as its source; the notes page renders it.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
                        }
                        Spacer(Modifier.height(48.dp))
                    }
                }
            }
        }
    }
    if (confirmTrash) ConfirmDialog("Move to the trash?", "The note can be restored from the notes page for 30 days.", "Trash", onConfirm = { confirmTrash = false; vm.trash() }, onDismiss = { confirmTrash = false }, destructive = true)
}
