package hearth.android.feature.mail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Reply
import androidx.compose.material.icons.automirrored.filled.ReplyAll
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forward
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.Badge
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import hearth.android.core.api.Downloader
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailMessage
import hearth.android.core.api.Mailbox
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.formatBytes
import hearth.android.core.ui.formatStamp
import hearth.android.core.ui.formatStampLong

// ---- the list ------------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MailListScreen(repo: MailRepository, onOpen: (mailbox: String, uid: Long) -> Unit, onCompose: () -> Unit, modifier: Modifier = Modifier) {
    val vm: MailListViewModel = viewModel(factory = viewModelFactory { initializer { MailListViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    var showFolders by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    // load the next page when the last rows come into view
    LaunchedEffect(listState, state.items.size, state.next) {
        snapshotLastVisible(listState) { last -> if (last >= state.items.size - 5 && state.canLoadMore) vm.loadMore() }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = {
                    if (searching) {
                        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text("Search ${state.mailbox}") },
                            modifier = Modifier.fillMaxWidth(), trailingIcon = { IconButton(onClick = { query = ""; searching = false; vm.search("") }) { Icon(Icons.Default.Close, "Stop searching") } },
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.search(query) }),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search))
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { showFolders = true }) {
                            Text(state.mailbox, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            state.current?.takeIf { it.unseen > 0 }?.let { Spacer(Modifier.width(8.dp)); Badge { Text(it.unseen.toString()) } }
                        }
                    }
                },
                actions = {
                    if (!searching) IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                    IconButton(onClick = { showFolders = true }) { Icon(Icons.Default.Folder, "Folders") }
                    IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") }
                },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onCompose) { Icon(Icons.Default.Edit, "Write a message") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox(label = "Opening ${state.mailbox}")
                state.items.isEmpty() && state.error == null -> EmptyState(if (state.query.isBlank()) "Nothing in ${state.mailbox}" else "No message matches", icon = Icons.Default.MailOutline)
                else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                    items(state.items, key = { it.uid }) { h ->
                        MailRow(h, onClick = { onOpen(state.mailbox, h.uid) }, onStar = { vm.toggleFlag(h) })
                    }
                    if (state.loadingMore) item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(modifier = Modifier.size(24.dp)) } }
                    else if (state.next != null) item { TextButton(onClick = { vm.loadMore() }, modifier = Modifier.fillMaxWidth()) { Text("Older messages") } }
                    else if (state.items.isNotEmpty()) item { Text("${state.total} in ${state.mailbox}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                }
            }
        }
    }

    if (showFolders) {
        ModalBottomSheet(onDismissRequest = { showFolders = false }) {
            FolderList(state.mailboxes, state.mailbox) { showFolders = false; vm.openMailbox(it) }
        }
    }
}

private suspend fun snapshotLastVisible(listState: androidx.compose.foundation.lazy.LazyListState, onLast: (Int) -> Unit) {
    androidx.compose.runtime.snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { onLast(it) }
}

