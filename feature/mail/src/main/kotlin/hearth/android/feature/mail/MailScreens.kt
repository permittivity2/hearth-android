package hearth.android.feature.mail

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.Animatable
import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.MarkEmailRead
import androidx.compose.material.icons.filled.MarkEmailUnread
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.Image
import androidx.compose.material3.SegmentedButton
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import kotlinx.coroutines.launch
import androidx.compose.ui.layout.onSizeChanged
import hearth.android.core.api.userMessage
import kotlin.math.roundToInt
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
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Outbox
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.DriveFileMove
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Forward
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.Downloader
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailSearchHit
import hearth.android.core.api.MailMessage
import hearth.android.core.api.Mailbox
import hearth.android.core.ui.CacheAgeLine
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
fun MailListScreen(repo: MailRepository, onOpen: (mailbox: String, uid: Long) -> Unit, onCompose: () -> Unit, onOutbox: () -> Unit = {}, modifier: Modifier = Modifier,
                   accountControl: (@Composable (Modifier) -> Unit)? = null, invites: hearth.android.core.ui.InviteBoxModel? = null, actions: MessageActions = MessageActions()) {
    val vm: MailListViewModel = viewModel(factory = viewModelFactory { initializer { MailListViewModel(repo, actions = actions) } })
    val state by vm.state.collectAsStateWithLifecycle()
    var showFolders by rememberSaveable { mutableStateOf(false) }
    var searching by rememberSaveable { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    val snackbar = remember { SnackbarHostState() }
    val listState = rememberLazyListState()
    // 0.10.0: a tap on the Mail tab while the list is on the screen: back to the newest
    hearth.android.core.ui.OnTabReselect("mail") { vm.clearSelection(); listState.animateScrollToItem(0) }
    // the one row swiped open on its question, and to which side (another swipe, a tap or five seconds close it)
    var revealed by remember { mutableStateOf<Pair<Long, SwipeSide>?>(null) }
    // what each side does (Settings > Swipe actions), read again whenever the list comes back
    var swipeKinds by remember { mutableStateOf(vm.swipeRight to vm.swipeLeft) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { swipeKinds = vm.swipeRight to vm.swipeLeft; onPauseOrDispose { } }

    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    LaunchedEffect(state.restored) {
        state.restored?.let { uid -> state.shown.indexOfFirst { it.uid == uid }.takeIf { it >= 0 }?.let { listState.animateScrollToItem(it) }; vm.restoredShown() }
    }
    // a move the suite confirmed (Archive, Move to): "Archived" with Undo (0.11.0)
    LaunchedEffect(state.undo) {
        state.undo?.let { offer ->
            val r = snackbar.showSnackbar(offer.text, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Long)
            vm.undoShown(offer.op)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.undo(offer)
        }
    }
    // a read/unread or star change made by a swipe (0.12.0): said with Undo
    LaunchedEffect(state.flip) {
        state.flip?.let { f ->
            val r = snackbar.showSnackbar(f.text, actionLabel = "Undo", duration = androidx.compose.material3.SnackbarDuration.Short)
            vm.flipShown(f.op)
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.undoFlip(f)
        }
    }
    LaunchedEffect(state.noteMade) {
        state.noteMade?.let { id ->
            val r = snackbar.showSnackbar("Added to Notes", actionLabel = "Open", duration = androidx.compose.material3.SnackbarDuration.Long)
            vm.noteShown()
            if (r == androidx.compose.material3.SnackbarResult.ActionPerformed) vm.openNote(id)
        }
    }
    // 0.12.0: new mail arriving above the top row while the list sits at the top shows (the list kept its place by row,
    // so a refresh with new messages left them above the screen)
    var lastTop by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(state.shown.firstOrNull()?.uid) {
        val top = state.shown.firstOrNull()?.uid
        val prev = lastTop; lastTop = top
        if (prev != null && top != null && top > prev) {
            val idx = state.shown.indexOfFirst { it.uid == prev }
            if (idx > 0 && listState.firstVisibleItemIndex == idx && listState.firstVisibleItemScrollOffset == 0) listState.scrollToItem(0)
        }
    }
    LaunchedEffect(Unit) { vm.resumed() }
    BackHandler(enabled = state.selecting) { vm.clearSelection() }
    // load the next page when the last rows come into view
    // (under Unread the shown rows are fewer than those loaded: older pages come by themselves up to a limit, then a button)
    val shown = state.shown
    LaunchedEffect(listState, shown.size, state.next, state.unreadOnly) {
        snapshotLastVisible(listState) { last -> if (last >= shown.size - 5 && state.canLoadMore && state.autoLoadsMore) vm.loadMore() }
    }

    Scaffold(
        modifier = modifier,
        topBar = {
            if (state.selecting) SelectionBar(
                count = state.selected.size,
                onClose = { vm.clearSelection() },
                onRead = { vm.markSelected(true) },
                onUnread = { vm.markSelected(false) },
                onArchive = { vm.archiveSelected() },
                onDelete = { vm.trashSelected() },
            ) else TopAppBar(
                title = {
                    if (searching) {
                        OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true, placeholder = { Text(if (repo.hasSearch) "Search all mail" else "Search ${state.mailbox}") },
                            modifier = Modifier.fillMaxWidth(), trailingIcon = { IconButton(onClick = { query = ""; searching = false; vm.search("") }) { Icon(Icons.Default.Close, "Stop searching") } },
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { vm.search(query) }),
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Search))
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(max = if (accountControl != null) 150.dp else androidx.compose.ui.unit.Dp.Unspecified).clickable { showFolders = true }) {
                                Text(state.mailbox, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                state.current?.takeIf { it.unseen > 0 }?.let { Spacer(Modifier.width(8.dp)); Badge { Text(it.unseen.toString()) } }
                            }
                            if (accountControl != null) { Spacer(Modifier.width(10.dp)); accountControl(Modifier.weight(1f)) }
                        }
                    }
                },
                actions = {
                    if (!searching) IconButton(onClick = { searching = true }) { Icon(Icons.Default.Search, "Search") }
                    if (state.outboxPending > 0) IconButton(onClick = onOutbox, modifier = Modifier.testTag("outbox")) { Box { Icon(Icons.Default.Outbox, "Outbox"); Badge(Modifier.align(Alignment.TopEnd)) { Text(state.outboxPending.toString()) } } }
                    IconButton(onClick = { showFolders = true }) { Icon(Icons.Default.Folder, "Folders") }
                    IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") }
                },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onCompose) { Icon(Icons.Default.Edit, "Write a message") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            // the invite box, directly under the INBOX title (hidden while searching or selecting)
            if (invites != null && !searching && !state.selecting && state.hits == null) hearth.android.core.ui.InviteBox(invites, Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 4.dp))
            if (!state.searching) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Box(Modifier.weight(1f)) { CacheAgeLine(fetchedAt = state.fetchedAt, refreshing = state.refreshing || (state.loading && state.fetchedAt != null), failed = state.error?.takeIf { state.fromCache || state.items.isNotEmpty() }) }
                if (!state.selecting) UnreadFilter(state.unreadOnly, onChange = { vm.setUnreadOnly(it) }, modifier = Modifier.padding(end = 8.dp))
            }
            if (state.working) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth().testTag("mail-working"))
            state.error?.takeIf { state.items.isEmpty() || state.searching }?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            val hits = state.hits
            PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { vm.refresh() }, modifier = Modifier.fillMaxSize()) {
                when {
                    hits != null -> SearchHits(hits, state.hitsTotal, state.hitsNote, onOpen)
                    state.loading && state.items.isEmpty() -> LoadingBox(label = "Opening ${state.mailbox}")
                    state.items.isEmpty() && state.error == null -> EmptyState(if (state.query.isBlank()) "Nothing in ${state.mailbox}" else "No message matches", icon = Icons.Default.MailOutline)
                    shown.isEmpty() && state.unreadOnly && state.items.isNotEmpty() -> Column(Modifier.fillMaxSize().testTag("unread-empty")) {
                        EmptyState("No unread messages in ${state.mailbox}", detail = if (state.next != null) "Of the newest ${state.items.size} on this phone." else null, icon = Icons.Default.MailOutline)
                        if (state.next != null && !state.autoLoadsMore) TextButton(onClick = { vm.loadMore() }, modifier = Modifier.fillMaxWidth()) { Text("Look in older messages") }
                    }
                    state.items.isEmpty() -> EmptyState("Nothing here yet", detail = "Nothing is on this phone for ${state.mailbox} and the suite did not answer.", icon = Icons.Default.CloudQueue)
                    else -> LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        items(shown, key = { it.uid }) { h ->
                            val forGood = vm.trashIsForGood
                            val rightKind = swipeKinds.first.takeIf { vm.swipeAllowed(it) }
                            val leftKind = swipeKinds.second.takeIf { vm.swipeAllowed(it) }
                            SwipeActions(
                                revealed = revealed?.takeIf { it.first == h.uid }?.second,
                                enabled = !state.selecting,
                                right = rightKind?.let { swipeSpec(it, h, forGood) },
                                left = leftKind?.let { swipeSpec(it, h, forGood) },
                                onReveal = { side -> revealed = h.uid to side },
                                onHide = { if (revealed?.first == h.uid) revealed = null },
                                onAct = { side -> revealed = null; (if (side == SwipeSide.RIGHT) rightKind else leftKind)?.let { vm.swipe(it, h) } },
                            ) {
                                Box {
                                    MailRow(h, selecting = state.selecting, selected = h.uid in state.selected,
                                        onClick = {
                                            when {
                                                state.selecting -> vm.select(h.uid)
                                                revealed?.first == h.uid -> revealed = null
                                                else -> { vm.keep(h.uid); onOpen(state.mailbox, h.uid) }
                                            }
                                        },
                                        onLongClick = { revealed = null; vm.longPress(h) },
                                        onStar = { vm.toggleFlag(h) })
                                    MessageMenu(expanded = state.menuFor == h.uid, canNote = vm.canNote, canCalendar = vm.canCalendar, suggested = state.menuSuggestion != null,
                                        onDismiss = { vm.closeMenu() }, onNote = { edit -> vm.addToNotes(h.uid, edit) }, onCalendar = { vm.calendarEntry(h.uid) })
                                }
                            }
                        }
                        if (state.loadingMore) item { Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(modifier = Modifier.size(24.dp)) } }
                        else if (state.next != null) item { TextButton(onClick = { vm.loadMore() }, modifier = Modifier.fillMaxWidth()) { Text(if (state.unreadOnly) "Look in older messages" else "Older messages") } }
                        else if (state.fromCache) item { Text("The newest ${state.items.size} kept on this phone; older ones once the suite answers.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                        else if (state.items.isNotEmpty()) item { Text(if (state.unreadOnly) "${shown.size} unread of ${state.total} in ${state.mailbox}" else "${state.total} in ${state.mailbox}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.fillMaxWidth().padding(16.dp), textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
                    }
                }
            }
        }
    }

    if (showFolders) {
        ModalBottomSheet(onDismissRequest = { showFolders = false }) {
            FolderList(state.mailboxes, state.mailbox, outboxPending = state.outboxPending, onOutbox = { showFolders = false; onOutbox() }) { showFolders = false; vm.openMailbox(it) }
        }
    }
}

