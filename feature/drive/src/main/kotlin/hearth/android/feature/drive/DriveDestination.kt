package hearth.android.feature.drive

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import hearth.android.core.api.DriveItem
import hearth.android.core.api.userMessage
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.TextPromptDialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Where the folder picker of Move to / Copy to reads its folders: the drive in the app, a fake in tests. */
interface FolderSource {
    suspend fun folders(folderId: Long?): List<DriveItem>
    /** Makes [name] in [parentId]; answers the new folder's id (null when the suite said none). */
    suspend fun mkdir(parentId: Long?, name: String): Long?
}

fun DriveRepository.asFolderSource(): FolderSource = object : FolderSource {
    override suspend fun folders(folderId: Long?): List<DriveItem> = list(folderId).items.filter { it.isDir }
    override suspend fun mkdir(parentId: Long?, name: String): Long? = this@asFolderSource.mkdir(parentId, name).id
}

/** The picker's walk through the folders (0.10.0): crumbs from the top, the folders of the last, a new folder made and opened. */
class FolderBrowser(private val source: FolderSource, private val scope: CoroutineScope, start: List<Crumb> = listOf(Crumb(null, "Drive"))) {
    var crumbs by mutableStateOf(start.ifEmpty { listOf(Crumb(null, "Drive")) }); private set
    var folders by mutableStateOf<List<DriveItem>>(emptyList()); private set
    var loading by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    val here: Crumb get() = crumbs.last()

    fun load() {
        val id = here.id
        loading = true; error = null
        scope.launch {
            runCatching { source.folders(id) }
                .onSuccess { f -> if (here.id == id) folders = f.sortedBy { it.name.lowercase() } }
                .onFailure { e -> error = e.userMessage() }
            loading = false
        }
    }

    fun open(folder: Crumb) { crumbs = crumbs + folder; folders = emptyList(); load() }
    fun up(): Boolean { if (crumbs.size <= 1) return false; crumbs = crumbs.dropLast(1); folders = emptyList(); load(); return true }
    fun jumpTo(i: Int) { if (i !in crumbs.indices || i == crumbs.lastIndex) return; crumbs = crumbs.take(i + 1); folders = emptyList(); load() }

    fun mkdir(name: String) {
        val parent = here.id
        scope.launch {
            runCatching { source.mkdir(parent, name) }
                .onSuccess { id -> if (id != null) open(Crumb(id, name)) else load() }
                .onFailure { e -> error = e.userMessage() }
        }
    }
}

/**
 * Move to... / Copy to... (0.10.0): a full-screen picker of a folder -- the crumbs, the folders (a folder being moved
 * is not offered: nothing goes into itself), New folder, and "Move here" / "Copy here".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DriveDestinationDialog(source: FolderSource, title: String, confirmLabel: String, start: List<Crumb>, excluded: Set<Long>, onPick: (Crumb) -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val b = remember { FolderBrowser(source, scope, start) }
    var newFolder by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { b.load() }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        BackHandler { if (!b.up()) onDismiss() }
        Scaffold(
            modifier = Modifier.fillMaxSize().testTag("dest-picker"),
            topBar = {
                TopAppBar(title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    navigationIcon = {
                        if (b.crumbs.size > 1) IconButton(onClick = { b.up() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Up") }
                        else IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Cancel") }
                    })
            },
            bottomBar = {
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { newFolder = true }, modifier = Modifier.testTag("dest-new-folder")) { Icon(Icons.Default.CreateNewFolder, null); Spacer(Modifier.width(6.dp)); Text("New folder") }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) { Text("Cancel") }
                    Spacer(Modifier.width(6.dp))
                    Button(onClick = { onPick(b.here) }, modifier = Modifier.testTag("dest-here")) { Text(confirmLabel) }
                }
            },
        ) { padding ->
            Column(Modifier.padding(padding).fillMaxSize()) {
                Crumbs(b.crumbs, onJump = { b.jumpTo(it) })
                b.error?.let { ErrorBanner(it, onRetry = { b.load() }) }
                val shown = b.folders.filter { it.id !in excluded }
                when {
                    b.loading && shown.isEmpty() -> LoadingBox(label = "Listing ${b.here.name}")
                    shown.isEmpty() -> EmptyState("No folders in ${b.here.name}", detail = "$confirmLabel puts it in ${b.here.name}; New folder makes one here.", icon = Icons.Default.Folder)
                    else -> LazyColumn(Modifier.fillMaxSize().testTag("dest-folders")) {
                        items(shown, key = { it.id }) { f ->
                            Row(Modifier.fillMaxWidth().clickable { b.open(Crumb(f.id, f.name)) }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary); Spacer(Modifier.width(14.dp)); Text(f.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                }
            }
        }
    }
    if (newFolder) TextPromptDialog("New folder in ${b.here.name}", "Name", confirmLabel = "Create", onConfirm = { newFolder = false; if (it.isNotBlank()) b.mkdir(it.trim()) }, onDismiss = { newFolder = false })
}