@Composable
fun FolderList(mailboxes: List<Mailbox>, current: String, onPick: (String) -> Unit) {
    Column(Modifier.padding(bottom = 24.dp)) {
        Text("Folders", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (mailboxes.isEmpty()) Text("No folders yet", modifier = Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        mailboxes.forEach { box ->
            Row(Modifier.fillMaxWidth().clickable { onPick(box.name) }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Folder, contentDescription = null, tint = if (box.name == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(14.dp))
                Text(box.name, modifier = Modifier.weight(1f), fontWeight = if (box.name == current) FontWeight.SemiBold else null)
                if (box.unseen > 0) Badge { Text(box.unseen.toString()) }
                Spacer(Modifier.width(8.dp))
                Text(box.messages.toString(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
fun MailRow(h: MailHeader, onClick: () -> Unit, onStar: () -> Unit) {
    val weight = if (h.flags.seen) FontWeight.Normal else FontWeight.SemiBold
    Column(Modifier.fillMaxWidth().clickable(onClick = onClick)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(MailRepository.nameOf(h.from), style = MaterialTheme.typography.bodyLarge, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(8.dp))
                    Text(formatStamp(h.date), style = MaterialTheme.typography.labelSmall, color = if (h.flags.seen) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (h.hasAttachments) { Icon(Icons.Default.AttachFile, contentDescription = "Has attachments", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(4.dp)) }
                    Text(h.subject?.takeIf { it.isNotBlank() } ?: "(no subject)", style = MaterialTheme.typography.bodyMedium, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (h.flags.seen) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                }
            }
            IconButton(onClick = onStar) { Icon(if (h.flags.flagged) Icons.Default.Star else Icons.Default.StarBorder, contentDescription = if (h.flags.flagged) "Unflag" else "Flag", tint = if (h.flags.flagged) hearth.android.core.ui.Skin.Warning else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

// ---- one message ---------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageScreen(
    repo: MailRepository,
    downloader: Downloader,
    mailbox: String,
    uid: Long,
    onBack: () -> Unit,
    onReply: (ComposeSeed) -> Unit,
    onOpenFile: (uriString: String, mime: String?) -> Unit,
) {
    val vm: MessageViewModel = viewModel(key = "$mailbox/$uid", factory = viewModelFactory { initializer { MessageViewModel(repo, mailbox, uid, downloader) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var moveSheet by remember { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }

    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    LaunchedEffect(state.gone) { if (state.gone) onBack() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(state.message?.subject?.takeIf { it.isNotBlank() } ?: "(no subject)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    state.message?.let { m ->
                        IconButton(onClick = { vm.toggleFlag() }) { Icon(if (m.flags.flagged) Icons.Default.Star else Icons.Default.StarBorder, "Flag", tint = if (m.flags.flagged) hearth.android.core.ui.Skin.Warning else MaterialTheme.colorScheme.onSurfaceVariant) }
                        IconButton(onClick = { moveSheet = true }) { Icon(Icons.Default.DriveFileMove, "Move") }
                        IconButton(onClick = { confirmTrash = true }) { Icon(Icons.Default.Delete, "Trash") }
                        IconButton(onClick = { menu = true }) { Icon(Icons.Default.MarkEmailUnread, "More") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(text = { Text("Mark unread") }, onClick = { menu = false; vm.markUnread() })
                            DropdownMenuItem(text = { Text("Reply all") }, onClick = { menu = false; onReply(ComposeSeed.reply(m, all = true)) })
                            DropdownMenuItem(text = { Text("Forward") }, onClick = { menu = false; onReply(ComposeSeed.forward(m)) })
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            state.message?.let { m ->
                Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { onReply(ComposeSeed.reply(m)) }) { Icon(Icons.AutoMirrored.Filled.Reply, null); Spacer(Modifier.width(6.dp)); Text("Reply") }
                    TextButton(onClick = { onReply(ComposeSeed.reply(m, all = true)) }) { Icon(Icons.AutoMirrored.Filled.ReplyAll, null); Spacer(Modifier.width(6.dp)); Text("Reply all") }
                    TextButton(onClick = { onReply(ComposeSeed.forward(m)) }) { Icon(Icons.Default.Forward, null); Spacer(Modifier.width(6.dp)); Text("Forward") }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            val m = state.message
            when {
                state.loading && m == null -> LoadingBox(label = "Reading")
                m == null -> {}
                else -> MessageBody(m, saving = state.saving, onSave = { att -> vm.save(att) { f -> onOpenFile(f.uri, f.mimeType) } })
            }
        }
    }

    if (confirmTrash) ConfirmDialog("Move to Trash?", "The message goes to the Trash; from the Trash it is deleted for good.", "Trash", onConfirm = { confirmTrash = false; vm.trash() }, onDismiss = { confirmTrash = false }, destructive = true)
    if (moveSheet) ModalBottomSheet(onDismissRequest = { moveSheet = false }) {
        FolderList(state.mailboxes.filter { it.name != mailbox }, "") { moveSheet = false; vm.moveTo(it) }
    }
}

@Composable
private fun MessageBody(m: MailMessage, saving: Set<Int>, onSave: (hearth.android.core.api.MailAttachment) -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(m.subject?.takeIf { it.isNotBlank() } ?: "(no subject)", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        HeaderLine("From", m.from)
        HeaderLine("To", m.to)
        HeaderLine("Cc", m.cc)
        HeaderLine("Date", formatStampLong(m.date))
        if (m.attachments.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Text("Attachments", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            m.attachments.forEach { a ->
                Row(Modifier.fillMaxWidth().clickable(enabled = a.index !in saving) { onSave(a) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AttachFile, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(a.name ?: "attachment ${a.index}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(a.type, formatBytes(a.size).takeIf { it.isNotEmpty() }).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (a.index in saving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Download, "Save", tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(12.dp))
        SelectionContainer { Text(m.text?.takeIf { it.isNotBlank() } ?: if (m.textFrom == "none") "(this message has no text part)" else "", style = MaterialTheme.typography.bodyLarge) }
        if (m.textFrom == "html") Text("Shown as text: the message was HTML.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
        Spacer(Modifier.height(48.dp))
    }
}

@Composable
private fun HeaderLine(key: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.padding(vertical = 2.dp)) {
        Text(key, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(48.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

// ---- compose ---------------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ComposeScreen(repo: MailRepository, seed: ComposeSeed, onDone: () -> Unit, onBack: () -> Unit) {
    val vm: ComposeViewModel = viewModel(factory = viewModelFactory { initializer { ComposeViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    var to by rememberSaveable { mutableStateOf(seed.to) }
    var cc by rememberSaveable { mutableStateOf(seed.cc) }
    var bcc by rememberSaveable { mutableStateOf("") }
    var subject by rememberSaveable { mutableStateOf(seed.subject) }
    var text by rememberSaveable { mutableStateOf(seed.text) }
    var showCc by rememberSaveable { mutableStateOf(seed.cc.isNotBlank()) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val dirty = to.isNotBlank() || subject.isNotBlank() || text.isNotBlank()

    LaunchedEffect(state.sent) { if (state.sent) onDone() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (seed.inReplyTo != null) "Reply" else "New message") },
                navigationIcon = { IconButton(onClick = { if (dirty) confirmDiscard = true else onBack() }) { Icon(Icons.Default.Close, "Discard") } },
                actions = {
                    if (vm.takesAttachments) IconButton(onClick = { }) { Icon(Icons.Default.AttachFile, "Attach") }
                    if (state.sending) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = { vm.send(to, cc, bcc, subject, text, seed.inReplyTo) }, enabled = to.isNotBlank()) { Icon(Icons.Default.Send, "Send") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            state.error?.let { ErrorBanner(it) }
            Column(Modifier.padding(horizontal = 16.dp)) {
                OutlinedTextField(value = to, onValueChange = { to = it }, label = { Text("To") }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    trailingIcon = { if (!showCc) TextButton(onClick = { showCc = true }) { Text("Cc/Bcc") } })
                if (showCc) {
                    OutlinedTextField(value = cc, onValueChange = { cc = it }, label = { Text("Cc") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                    OutlinedTextField(value = bcc, onValueChange = { bcc = it }, label = { Text("Bcc") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                }
                OutlinedTextField(value = subject, onValueChange = { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Message") }, modifier = Modifier.fillMaxWidth().height(320.dp))
                if (!vm.takesAttachments) Text("This suite's API sends plain text; attachments arrive with a later hearthd.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                Spacer(Modifier.height(32.dp))
            }
        }
    }
    if (confirmDiscard) ConfirmDialog("Discard this message?", "Nothing is kept: the API has no drafts yet.", "Discard", onConfirm = { confirmDiscard = false; onBack() }, onDismiss = { confirmDiscard = false }, destructive = true)
}
