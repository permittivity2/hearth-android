package hearth.android.feature.drive

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.DriveItem
import hearth.android.core.api.Downloader
import hearth.android.core.ui.CacheAgeLine
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.quickViewKind
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.TextPromptDialog
import hearth.android.core.ui.formatBytes
import hearth.android.core.ui.formatStamp

fun iconFor(item: DriveItem): ImageVector = when {
    item.isDir -> Icons.Default.Folder
    item.kind == "image" -> Icons.Default.Image
    item.kind == "video" -> Icons.Default.Videocam
    item.kind == "pdf" -> Icons.Default.PictureAsPdf
    item.kind == "text" -> Icons.Default.Description
    else -> Icons.AutoMirrored.Filled.InsertDriveFile
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveScreen(repo: DriveRepository, downloader: Downloader, onOpenFile: (uriString: String, mime: String?) -> Unit, onQuickView: ((DriveItem) -> Unit)? = null, modifier: Modifier = Modifier, startAt: Crumb? = null,
                invites: hearth.android.core.ui.InviteBoxModel? = null) {
    val vm: DriveViewModel = viewModel(key = "drive/${startAt?.id ?: "top"}", factory = viewModelFactory { initializer { DriveViewModel(repo, downloader, startAt) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current
    var fabMenu by remember { mutableStateOf(false) }
    var newFolder by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<DriveItem?>(null) }
    var trashing by remember { mutableStateOf<DriveItem?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.upload(context.contentResolver, uris) }

    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    LaunchedEffect(Unit) { vm.resumed() }
    BackHandler(enabled = state.crumbs.size > 1) { vm.up() }

    Scaffold(
        modifier = modifier,
        topBar = {
            TopAppBar(
                title = { Text(state.folderName, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (state.crumbs.size > 1) IconButton(onClick = { vm.up() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") } },
                actions = { invites?.let { hearth.android.core.ui.InviteAction(it) }; IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") } },
            )
        },
        floatingActionButton = {
            Box {
                FloatingActionButton(onClick = { fabMenu = true }) { Icon(Icons.Default.Add, "Add") }
                DropdownMenu(expanded = fabMenu, onDismissRequest = { fabMenu = false }) {
                    DropdownMenuItem(text = { Text("Upload files") }, leadingIcon = { Icon(Icons.Default.UploadFile, null) }, onClick = { fabMenu = false; picker.launch(arrayOf("*/*")) })
                    DropdownMenuItem(text = { Text("New folder") }, leadingIcon = { Icon(Icons.Default.CreateNewFolder, null) }, onClick = { fabMenu = false; newFolder = true })
                }
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Crumbs(state.crumbs, onJump = { vm.jumpTo(it) })
            state.upload?.let { u ->
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text("Uploading ${u.files} file(s): ${formatBytes(u.done)} of ${formatBytes(u.total)}", style = MaterialTheme.typography.labelSmall)
                    LinearProgressIndicator(progress = { u.fraction }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
                }
            }
            CacheAgeLine(fetchedAt = state.fetchedAt, refreshing = state.refreshing, failed = state.error?.takeIf { state.items.isNotEmpty() })
            state.error?.takeIf { state.items.isEmpty() }?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox(label = "Listing ${state.folderName}")
                state.items.isEmpty() && state.error == null -> EmptyState("This folder is empty", detail = "Upload a file or make a folder with the + button.", icon = Icons.Default.Folder)
                state.items.isEmpty() -> EmptyState("Nothing here yet", detail = "Nothing of ${state.folderName} is on this phone and the suite did not answer.", icon = Icons.Default.Folder)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(state.items, key = { it.id }) { item ->
                        DriveRow(item, busy = item.id in state.busy,
                            onClick = {
                                when {
                                    item.isDir -> vm.open(item)
                                    onQuickView != null && quickViewKind(item.name, item.kind, DriveRepository.mimeOf(item)) != null -> onQuickView(item)
                                    else -> vm.download(item) { f -> onOpenFile(f.uri, f.mimeType) }
                                }
                            },
                            onDownload = { vm.download(item) { f -> onOpenFile(f.uri, f.mimeType) } },
                            onShare = { vm.shareLink(item, "Link made: good for 7 days.") { url -> hearth.android.core.ui.shareText(context, url, subject = item.name, title = "Share a link to ${item.name}") } },
                            onCopyLink = { vm.shareLink(item, "Link copied: good for 7 days.") { url -> clipboard.setText(AnnotatedString(url)) } },
                            onRename = { renaming = item },
                            onTrash = { trashing = item })
                    }
                    if (state.truncated) item { Text("The listing was cut at 20,000 entries.", modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
    }

    if (newFolder) TextPromptDialog("New folder", "Name", confirmLabel = "Create", onConfirm = { newFolder = false; vm.mkdir(it) }, onDismiss = { newFolder = false })
    renaming?.let { item -> TextPromptDialog("Rename", "New name", initial = item.name, confirmLabel = "Rename", onConfirm = { renaming = null; vm.rename(item, it) }, onDismiss = { renaming = null }) }
    trashing?.let { item -> ConfirmDialog("Move to the trash?", "${item.name} goes to the drive's trash, where it can be restored from the drive page.", "Trash", onConfirm = { trashing = null; vm.trash(item) }, onDismiss = { trashing = null }, destructive = true) }
}

@Composable
fun Crumbs(crumbs: List<Crumb>, onJump: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        crumbs.forEachIndexed { i, c ->
            val last = i == crumbs.lastIndex
            Text(c.name, style = MaterialTheme.typography.bodyMedium, fontWeight = if (last) FontWeight.SemiBold else null,
                color = if (last) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.clickable(enabled = !last) { onJump(i) }.padding(horizontal = 4.dp, vertical = 4.dp))
            if (!last) Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
fun DriveRow(item: DriveItem, busy: Boolean, onClick: () -> Unit, onDownload: () -> Unit, onShare: () -> Unit, onRename: () -> Unit, onTrash: () -> Unit, onCopyLink: (() -> Unit)? = null) {
    var menu by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable(enabled = !busy, onClick = onClick)) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(iconFor(item), contentDescription = null, tint = if (item.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(26.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(item.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(listOfNotNull(if (item.isDir) null else formatBytes(item.size).takeIf { it.isNotEmpty() }, formatStamp(item.modified).takeIf { it.isNotEmpty() }).joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp).padding(end = 12.dp), strokeWidth = 2.dp)
            else Box {
                IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (!item.isDir) DropdownMenuItem(text = { Text("Download") }, leadingIcon = { Icon(Icons.Default.Download, null) }, onClick = { menu = false; onDownload() })
                    DropdownMenuItem(text = { Text("Share link") }, leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = { menu = false; onShare() })
                    if (onCopyLink != null) DropdownMenuItem(text = { Text("Copy share link") }, leadingIcon = { Icon(Icons.Default.Link, null) }, onClick = { menu = false; onCopyLink() })
                    DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, onClick = { menu = false; onRename() })
                    DropdownMenuItem(text = { Text("Move to trash") }, leadingIcon = { Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error) }, onClick = { menu = false; onTrash() })
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

/** The folder picker of the share sheet: folders only, Up, "Put it here". */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveFolderPicker(repo: DriveRepository, downloader: Downloader, title: String, onPick: (folderId: Long?, name: String) -> Unit, onCancel: () -> Unit) {
    val vm: DriveViewModel = viewModel(factory = viewModelFactory { initializer { DriveViewModel(repo, downloader) } })
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.crumbs.size > 1) { vm.up() }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { if (!vm.up()) onCancel() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        },
        bottomBar = {
            Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = androidx.compose.foundation.layout.Arrangement.End) {
                androidx.compose.material3.TextButton(onClick = onCancel) { Text("Cancel") }
                Spacer(Modifier.width(8.dp))
                androidx.compose.material3.Button(onClick = { onPick(state.folderId, state.folderName) }) { Text("Put it in ${state.folderName}") }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Crumbs(state.crumbs, onJump = { vm.jumpTo(it) })
            state.error?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            val folders = state.items.filter { it.isDir }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox()
                folders.isEmpty() -> EmptyState("No folders here", detail = "Put it in ${state.folderName}, or go up.", icon = Icons.Default.Folder)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(folders, key = { it.id }) { f ->
                        Row(Modifier.fillMaxWidth().clickable { vm.open(f) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(14.dp)); Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}


/** A picker of one file of the drive (a mail attachment from the drive): folders open, a file is picked. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveFilePicker(repo: DriveRepository, downloader: Downloader, title: String, onPick: (DriveItem) -> Unit, onCancel: () -> Unit) {
    val vm: DriveViewModel = viewModel(key = "drive-file-picker", factory = viewModelFactory { initializer { DriveViewModel(repo, downloader) } })
    val state by vm.state.collectAsStateWithLifecycle()
    BackHandler(enabled = state.crumbs.size > 1) { vm.up() }
    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { IconButton(onClick = { if (!vm.up()) onCancel() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } })
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Crumbs(state.crumbs, onJump = { vm.jumpTo(it) })
            state.error?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox()
                state.items.isEmpty() -> EmptyState("Nothing here", icon = Icons.Default.Folder)
                else -> LazyColumn(Modifier.fillMaxSize()) {
                    items(state.items, key = { it.id }) { item ->
                        Row(Modifier.fillMaxWidth().clickable { if (item.isDir) vm.open(item) else onPick(item) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(iconFor(item), null, tint = if (item.isDir) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (!item.isDir) Text(formatBytes(item.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
    }
}