/** All | Unread beside the "Updated" line (0.9.0): what the list shows of the folder; the unread count stays in the title. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UnreadFilter(unreadOnly: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    androidx.compose.material3.SingleChoiceSegmentedButtonRow(modifier.height(34.dp).testTag("unread-filter")) {
        listOf(false to "All", true to "Unread").forEachIndexed { i, (value, label) ->
            SegmentedButton(
                selected = unreadOnly == value, onClick = { onChange(value) },
                shape = androidx.compose.material3.SegmentedButtonDefaults.itemShape(i, 2),
                icon = {}, modifier = Modifier.testTag("filter-$label"),
            ) { Text(label, style = MaterialTheme.typography.labelMedium) }
        }
    }
}

/**
 * The long press's menu (0.9.0): the row is selected as before (tap others to add them; the bar acts on all), and the
 * message can become a note or a calendar entry. "Edit calendar entry" when the suite's calendar AI proposed one for it.
 */
@Composable
fun MessageMenu(expanded: Boolean, canNote: Boolean, canCalendar: Boolean, suggested: Boolean, onDismiss: () -> Unit, onNote: (edit: Boolean) -> Unit, onCalendar: () -> Unit) {
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss, modifier = Modifier.testTag("message-menu")) {
        DropdownMenuItem(text = { Text("Select more") }, leadingIcon = { Icon(Icons.Default.CheckCircle, null) }, onClick = onDismiss, modifier = Modifier.testTag("menu-select"))
        if (canNote) {
            DropdownMenuItem(text = { Text("Add to Notes") }, leadingIcon = { Icon(Icons.AutoMirrored.Filled.Note, null) }, onClick = { onNote(false) }, modifier = Modifier.testTag("menu-note"))
            DropdownMenuItem(text = { Text("Add to Notes and edit") }, leadingIcon = { Icon(Icons.Default.EditNote, null) }, onClick = { onNote(true) }, modifier = Modifier.testTag("menu-note-edit"))
        }
        if (canCalendar) DropdownMenuItem(text = { Text(if (suggested) "Edit calendar entry" else "Create calendar entry") }, leadingIcon = { Icon(Icons.Default.Event, null) }, onClick = onCalendar, modifier = Modifier.testTag("menu-calendar"))
    }
}

/** The one-box search's mail hits: title, who, when; each opens its message. */
@Composable
private fun SearchHits(hits: List<MailSearchHit>, total: Long, note: String?, onOpen: (String, Long) -> Unit) {
    if (hits.isEmpty()) { EmptyState("No message matches", detail = note, icon = Icons.Default.Search); return }
    LazyColumn(Modifier.fillMaxSize().testTag("search-hits")) {
        item { Text(if (total > hits.size) "$total found, the newest ${hits.size} shown" else "${hits.size} found", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) }
        items(hits, key = { "${it.mailbox}/${it.uid}" }) { h ->
            Column(Modifier.fillMaxWidth().clickable { onOpen(h.mailbox, h.uid) }) {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(h.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(listOfNotNull(h.snippet?.takeIf { it.isNotBlank() }, h.mailbox).joinToString(" · "), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text(h.`when`?.let { formatStamp(it) } ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
        note?.let { item { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp)) } }
    }
}

private suspend fun snapshotLastVisible(listState: androidx.compose.foundation.lazy.LazyListState, onLast: (Int) -> Unit) {
    androidx.compose.runtime.snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collect { onLast(it) }
}

@Composable
fun FolderList(mailboxes: List<Mailbox>, current: String, outboxPending: Int = 0, onOutbox: (() -> Unit)? = null, onPick: (String) -> Unit) {
    Column(Modifier.padding(bottom = 24.dp)) {
        Text("Folders", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (onOutbox != null) Row(Modifier.fillMaxWidth().clickable { onOutbox() }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Outbox, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(14.dp))
            Text("Outbox", modifier = Modifier.weight(1f))
            Text(if (outboxPending > 0) "$outboxPending waiting" else "on this phone", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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

/** The bar that stands in for the title while rows are selected: how many, and what to do with them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionBar(count: Int, onClose: () -> Unit, onRead: () -> Unit, onUnread: () -> Unit, onArchive: () -> Unit, onDelete: () -> Unit) {
    TopAppBar(
        modifier = Modifier.testTag("selection-bar"),
        navigationIcon = { IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Stop selecting") } },
        title = { Text("$count selected") },
        actions = {
            IconButton(onClick = onRead) { Icon(Icons.Default.MarkEmailRead, "Mark read") }
            IconButton(onClick = onUnread) { Icon(Icons.Default.MarkEmailUnread, "Mark unread") }
            IconButton(onClick = onArchive) { Icon(Icons.Default.Archive, "Archive") }
            IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, "Delete") }
        },
        colors = androidx.compose.material3.TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    )
}

/** The side a row was swiped to: [RIGHT] = the finger went right (the row's left edge uncovered). */
enum class SwipeSide { RIGHT, LEFT }

/**
 * One side's action as a row shows it (0.12.0): [ask] while it waits for a tap ("Trash?"), [now] past the full swipe
 * ("Trash"); [full] false: only the tap does it (deleting for good from the Trash); [removes]: the row leaves the list.
 */
data class SwipeSpec(val kind: SwipeKind, val ask: String, val now: String, val icon: androidx.compose.ui.graphics.vector.ImageVector, val full: Boolean = true, val removes: Boolean = true, val tag: String = "${kind.key}-confirm")

/** What [kind] looks like on the row [h] (a read row offers "Mark unread?", a starred one "Unstar?"); null: nothing on that side. */
fun swipeSpec(kind: SwipeKind, h: MailHeader, trashIsForGood: Boolean = false): SwipeSpec? = when (kind) {
    SwipeKind.ARCHIVE -> SwipeSpec(kind, "Archive?", "Archive", Icons.Default.Archive)
    SwipeKind.TRASH -> if (trashIsForGood) SwipeSpec(kind, "Delete for good?", "Delete for good", Icons.Default.DeleteForever, full = false)
                       else SwipeSpec(kind, "Trash?", "Trash", Icons.Default.Delete)
    SwipeKind.READ -> if (h.flags.seen) SwipeSpec(kind, "Mark unread?", "Mark unread", Icons.Default.MarkEmailUnread, removes = false)
                      else SwipeSpec(kind, "Mark read?", "Mark read", Icons.Default.MarkEmailRead, removes = false)
    SwipeKind.FLAG -> if (h.flags.flagged) SwipeSpec(kind, "Unstar?", "Unstar", Icons.Default.StarBorder, removes = false)
                      else SwipeSpec(kind, "Star?", "Star", Icons.Default.Star, removes = false)
    SwipeKind.NONE -> null
}

/**
 * A row that slides either way (0.12.0; right only, to archive, in 0.3.0-0.11.0). Let go past a third of the bar's
 * width and it stays open on the side's question ("Archive?", "Trash?", "Mark read?", "Star?") in the uncovered space: a
 * tap there does it; a tap on the row, a swipe back or five seconds close it. Let go past [FULL_SWIPE] of the row's
 * width and it is done straight away (the list offers Undo), unless the side says [SwipeSpec.full] false.
 *
 * 0.3.0-0.10.0 kept the finger's position in an Animatable moved by a coroutine per move event; on a phone the last of
 * those could run after the finger lifted and cancel the settling animation, and with it the call that made the bar
 * tappable: the bar stayed open and a tap on it did nothing. Since 0.11.0 the finger's position is plain state, the bar
 * is tappable whenever it shows, and the row is told open or closed before any animation runs.
 */
@Composable
fun SwipeActions(revealed: SwipeSide?, enabled: Boolean, right: SwipeSpec?, left: SwipeSpec?, onReveal: (SwipeSide) -> Unit, onHide: () -> Unit, onAct: (SwipeSide) -> Unit, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val revealPx = with(density) { 132.dp.toPx() }
    var widthPx by remember { mutableStateOf(0) }
    val fullPx = if (widthPx > 0) maxOf(revealPx * 1.5f, widthPx * FULL_SWIPE) else Float.MAX_VALUE
    val settle = remember { Animatable(0f) }
    var dragging by remember { mutableStateOf(false) }
    var dragX by remember { mutableStateOf(0f) }
    val x = if (dragging) dragX else settle.value
    val scope = rememberCoroutineScope()
    LaunchedEffect(revealed) {
        if (revealed != null) {
            if (!dragging) runCatching { settle.animateTo(if (revealed == SwipeSide.RIGHT) revealPx else -revealPx) }
            kotlinx.coroutines.delay(5000); onHide()
        } else if (!dragging && settle.value != 0f) runCatching { settle.animateTo(0f) }
    }
    val side = if (x > 0f) SwipeSide.RIGHT else SwipeSide.LEFT
    val spec = if (x > 0.5f) right else if (x < -0.5f) left else null
    val full = spec != null && spec.full && kotlin.math.abs(x) >= fullPx
    Box(Modifier.fillMaxWidth().onSizeChanged { widthPx = it.width }) {
        if (spec != null) {
            val (bg, fg) = swipeColours(spec.kind, full)
            Row(Modifier.matchParentSize().background(bg), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = if (side == SwipeSide.RIGHT) Arrangement.Start else Arrangement.End) {
                Row(
                    Modifier.fillMaxHeight().width(with(density) { kotlin.math.abs(x).toDp() })
                        .clickable(enabled = !dragging && kotlin.math.abs(x) > revealPx * 0.33f, onClickLabel = spec.now, onClick = { onAct(side) })
                        .testTag(spec.tag).padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (side == SwipeSide.RIGHT) Arrangement.Start else Arrangement.End,
                ) {
                    Icon(spec.icon, contentDescription = null, tint = fg)
                    Spacer(Modifier.width(8.dp))
                    Text(if (full) spec.now else spec.ask, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        Box(
            Modifier.offset { IntOffset(x.roundToInt(), 0) }.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                .draggable(
                    orientation = Orientation.Horizontal,
                    enabled = enabled && (right != null || left != null),
                    state = rememberDraggableState { d ->
                        val max = if (widthPx > 0) widthPx.toFloat() else revealPx * 1.6f
                        dragX = (dragX + d).coerceIn(if (left != null) -max else 0f, if (right != null) max else 0f)
                    },
                    onDragStarted = { dragX = settle.value; dragging = true; scope.launch { settle.stop() } },
                    onDragStopped = {
                        val at = dragX
                        val s = if (at > 0f) SwipeSide.RIGHT else SwipeSide.LEFT
                        val sp = if (at > 0f) right else left
                        val sign = if (at > 0f) 1f else -1f
                        settle.snapTo(at)
                        dragging = false
                        when {
                            sp == null -> { onHide(); runCatching { settle.animateTo(0f) } }
                            sp.full && kotlin.math.abs(at) >= fullPx -> {
                                onAct(s)
                                runCatching { settle.animateTo(sign * widthPx.toFloat()) }
                                kotlinx.coroutines.delay(if (sp.removes) 1500 else 150)
                                runCatching { settle.animateTo(0f) }
                            }
                            kotlin.math.abs(at) > revealPx * 0.33f -> { onReveal(s); runCatching { settle.animateTo(sign * revealPx) } }
                            else -> { onHide(); runCatching { settle.animateTo(0f) } }
                        }
                    },
                ),
        ) { content() }
    }
}

/** The bar's colours: the trash in the error colours, read/star in the tertiary ones, archive as in 0.11.0. */
@Composable
private fun swipeColours(kind: SwipeKind, full: Boolean): Pair<Color, Color> {
    val c = MaterialTheme.colorScheme
    return when (kind) {
        SwipeKind.TRASH -> if (full) c.error to c.onError else c.errorContainer to c.onErrorContainer
        SwipeKind.READ, SwipeKind.FLAG -> if (full) c.tertiary to c.onTertiary else c.tertiaryContainer to c.onTertiaryContainer
        else -> if (full) c.primaryContainer to c.onPrimaryContainer else c.secondaryContainer to c.onSecondaryContainer
    }
}

/** 0.11.0's archive-only row (kept for its tests): [SwipeActions] with Archive on the right and nothing on the left. */
@Composable
fun SwipeToArchive(revealed: Boolean, enabled: Boolean, onReveal: () -> Unit, onHide: () -> Unit, onArchive: () -> Unit, content: @Composable () -> Unit) =
    SwipeActions(revealed = if (revealed) SwipeSide.RIGHT else null, enabled = enabled, right = SwipeSpec(SwipeKind.ARCHIVE, "Archive?", "Archive", Icons.Default.Archive), left = null,
        onReveal = { onReveal() }, onHide = onHide, onAct = { onArchive() }, content = content)

/** How far across the row (a share of its width) a swipe acts without the question step ("Archive?"). */
const val FULL_SWIPE = 0.6f

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun MailRow(h: MailHeader, onClick: () -> Unit, onStar: () -> Unit, selecting: Boolean = false, selected: Boolean = false, onLongClick: (() -> Unit)? = null) {
    val unread = !h.flags.seen
    val weight = if (unread) FontWeight.Bold else FontWeight.Normal
    Column(
        Modifier.fillMaxWidth()
            .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick, onLongClickLabel = "Select")
            .testTag(if (unread) "row-unread" else "row-read"),
    ) {
        Row(Modifier.padding(start = 8.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            // the unread dot (or, while selecting, the row's check)
            Box(Modifier.width(20.dp), contentAlignment = Alignment.Center) {
                when {
                    selecting -> Icon(if (selected) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked, contentDescription = if (selected) "Selected" else "Not selected",
                        modifier = Modifier.size(18.dp), tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                    unread -> Box(Modifier.size(9.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary).semantics { contentDescription = "Unread" })
                }
            }
            Spacer(Modifier.width(4.dp))
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(h.fromParsed?.name?.takeIf { it.isNotBlank() } ?: MailRepository.nameOf(h.from), style = MaterialTheme.typography.bodyLarge, fontWeight = weight, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f),
                        color = if (unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.width(8.dp))
                    Text(formatStamp(h.date), style = MaterialTheme.typography.labelSmall, fontWeight = if (unread) FontWeight.Bold else null, color = if (unread) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (h.hasAttachments) { Icon(Icons.Default.AttachFile, contentDescription = "Has attachments", modifier = Modifier.size(14.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant); Spacer(Modifier.width(4.dp)) }
                    Text(h.subject?.takeIf { it.isNotBlank() } ?: "(no subject)", style = MaterialTheme.typography.bodyMedium, fontWeight = if (unread) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (unread) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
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
    onView: ((hearth.android.core.api.MailAttachment) -> Unit)? = null,
    /** The footer's "Add this to your calendar": the app's new-event form filled from the message; null: the link opens as a suite page. */
    onAddToCalendar: ((MailMessage) -> Unit)? = null,
    /** Another page of the account's own suite: shown in the app (a page sheet), never in the browser. Null: the browser. */
    onSuitePage: ((String) -> Unit)? = null,
    /** The block list in Settings. */
    onManageBlocked: (() -> Unit)? = null,
    /** Save to Drive (0.9.0); null: the suite has no drive. */
    driveSaver: DriveSaver? = null,
    /** Opens a drive folder (by id; null the top) after a save. */
    onOpenDriveFolder: ((Long?, String) -> Unit)? = null,
    /** 0.14.0, View source: the whole message (part null) or one part (an attached message, a text part); null: none. */
    onSource: ((partId: String?, name: String, type: String) -> Unit)? = null,
    /** 0.14.0: an image part shown in the app's quick view by its id; null: Open with. */
    onViewPart: ((hearth.android.core.api.MailPart) -> Unit)? = null,
) {
    val vm: MessageViewModel = viewModel(key = "$mailbox/$uid", factory = viewModelFactory { initializer { MessageViewModel(repo, mailbox, uid, downloader, driveSaver) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var menu by remember { mutableStateOf(false) }
    var moveSheet by remember { mutableStateOf(false) }
    var confirmTrash by remember { mutableStateOf(false) }
    var blockSheet by remember { mutableStateOf(false) }
    var linkSheet by remember { mutableStateOf<LinkCheck.Checked?>(null) }
    var partSheet by remember { mutableStateOf<hearth.android.core.api.MailPart?>(null) }
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    // a tap on a link of the text: the suite's own footer links in the app, the suite's other pages in the app, the rest in the browser
    val onLink: (String) -> Unit = { url ->
        when (val l = MailLink.classify(url, repo.baseDomain)) {
            is MailLink.Block -> if (repo.canBlock) blockSheet = true else onSuitePage?.invoke(l.url) ?: runCatching { uriHandler.openUri(l.url) }
            is MailLink.AddToCalendar -> state.message?.let { m -> onAddToCalendar?.invoke(m) } ?: onSuitePage?.invoke(l.url) ?: runCatching { uriHandler.openUri(l.url) }
            is MailLink.Suite -> onSuitePage?.invoke(l.url) ?: runCatching { uriHandler.openUri(l.url) }
            is MailLink.External -> when {
                l.url.startsWith("mailto:", ignoreCase = true) -> onReply(ComposeSeed(to = MailLinks.mailtoAddress(l.url), subject = MailLinks.mailtoSubject(l.url).orEmpty()))
                // 0.13.0: the real destination first, tracking parameters off the address that opens
                l.url.startsWith("http:", true) || l.url.startsWith("https:", true) -> linkSheet = LinkCheck.check(l.url)
                else -> runCatching { uriHandler.openUri(l.url) }
            }
        }
    }

    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    LaunchedEffect(state.gone) { if (state.gone) onBack() }
    val ctx = LocalContext.current
    // Open (0.10.0): the attachment from the app's cache to another app, by the chooser
    val openAttachment: (hearth.android.core.api.MailAttachment) -> Unit = { a ->
        vm.open(a, ctx.cacheDir) { f -> runCatching { onOpenFile(androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f).toString(), a.type) } }
    }
    // Download (0.10.0): saved into Downloads, said here; Open is the snackbar's action, nothing opens by itself
    LaunchedEffect(state.downloaded) {
        state.downloaded?.let { f ->
            val res = snackbar.showSnackbar("Saved to Downloads: ${f.displayName}", actionLabel = "Open", duration = androidx.compose.material3.SnackbarDuration.Long)
            vm.downloadedShown()
            if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) onOpenFile(f.uri, f.mimeType)
        }
    }
    // Forward as attachment (0.14.0): the .eml is fetched and checked, then a new message starts with it attached
    LaunchedEffect(state.forwardReady) {
        state.forwardReady?.let { fa ->
            vm.forwardTaken()
            val uri = runCatching { androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", fa.file).toString() }.getOrNull()
            if (uri != null) onReply(ComposeSeed(subject = fa.subject, from = fa.from, attachments = listOf(OutboxAttachment(uri = uri, name = fa.file.name, type = "message/rfc822", size = fa.file.length()))))
        }
    }
    LaunchedEffect(state.savedToDrive) {
        state.savedToDrive?.let { r ->
            val res = snackbar.showSnackbar(r.sentence, actionLabel = if (onOpenDriveFolder != null) "Open in Drive" else null, duration = androidx.compose.material3.SnackbarDuration.Long)
            vm.savedShown()
            if (res == androidx.compose.material3.SnackbarResult.ActionPerformed) onOpenDriveFolder?.invoke(r.folderId, r.folder.substringAfterLast('/'))
        }
    }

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
                            DropdownMenuItem(text = { Text("Archive") }, leadingIcon = { Icon(Icons.Default.Archive, null) }, onClick = { menu = false; vm.archive() })
                            DropdownMenuItem(text = { Text("Reply all") }, onClick = { menu = false; onReply(ComposeSeed.reply(m, all = true, rules = state.rules)) })
                            DropdownMenuItem(text = { Text("Forward") }, onClick = { menu = false; onReply(ComposeSeed.forward(m, rules = state.rules)) })
                            // 0.14.0: the whole message (hearthd 0.126.0's mail-raw)
                            if (vm.canForwardAsAttachment) DropdownMenuItem(text = { Text("Forward as attachment") }, leadingIcon = { Icon(Icons.Default.AttachFile, null) },
                                onClick = { menu = false; vm.forwardAsAttachment(ctx.filesDir) }, modifier = Modifier.testTag("menu-forward-attachment"))
                            if (vm.hasRaw && onSource != null) DropdownMenuItem(text = { Text("View source") }, leadingIcon = { Icon(Icons.Default.Code, null) },
                                onClick = { menu = false; onSource(null, WholeMessage.emlName(m.subject), "message/rfc822") }, modifier = Modifier.testTag("menu-view-source"))
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            state.message?.let { m ->
                if (state.isDraft) Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { onReply(ComposeSeed.draft(m)) }, modifier = Modifier.testTag("edit-draft")) { Icon(Icons.Default.Edit, null); Spacer(Modifier.width(6.dp)); Text("Go on writing") }
                } else Row(Modifier.fillMaxWidth().padding(8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                    TextButton(onClick = { onReply(ComposeSeed.reply(m, rules = state.rules)) }) { Icon(Icons.AutoMirrored.Filled.Reply, null); Spacer(Modifier.width(6.dp)); Text("Reply") }
                    TextButton(onClick = { onReply(ComposeSeed.reply(m, all = true, rules = state.rules)) }) { Icon(Icons.AutoMirrored.Filled.ReplyAll, null); Spacer(Modifier.width(6.dp)); Text("Reply all") }
                    TextButton(onClick = { onReply(ComposeSeed.forward(m, rules = state.rules)) }) { Icon(Icons.Default.Forward, null); Spacer(Modifier.width(6.dp)); Text("Forward") }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            if (state.forwarding) Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("forwarding")) {
                Text("Fetching the message to forward it as an attachment", style = MaterialTheme.typography.labelSmall)
                androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
            }
            val m = state.message
            when {
                state.loading && m == null -> LoadingBox(label = "Reading")
                m == null -> {}
                else -> MessageBody(m, saving = state.saving + state.opening, onSave = { att -> vm.save(att) }, onOpen = openAttachment, onView = onView, onLink = onLink,
                    imagesOn = state.imagesOn, onLoadImages = { vm.loadImages() }, onAlwaysImages = { vm.alwaysImages() },
                    asText = state.asText, onToggleText = { vm.toggleText() },
                    part = { a -> vm.partBytes(a) }, cidPart = { u -> vm.cidPart(u) },
                    toDrive = state.toDrive, onSaveToDrive = if (vm.savesToDrive) ({ list -> vm.saveToDrive(list) }) else null, driveFolder = vm.attachmentFolder,
                    repo = repo, partsBusy = state.partsBusy, onPart = if (vm.hasParts) ({ p -> partSheet = p }) else null)
            }
        }
    }

    partSheet?.let { p ->
        val action = WholeMessage.actionFor(p)
        val view: (() -> Unit)? = when (action) {
            WholeMessage.PartAction.VIEW_IMAGE -> onViewPart?.let { v -> { partSheet = null; v(p) } }
            WholeMessage.PartAction.VIEW_TEXT, WholeMessage.PartAction.VIEW_MESSAGE -> onSource?.let { s -> { partSheet = null; s(p.id, WholeMessage.partFileName(p), p.mime) } }
            else -> null
        }
        PartSheet(p, onView = view,
            onOpen = { partSheet = null; vm.openPart(p, ctx.cacheDir) { f -> runCatching { onOpenFile(androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f).toString(), p.mime) } } },
            onSave = { partSheet = null; vm.savePart(p) }, onDismiss = { partSheet = null })
    }
    if (confirmTrash) ConfirmDialog("Move to Trash?", "The message goes to the Trash; from the Trash it is deleted for good.", "Trash", onConfirm = { confirmTrash = false; vm.trash() }, onDismiss = { confirmTrash = false }, destructive = true)
    if (blockSheet) state.message?.let { m ->
        BlockFromMessageSheet(repo, MailLink.blockable(m, state.rules), onDismiss = { blockSheet = false }, onManage = onManageBlocked?.let { go -> { blockSheet = false; go() } })
    }
    linkSheet?.let { c -> ExternalLinkSheet(c, onOpen = { url -> linkSheet = null; runCatching { uriHandler.openUri(url) } }, onDismiss = { linkSheet = null }) }
    if (moveSheet) ModalBottomSheet(onDismissRequest = { moveSheet = false }) {
        FolderList(state.mailboxes.filter { it.name != mailbox }, "") { moveSheet = false; vm.moveTo(it) }
    }
}

@Composable
private fun MessageBody(
    m: MailMessage, saving: Set<Int>, onSave: (hearth.android.core.api.MailAttachment) -> Unit, onView: ((hearth.android.core.api.MailAttachment) -> Unit)? = null, onLink: (String) -> Unit = {},
    onOpen: (hearth.android.core.api.MailAttachment) -> Unit = onSave,
    imagesOn: Boolean = false, onLoadImages: () -> Unit = {}, onAlwaysImages: (() -> Unit)? = null,
    asText: Boolean = false, onToggleText: () -> Unit = {},
    part: suspend (hearth.android.core.api.MailAttachment) -> ByteArray? = { null }, cidPart: suspend (String) -> Pair<String, ByteArray>? = { null },
    toDrive: Map<Int, Float> = emptyMap(), onSaveToDrive: ((List<hearth.android.core.api.MailAttachment>) -> Unit)? = null, driveFolder: String = MailPrefs.DEFAULT_ATTACHMENT_FOLDER,
    repo: MailRepository? = null, partsBusy: Set<String> = emptySet(), onPart: ((hearth.android.core.api.MailPart) -> Unit)? = null,
) {
    // multipart/alternative: the HTML when the suite gives it, else the text (hearthd 0.120.1 gives the text only)
    val dark = mailDarkColours()
    val prepared = remember(m.html, imagesOn, dark) { m.html?.takeIf { it.isNotBlank() }?.let { HtmlMail.prepare(it, HtmlMail.Options(loadImages = imagesOn, dark = dark)) } }
    // the WebView could not show the page (0.10.0): the text instead, with why, never Chromium's error page
    var htmlFailed by remember(m.uid, m.mailbox) { mutableStateOf<String?>(null) }
    // 0.12.0: the suite's `inline` + `content_id` decide (hearthd 0.124.0); such a part is shown in place, never listed
    val htmlShown = prepared != null && htmlFailed == null && !asText
    val inlineShown = remember(prepared, m.attachments, htmlFailed) { if (htmlShown) HtmlMail.shownInline(prepared, m.attachments) else HtmlMail.shownUnderText(m, htmlShown = false) }
    val listed = m.attachments.filter { it.index !in inlineShown }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text(m.subject?.takeIf { it.isNotBlank() } ?: "(no subject)", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        MessageHeader(m, htmlAvailable = prepared != null && htmlFailed == null, asText = asText, onToggleText = onToggleText, repo = repo, partsBusy = partsBusy, onPart = onPart)
        if (listed.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (listed.size == 1) "Attachment" else "${listed.size} attachments", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                if (onSaveToDrive != null && listed.size > 1) TextButton(onClick = { onSaveToDrive(listed) }, enabled = listed.any { it.index !in toDrive }, modifier = Modifier.testTag("save-all-drive")) {
                    Icon(Icons.Default.CloudUpload, null, Modifier.size(18.dp)); Spacer(Modifier.width(6.dp)); Text("Save all to Drive")
                }
            }
            listed.forEach { a ->
                val viewable = onView != null && hearth.android.core.ui.quickViewKind(a.name ?: "", null, a.type) != null
                Column(Modifier.fillMaxWidth()) {
                    Row(Modifier.fillMaxWidth().clickable(enabled = a.index !in saving) { if (viewable) onView!!(a) else onOpen(a) }.padding(vertical = 8.dp).testTag("attachment-${a.index}"), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.AttachFile, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(a.name ?: "attachment ${a.index}", maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(listOfNotNull(a.type, formatBytes(a.size).takeIf { it.isNotEmpty() }).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (onSaveToDrive != null) {
                            if (a.index in toDrive) CircularProgressIndicator(Modifier.size(20.dp).testTag("drive-progress"), strokeWidth = 2.dp)
                            else IconButton(onClick = { onSaveToDrive(listOf(a)) }, modifier = Modifier.testTag("save-drive-${a.index}")) { Icon(Icons.Default.CloudUpload, "Save to Drive ($driveFolder)", tint = MaterialTheme.colorScheme.primary) }
                        }
                        if (a.index in saving) CircularProgressIndicator(Modifier.size(20.dp).testTag("attachment-busy"), strokeWidth = 2.dp)
                        else {
                            IconButton(onClick = { onSave(a) }, modifier = Modifier.testTag("download-${a.index}")) { Icon(Icons.Default.Download, "Download", tint = MaterialTheme.colorScheme.primary) }
                            IconButton(onClick = { onOpen(a) }, modifier = Modifier.testTag("open-${a.index}")) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open", tint = MaterialTheme.colorScheme.primary) }
                        }
                    }
                    toDrive[a.index]?.let { f -> androidx.compose.material3.LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().padding(start = 34.dp)) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Spacer(Modifier.height(12.dp))
        if (prepared != null && htmlFailed == null && !asText) {
            // Roundcube's banner (0.13.0): only when this rendering really held remote content back
            if (prepared.blocked) {
                RemoteContentBanner(m.fromAddress ?: MailRepository.addressOf(m.from), onAllowOnce = onLoadImages, onAlways = onAlwaysImages)
                Spacer(Modifier.height(8.dp))
            }
            HtmlMailView(prepared, loadImages = imagesOn, onLink = onLink, part = cidPart, onFailed = { why -> htmlFailed = why })
        } else {
            val body = m.text?.takeIf { it.isNotBlank() } ?: if (m.textFrom == "none") "(this message has no text part)" else ""
            val linkColor = MaterialTheme.colorScheme.primary
            val quoteColor = MaterialTheme.colorScheme.onSurfaceVariant
            val linked = remember(body, linkColor, quoteColor) { linkedText(body, linkColor, quoteColor) { url -> onLink(url) } }
            SelectionContainer { Text(linked, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("message-body")) }
            val inline = remember(m, htmlFailed) { HtmlMail.inlineImages(m, htmlShown = false) }
            if (inline.isNotEmpty()) { Spacer(Modifier.height(8.dp)); InlineImages(inline, bytes = part, onOpen = { a -> if (onView != null) onView(a) else onOpen(a) }) }
            htmlFailed?.let { why -> Text("Shown as text: the HTML of this message could not be shown ($why).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp)) }
            if (m.textFrom == "html" && prepared == null && !asText) Text("Shown as text: the message was HTML, and this suite answers its text only.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp))
        }
        Spacer(Modifier.height(48.dp))
    }
}

/**
 * The header as Roundcube shows it (0.13.0): "From <sender> on <date>", then Details (To, Cc, Reply-To, the date
 * whole), Headers (the message's header lines) and the Plain text / HTML switch for this message.
 */
@Composable
private fun MessageHeader(m: MailMessage, htmlAvailable: Boolean, asText: Boolean, onToggleText: () -> Unit, repo: MailRepository? = null,
                          partsBusy: Set<String> = emptySet(), onPart: ((hearth.android.core.api.MailPart) -> Unit)? = null) {
    var details by remember(m.uid, m.mailbox) { mutableStateOf(false) }
    var headers by remember(m.uid, m.mailbox) { mutableStateOf(false) }
    val sender = m.from?.takeIf { it.isNotBlank() } ?: "(no sender)"
    Text(buildString { append("From "); append(sender.substringBefore(" <").trim('"').ifBlank { sender }); m.date?.let { append(" on "); append(formatStampLong(it)) } },
        style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("message-from-line"))
    Row(verticalAlignment = Alignment.CenterVertically) {
        HeaderLink(if (details) "Hide details" else "Details", Icons.Default.Email, "header-details") { details = !details }
        HeaderLink("Headers", Icons.Default.Info, "header-headers") { headers = true }
        if (htmlAvailable) HeaderLink(if (asText) "HTML" else "Plain text", Icons.AutoMirrored.Filled.Notes, "header-astext", onToggleText)
    }
    if (details) Column(Modifier.padding(start = 4.dp, bottom = 4.dp).testTag("header-details-box")) {
        // 0.16.0: names read leniently (a comma inside a name stays in it), the suite's own reading when it gives one
        HeaderLine("From", m.fromParsed?.let { AddressList.display(listOf(it), null) } ?: m.from?.let { AddressList.display(it) })
        HeaderLine("To", m.to?.let { AddressList.display(m.toList, it) })
        HeaderLine("Cc", m.cc?.let { AddressList.display(m.ccList, it) })
        HeaderLine("Reply-To", m.replyTo?.let { AddressList.display(m.replyToList, it) })
        HeaderLine("Date", formatStampLong(m.date))
        // 0.14.0: every MIME part (hearthd 0.126.0's `parts`), so nothing in a message is out of reach
        if (onPart != null && m.parts.isNotEmpty()) PartsList(m.parts, partsBusy, onPart)
    }
    if (headers) HeadersDialog(m, repo, onDismiss = { headers = false })
}

@Composable
private fun HeaderLink(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, onClick: () -> Unit) {
    Row(Modifier.clip(RoundedCornerShape(4.dp)).clickable(onClick = onClick).padding(end = 12.dp, top = 8.dp, bottom = 8.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Before an outside link opens (0.13.0): where it really goes (the host, large), the address that opens with the
 * tracking parameters taken off (which ones, said), and Open / Open as is / Cancel.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExternalLinkSheet(c: LinkCheck.Checked, onOpen: (String) -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp).testTag("link-sheet")) {
            Text("Open this link?", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(10.dp))
            Text("It goes to", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(c.host.ifBlank { "(no address)" }, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.testTag("link-host"))
            if (!c.secure) Text("Not encrypted (http).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            Text(c.cleaned, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("link-cleaned"))
            if (c.removed.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text("Tracking taken off: ${c.removed.joinToString(", ")}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("link-removed"))
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("link-cancel")) { Text("Cancel") }
                if (c.removed.isNotEmpty()) TextButton(onClick = { onOpen(c.original) }, modifier = Modifier.testTag("link-open-as-is")) { Text("Open as is") }
                androidx.compose.material3.Button(onClick = { onOpen(c.cleaned) }, modifier = Modifier.testTag("link-open")) { Text("Open") }
            }
        }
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
fun ComposeScreen(
    repo: MailRepository,
    seed: ComposeSeed,
    onDone: () -> Unit,
    onBack: () -> Unit,
    enqueueSend: () -> Unit = {},
    /** Opens the drive picker; its answer comes back through [pickedDriveFile]. Null: no drive to pick from. */
    onPickDriveFile: (() -> Unit)? = null,
    pickedDriveFile: DriveAttachment? = null,
    onPickedTaken: () -> Unit = {},
) {
    val vm: ComposeViewModel = viewModel(factory = viewModelFactory { initializer { ComposeViewModel(repo, enqueueSend, seed) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var attachMenu by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        vm.addAttachments(uris.map { uri ->
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            describeAttachment(context.contentResolver, uri)
        })
    }
    LaunchedEffect(pickedDriveFile) { pickedDriveFile?.let { vm.addDriveFile(it); onPickedTaken() } }
    var to by rememberSaveable { mutableStateOf(seed.to) }
    var cc by rememberSaveable { mutableStateOf(seed.cc) }
    var bcc by rememberSaveable { mutableStateOf(seed.bcc) }
    var subject by rememberSaveable { mutableStateOf(seed.subject) }
    var text by rememberSaveable { mutableStateOf(seed.text) }
    var showCc by rememberSaveable { mutableStateOf(seed.cc.isNotBlank() || seed.bcc.isNotBlank()) }
    var confirmDiscard by remember { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    val dirty = to.isNotBlank() || subject.isNotBlank() || text.isNotBlank()

    LaunchedEffect(state.queuedId) { if (state.queuedId != null) onDone() }
    LaunchedEffect(state.closeAfterSave) { if (state.closeAfterSave) onBack() }
    LaunchedEffect(state.notice) { state.notice?.let { if (!state.closeAfterSave) snackbar.showSnackbar(it); vm.clearNotice() } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(when { seed.draftUid != null -> "Draft"; seed.inReplyTo != null -> "Reply"; else -> "New message" }) },
                navigationIcon = { IconButton(onClick = { if (dirty) confirmDiscard = true else onBack() }) { Icon(Icons.Default.Close, "Discard") } },
                actions = {
                    if (vm.keepsDrafts) {
                        if (state.savingDraft) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                        else TextButton(onClick = { vm.saveDraft(to, cc, bcc, subject, text, seed.inReplyTo) }, enabled = dirty, modifier = Modifier.testTag("save-draft")) { Text("Save") }
                    }
                    if (vm.takesAttachments) Box {
                        IconButton(onClick = { if (onPickDriveFile != null) attachMenu = true else picker.launch(arrayOf("*/*")) }, modifier = Modifier.testTag("attach")) { Icon(Icons.Default.AttachFile, "Attach") }
                        DropdownMenu(expanded = attachMenu, onDismissRequest = { attachMenu = false }) {
                            DropdownMenuItem(text = { Text("A file on this phone") }, onClick = { attachMenu = false; picker.launch(arrayOf("*/*")) })
                            DropdownMenuItem(text = { Text("A file from your drive") }, onClick = { attachMenu = false; onPickDriveFile?.invoke() })
                        }
                    }
                    if (state.queuing) CircularProgressIndicator(Modifier.size(24.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                    else IconButton(onClick = { vm.send(to, cc, bcc, subject, text, seed.inReplyTo) }, enabled = to.isNotBlank(), modifier = Modifier.testTag("send")) { Icon(Icons.Default.Send, "Send") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding().verticalScroll(rememberScrollState())) {
            state.error?.let { ErrorBanner(it) }
            Column(Modifier.padding(horizontal = 16.dp)) {
                FromRow(state.from, onClick = { picking = true; vm.loadChoices(refresh = true) })
                // 0.15.0: each address field suggests from the address book, recent mail and (on the phone only) the phone's contacts
                val dropdown by vm.recipients.state.collectAsStateWithLifecycle()
                RecipientInput(RecipientField.TO, to, { to = it }, vm.recipients, dropdown,
                    trailingIcon = if (!showCc) ({ TextButton(onClick = { showCc = true }) { Text("Cc/Bcc") } }) else null)
                if (showCc) {
                    RecipientInput(RecipientField.CC, cc, { cc = it }, vm.recipients, dropdown)
                    RecipientInput(RecipientField.BCC, bcc, { bcc = it }, vm.recipients, dropdown)
                }
                OutlinedTextField(value = subject, onValueChange = { subject = it }, label = { Text("Subject") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Message") }, modifier = Modifier.fillMaxWidth().height(320.dp))
                if (state.attachments.isNotEmpty() || state.driveFiles.isNotEmpty()) {
                    Text("Attachments", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                    state.attachments.forEach { a ->
                        AssistChip(onClick = { vm.removeAttachment(a.uri) }, label = { Text(listOfNotNull(a.name, formatBytes(a.size).takeIf { it.isNotEmpty() }).joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Default.AttachFile, null, Modifier.size(16.dp)) }, trailingIcon = { Icon(Icons.Default.Close, "Remove", Modifier.size(16.dp)) })
                    }
                    state.driveFiles.forEach { d ->
                        AssistChip(onClick = { vm.removeDriveFile(d.id) }, label = { Text(listOfNotNull(d.name, formatBytes(d.size).takeIf { it.isNotEmpty() }, "drive").joinToString(" · "), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                            leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(16.dp)) }, trailingIcon = { Icon(Icons.Default.Close, "Remove", Modifier.size(16.dp)) })
                    }
                    if (vm.keepsDrafts) Text("A saved draft keeps the text, not the attachments: attach when sending.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
                if (!vm.takesAttachments) Text("This suite's API sends plain text; attachments arrive with a later hearthd.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                Text("Send puts the message in the outbox; it goes at once with a connection and waits for one without.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 8.dp))
                Spacer(Modifier.height(32.dp))
            }
        }
    }
    if (picking) FromPicker(
        current = state.from, choices = state.choices, loading = state.choicesLoading, error = state.choicesError, rule = state.rules.rule?.takeIf { it.length <= 240 },
        onPick = { vm.chooseFrom(it); picking = false }, onType = { a -> vm.useTyped(a).also { if (it == null) picking = false } },
        onRetry = { vm.loadChoices(refresh = true) }, onDismiss = { picking = false },
    )
    if (confirmDiscard) {
        if (vm.keepsDrafts) androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDiscard = false },
            title = { Text("Keep this message?") },
            text = { Text("Save it to Drafts with its From, or discard it.") },
            confirmButton = { TextButton(onClick = { confirmDiscard = false; vm.saveDraft(to, cc, bcc, subject, text, seed.inReplyTo, close = true) }, modifier = Modifier.testTag("discard-save")) { Text("Save draft") } },
            dismissButton = { TextButton(onClick = { confirmDiscard = false; onBack() }) { Text("Discard", color = MaterialTheme.colorScheme.error) } },
        )
        else ConfirmDialog("Discard this message?", "Nothing is kept: this suite's API has no drafts.", "Discard", onConfirm = { confirmDiscard = false; onBack() }, onDismiss = { confirmDiscard = false }, destructive = true)
    }
}

/** The From row of the compose screen: the address the message leaves from; a tap opens the picker. */
@Composable
fun FromRow(from: String?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 10.dp).testTag("from-row").semantics { contentDescription = "From ${from ?: "your address"}" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("From", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(56.dp))
        Text(from ?: "your address", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).testTag("from-value"))
        Icon(androidx.compose.material.icons.Icons.Default.ArrowDropDown, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

/**
 * The From picker: a full-screen list of the suite's addresses (lazy, filtered by a search box: an account may have
 * a thousand and more), and "Use another address" for one typed -- any address at the account's own domain (a masked
 * address made up on the spot), at a catch-all domain of its, or one listed. A pattern row starts the typed address
 * at its domain. A refusal shows in the suite's own words.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FromPicker(
    current: String?, choices: List<FromChoice>, loading: Boolean, error: String?, rule: String?,
    onPick: (String) -> Unit, onType: (String) -> String?, onRetry: () -> Unit, onDismiss: () -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    // a pattern row starts the field at its domain with the cursor in front: the person types the name part
    var typedValue by rememberSaveable(stateSaver = androidx.compose.ui.text.input.TextFieldValue.Saver) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue("")) }
    val typed = typedValue.text
    var refusal by remember { mutableStateOf<String?>(null) }
    val typedFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    var focusTyped by remember { mutableStateOf(false) }
    LaunchedEffect(focusTyped) { if (focusTyped) { runCatching { typedFocus.requestFocus() }; focusTyped = false } }
    val shown = remember(choices, query) { choices.filter { it.matches(query) } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        androidx.compose.material3.Surface(Modifier.fillMaxSize().testTag("from-picker")) {
            Column(Modifier.fillMaxSize().imePadding()) {
                TopAppBar(title = { Text("Send from") }, navigationIcon = { IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Close") } })
                Column(Modifier.padding(horizontal = 16.dp)) {
                    Text("Use another address", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = typedValue, onValueChange = { typedValue = it; refusal = null }, singleLine = true,
                            placeholder = { Text("name@your-domain") },
                            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { refusal = onType(typed) }),
                            modifier = Modifier.weight(1f).focusRequester(typedFocus).testTag("from-typed"),
                        )
                        Button(onClick = { refusal = onType(typed) }, enabled = typed.isNotBlank(), modifier = Modifier.testTag("from-use")) { Text("Use") }
                    }
                    refusal?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).testTag("from-refusal")) }
                    if (choices.size > 8 || query.isNotEmpty()) OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true, leadingIcon = { Icon(Icons.Default.Search, null) },
                        placeholder = { Text("Search ${choices.size} addresses") }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).testTag("from-search"),
                    )
                    when {
                        loading && choices.size <= 2 -> Row(Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Asking the suite for your addresses", style = MaterialTheme.typography.bodySmall) }
                        error != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Your other addresses could not be listed: $error", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                            TextButton(onClick = onRetry) { Text("Retry") }
                        }
                        query.isNotEmpty() -> Text("${shown.size} of ${choices.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                    }
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("from-list")) {
                    items(shown, key = { (it.address ?: ("*@" + it.domain)).lowercase() }) { c ->
                        val chosen = c.address != null && c.address.equals(current, ignoreCase = true)
                        Row(
                            Modifier.fillMaxWidth().clickable {
                                if (c.address != null) onPick(c.address) else { typedValue = androidx.compose.ui.text.input.TextFieldValue("@" + c.domain, androidx.compose.ui.text.TextRange(0)); refusal = null; focusTyped = true }
                            }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("from-choice"),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(c.label, style = MaterialTheme.typography.bodyLarge, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Normal, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                c.note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                            }
                            if (chosen) Icon(Icons.Default.Check, "Chosen", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    if (rule != null) item {
                        Text(rule.replaceFirstChar { it.uppercase() } + ".", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(16.dp))
                    }
                }
            }
        }
    }
}

/** A picked document as the outbox keeps it: its display name, type and size from the resolver. */
fun describeAttachment(resolver: android.content.ContentResolver, uri: Uri): OutboxAttachment {
    var name = uri.lastPathSegment?.substringAfterLast('/') ?: "file"
    var size = -1L
    runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                c.getColumnIndex(OpenableColumns.DISPLAY_NAME).takeIf { it >= 0 }?.let { i -> c.getString(i)?.let { name = it } }
                c.getColumnIndex(OpenableColumns.SIZE).takeIf { it >= 0 }?.let { i -> if (!c.isNull(i)) size = c.getLong(i) }
            }
        }
    }
    return OutboxAttachment(uri = uri.toString(), name = name, type = resolver.getType(uri), size = size)
}

// ---- the outbox ------------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OutboxScreen(repo: MailRepository, onBack: () -> Unit, enqueueSend: () -> Unit, onEdit: ((ComposeSeed) -> Unit)? = null) {
    val vm: OutboxViewModel = viewModel(factory = viewModelFactory { initializer { OutboxViewModel(repo, enqueueSend) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var discarding by remember { mutableStateOf<OutboxItem?>(null) }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Outbox") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = { if (state.items.any { it.isFailed }) TextButton(onClick = { vm.retryAll() }) { Text("Retry all") } })
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (state.items.isEmpty()) EmptyState("The outbox is empty", detail = "Messages you send wait here until they have gone; a failed one stays with the server's words.", icon = Icons.Default.Outbox)
            else LazyColumn(Modifier.fillMaxSize().testTag("outbox-list")) {
                items(state.items, key = { it.id }) { item ->
                    OutboxRow(item, onRetry = { vm.retry(item) }, onDiscard = { discarding = item },
                        // a refused message without files of the phone opens again to fix (its From, say); the row goes
                        onEdit = if (onEdit != null && item.isFailed && item.attachments.isEmpty()) { { vm.discard(item); onEdit(ComposeSeed.outbox(item)) } } else null)
                }
            }
        }
    }
    discarding?.let { item -> ConfirmDialog("Discard this message?", "It was never sent; nothing of it is kept.", "Discard", onConfirm = { discarding = null; vm.discard(item) }, onDismiss = { discarding = null }, destructive = true) }
}

@Composable
private fun OutboxRow(item: OutboxItem, onRetry: () -> Unit, onDiscard: () -> Unit, onEdit: (() -> Unit)? = null) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(
                when { item.isSent -> Icons.Default.Check; item.isFailed -> Icons.Default.ErrorOutline; else -> Icons.Default.CloudQueue },
                contentDescription = item.state,
                tint = when { item.isSent -> hearth.android.core.ui.Skin.Success; item.isFailed -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurfaceVariant },
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.subject.ifBlank { "(no subject)" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text("To ${item.to.joinToString(", ")}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                item.from?.let { Text("From $it", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                val line = when {
                    item.isSent -> "Sent" + (item.savedTo?.let { ", a copy in $it" } ?: "") + " · ${formatStamp(item.lastTriedAt?.let { java.time.Instant.ofEpochMilli(it).toString() })}"
                    item.isFailed -> item.error ?: "failed"
                    item.state == "sending" -> "Sending"
                    item.error != null -> "Waiting for a connection (${item.error})"
                    else -> "Waiting to send" + (if (item.attachments.isNotEmpty() || item.driveIds.isNotEmpty()) ", ${item.attachments.size + item.driveIds.size} attachment(s)" else "")
                }
                Text(line, style = MaterialTheme.typography.labelSmall, color = if (item.isFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 6, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.testTag("outbox-line"))
            }
            if (onEdit != null) IconButton(onClick = onEdit, modifier = Modifier.testTag("outbox-edit")) { Icon(Icons.Default.Edit, "Edit") }
            if (item.isFailed) IconButton(onClick = onRetry) { Icon(Icons.Default.Replay, "Retry") }
            if (!item.isSent) IconButton(onClick = onDiscard) { Icon(Icons.Default.Delete, "Discard", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}


/** The text with every web address a link: a tap goes to [onLink] (the screen decides: the app, a suite page, or the browser). */
fun linkedText(text: String, color: androidx.compose.ui.graphics.Color, quoteColor: androidx.compose.ui.graphics.Color? = null, onLink: (String) -> Unit): androidx.compose.ui.text.AnnotatedString =
    androidx.compose.ui.text.buildAnnotatedString {
        append(text)
        // quoted lines ("> ...") in a quieter colour, as mail apps show a reply's history
        if (quoteColor != null) for (r in MailLinks.quotedLines(text)) addStyle(androidx.compose.ui.text.SpanStyle(color = quoteColor), r.first, r.last + 1)
        for (r in MailLink.find(text)) {
            val url = text.substring(r.first, r.last + 1)
            addLink(androidx.compose.ui.text.LinkAnnotation.Clickable(url, androidx.compose.ui.text.TextLinkStyles(androidx.compose.ui.text.SpanStyle(color = color, textDecoration = androidx.compose.ui.text.style.TextDecoration.Underline))) { onLink(url) }, r.first, r.last + 1)
        }
    }

/**
 * The click-to-block link's page, in the app: the message's masked addresses (the ones it came to that are the
 * account's, not its own address), ticked, and Add to block list -- block-address for each; one blocked already says
 * so. The account's own address is never offered (that would stop all of its mail).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BlockFromMessageSheet(repo: MailRepository, addresses: List<String>, onDismiss: () -> Unit, onManage: (() -> Unit)?) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var ticked by remember(addresses) { mutableStateOf(addresses.toSet()) }
    var blocked by remember { mutableStateOf<Set<String>>(emptySet()) }
    var working by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(addresses) {
        // which of them are blocked already (the suite's list, filtered by each address)
        val already = mutableSetOf<String>()
        for (a in addresses) runCatching { repo.blocked(a) }.getOrNull()?.forEach { b -> if (b.address.equals(a, ignoreCase = true)) already += a }
        blocked = already; ticked = ticked - already
    }
    ModalBottomSheet(onDismissRequest = onDismiss, modifier = Modifier.testTag("block-sheet")) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
            Text("Block addresses", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            if (addresses.isEmpty()) Text("This message came to your own address only: there is nothing to block here. Your own address cannot be blocked.", style = MaterialTheme.typography.bodyMedium)
            else {
                Text("This message was sent to the addresses below. Untick any you do NOT want to block; mail to a blocked address is refused.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                addresses.forEach { a ->
                    val isBlocked = a in blocked
                    Row(Modifier.fillMaxWidth().clickable(enabled = !isBlocked && !working) { ticked = if (a in ticked) ticked - a else ticked + a }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.Checkbox(checked = isBlocked || a in ticked, onCheckedChange = { on -> ticked = if (on) ticked + a else ticked - a }, enabled = !isBlocked && !working, modifier = Modifier.testTag("block-tick-$a"))
                        Column {
                            Text(a, style = MaterialTheme.typography.bodyLarge)
                            if (isBlocked) Text("blocked already", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            result?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 8.dp).testTag("block-result")) }
            error?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp)) }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (working) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else androidx.compose.material3.Button(onClick = {
                    val want = ticked - blocked
                    working = true; error = null
                    scope.launch {
                        val done = mutableListOf<String>()
                        for (a in want) runCatching { repo.block(a) }.onSuccess { done += a }.onFailure { e -> error = (error?.let { "$it\n" } ?: "") + "$a: " + e.userMessage() }
                        blocked = blocked + done; ticked = ticked - done.toSet(); working = false
                        if (done.isNotEmpty()) result = "Blocked: " + done.joinToString(", ") + ". Mail to " + (if (done.size == 1) "it" else "them") + " is refused from now on."
                    }
                }, enabled = (ticked - blocked).isNotEmpty(), modifier = Modifier.testTag("block-add")) { Text("Add to block list") }
                onManage?.let { TextButton(onClick = it, modifier = Modifier.testTag("block-manage")) { Text("Manage blocked addresses") } }
            }
        }
    }
}
