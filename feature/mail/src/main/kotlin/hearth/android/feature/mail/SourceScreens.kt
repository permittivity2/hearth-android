package hearth.android.feature.mail

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.AttachFile
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.MailMessage
import hearth.android.core.api.MailPart
import hearth.android.core.api.userMessage
import hearth.android.core.ui.ErrorBanner

/**
 * A monospace text with a search box (0.14.0): every match marked, the current one stronger, "n of m" with up/down,
 * the list scrolled to the current match's line. Lines are rows of a lazy list, so a long source scrolls smoothly.
 */
@Composable
fun MonoTextViewer(text: String, modifier: Modifier = Modifier, tag: String = "mono-text") {
    var query by remember { mutableStateOf("") }
    var current by remember(text) { mutableIntStateOf(0) }
    val lines = remember(text) { text.split('\n') }
    val starts = remember(lines) { IntArray(lines.size).also { var o = 0; lines.forEachIndexed { i, l -> it[i] = o; o += l.length + 1 } } }
    val found = remember(text, query) { WholeMessage.matches(text, query) }
    val listState = rememberLazyListState()
    val mark = MaterialTheme.colorScheme.tertiaryContainer
    val strong = MaterialTheme.colorScheme.primary
    val onStrong = MaterialTheme.colorScheme.onPrimary
    fun lineOf(offset: Int): Int { var lo = 0; var hi = starts.size - 1; while (lo < hi) { val mid = (lo + hi + 1) / 2; if (starts[mid] <= offset) lo = mid else hi = mid - 1 }; return lo }
    LaunchedEffect(found, current) { found.getOrNull(current)?.let { listState.scrollToItem((lineOf(it.first) - 2).coerceAtLeast(0)) } }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(query, { query = it; current = 0 }, singleLine = true, placeholder = { Text("Find in text") }, modifier = Modifier.weight(1f).testTag("$tag-find"))
            Text(if (query.isBlank()) "" else if (found.isEmpty()) "0" else "${current + 1} of ${found.size}", style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 6.dp).testTag("$tag-count"))
            IconButton(onClick = { if (found.isNotEmpty()) current = (current - 1 + found.size) % found.size }, enabled = found.isNotEmpty()) { Icon(Icons.Default.KeyboardArrowUp, "Previous match") }
            IconButton(onClick = { if (found.isNotEmpty()) current = (current + 1) % found.size }, enabled = found.isNotEmpty(), modifier = Modifier.testTag("$tag-next")) { Icon(Icons.Default.KeyboardArrowDown, "Next match") }
        }
        val h = rememberScrollState()
        SelectionContainer(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize().horizontalScroll(h).padding(horizontal = 8.dp).testTag(tag)) {
                itemsIndexed(lines) { i, line ->
                    val from = starts[i]; val to = from + line.length
                    val here = found.filter { it.first < to && it.last >= from }
                    val shown: AnnotatedString = if (here.isEmpty()) AnnotatedString(line) else buildAnnotatedString {
                        var at = 0
                        for (r in here) {
                            val a = (r.first - from).coerceIn(0, line.length); val b = (r.last + 1 - from).coerceIn(0, line.length)
                            if (a > at) append(line.substring(at, a))
                            val isCurrent = found.getOrNull(current) == r
                            withStyle(if (isCurrent) SpanStyle(background = strong, color = onStrong) else SpanStyle(background = mark)) { append(line.substring(a, b)) }
                            at = b
                        }
                        if (at < line.length) append(line.substring(at))
                    }
                    Text(shown, style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), softWrap = false)
                }
            }
        }
    }
}

/**
 * Headers (0.14.0): the message's header section as received (mail-read's `headers`, else mail-headers), monospace,
 * with Copy and Find; "Decoded" shows `headers_list` (unfolded, encoded words decoded). An older suite: the fields the
 * app has and a sentence saying the full block is not given.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HeadersDialog(m: MailMessage, repo: MailRepository?, onDismiss: () -> Unit) {
    var raw by remember(m.uid, m.mailbox) { mutableStateOf(WholeMessage.rawHeaders(m)) }
    var decoded by remember(m.uid, m.mailbox) { mutableStateOf(WholeMessage.decodedHeaders(m.headersList)) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showDecoded by remember { mutableStateOf(false) }
    LaunchedEffect(m.uid, m.mailbox) {
        if (raw == null && repo?.hasHeaders == true) {
            loading = true
            runCatching { repo.headers(m.mailbox, m.uid) }
                .onSuccess { a -> raw = a.headers?.takeIf { it.isNotBlank() }; if (decoded == null) decoded = WholeMessage.decodedHeaders(a.headersList) }
                .onFailure { e -> error = e.userMessage() }
            loading = false
        }
    }
    val clipboard = LocalClipboardManager.current
    val fallback = remember(m) { MailHeaders.lines(m).joinToString("\n") { (k, v) -> "$k: $v" } }
    val shown = (if (showDecoded) decoded else raw) ?: raw ?: decoded
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Scaffold(topBar = {
            TopAppBar(title = { Text("Headers") }, navigationIcon = { IconButton(onClick = onDismiss, modifier = Modifier.testTag("headers-close")) { Icon(Icons.Default.Close, "Close") } },
                actions = { IconButton(onClick = { clipboard.setText(AnnotatedString(shown ?: fallback)) }, modifier = Modifier.testTag("headers-copy")) { Icon(Icons.Default.ContentCopy, "Copy") } })
        }) { pad ->
            Column(Modifier.padding(pad).fillMaxSize().testTag("headers-box")) {
                error?.let { ErrorBanner(it) }
                if (raw != null && decoded != null) SingleChoiceSegmentedButtonRow(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                    SegmentedButton(selected = !showDecoded, onClick = { showDecoded = false }, shape = SegmentedButtonDefaults.itemShape(0, 2), modifier = Modifier.testTag("headers-as-received")) { Text("As received") }
                    SegmentedButton(selected = showDecoded, onClick = { showDecoded = true }, shape = SegmentedButtonDefaults.itemShape(1, 2), modifier = Modifier.testTag("headers-decoded")) { Text("Decoded") }
                }
                when {
                    loading -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(8.dp))
                    shown != null -> MonoTextViewer(shown, Modifier.weight(1f), tag = "headers-text")
                    else -> {
                        MonoTextViewer(fallback, Modifier.weight(1f), tag = "headers-text")
                        Text("These are the header lines your suite gives the app. The full header block (Received, DKIM, ...) needs hearthd 0.126.0.",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(12.dp).testTag("headers-fallback-note"))
                    }
                }
            }
        }
    }
}

/**
 * View source (0.14.0): the message as stored (or an attached message / a text part), monospace with Find; the first
 * 64 KB at once and "Show all"; Share and Save .eml (the system's create-document) from the toolbar.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourceScreen(repo: MailRepository, mailbox: String, uid: Long, partId: String?, name: String, type: String?, onBack: () -> Unit) {
    val ctx = LocalContext.current
    val vm: SourceViewModel = viewModel(key = "source/$mailbox/$uid/${partId ?: ""}", factory = viewModelFactory { initializer { SourceViewModel(repo, mailbox, uid, partId, ctx.cacheDir, name, type) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val mime = if (state.type.startsWith("text/")) state.type.substringBefore(';') else if (partId == null || state.type.startsWith("message/")) "message/rfc822" else state.type
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(mime)) { uri ->
        if (uri != null) vm.saveTo { ctx.contentResolver.openOutputStream(uri) }
    }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.clearNotice() } }
    var asSource by remember { mutableStateOf(false) }
    var pendingInner by remember { mutableStateOf<InnerPart?>(null) }
    val innerSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val p = pendingInner; pendingInner = null
        if (uri != null && p != null) vm.saveInner(p) { ctx.contentResolver.openOutputStream(uri) }
    }
    val openFile: (java.io.File, String) -> Unit = { f, t ->
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_VIEW).setDataAndType(uri, t).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Open ${f.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    val share = {
        state.file?.let { f ->
            runCatching {
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri).putExtra(Intent.EXTRA_SUBJECT, f.name).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                ctx.startActivity(Intent.createChooser(send, "Share ${f.name}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Column { Text(if (partId == null) "Source" else if (state.summary.isNotEmpty() || type?.startsWith("message/") == true) "Attached message" else "Part $partId", maxLines = 1)
                    Text(state.name, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    IconButton(onClick = { share() }, enabled = state.file != null, modifier = Modifier.testTag("source-share")) { Icon(Icons.Default.Share, "Share") }
                    IconButton(onClick = { saver.launch(state.name) }, enabled = state.file != null, modifier = Modifier.testTag("source-save")) { Icon(Icons.Default.Save, if (mime == "message/rfc822") "Save .eml" else "Save") }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            if (state.loading) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Text("Fetching" + (if (state.done > 0) " ${WholeMessage.bytes(state.done)}" + (if (state.total > 0) " of ${WholeMessage.bytes(state.total)}" else "") else ""), style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    if (state.total > 0) LinearProgressIndicator(progress = { (state.done.toFloat() / state.total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            } else if (state.file != null) {
                if (state.summary.isNotEmpty()) Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp).testTag("attached-summary")) {
                    state.summary.forEach { (k, v) -> Row { Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(64.dp)); Text(v, style = MaterialTheme.typography.bodySmall) } }
                }
                // an attached message read by the app: its text and its own parts (Message), or the bytes as they are (Source)
                if (state.innerText != null || state.innerParts.isNotEmpty()) SingleChoiceSegmentedButtonRow(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                    SegmentedButton(selected = !asSource, onClick = { asSource = false }, shape = SegmentedButtonDefaults.itemShape(0, 2), modifier = Modifier.testTag("attached-as-message")) { Text("Message") }
                    SegmentedButton(selected = asSource, onClick = { asSource = true }, shape = SegmentedButtonDefaults.itemShape(1, 2), modifier = Modifier.testTag("attached-as-source")) { Text("Source") }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(listOfNotNull(WholeMessage.bytes(state.file?.length()),
                        when (state.verified) { true -> "SHA-256 matches the suite's"; false -> "SHA-256 differs"; null -> null }).joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f).testTag("source-meta"))
                    if (state.more && !state.showingAll) TextButton(onClick = { vm.showAll() }, modifier = Modifier.testTag("source-show-all")) { Text("Show all") }
                }
                if (state.more && !state.showingAll) Text("The first ${SourceViewModel.PREVIEW / 1024} KB are shown.", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp).testTag("source-partial"))
                HorizontalDivider()
                if (!asSource && (state.innerText != null || state.innerParts.isNotEmpty())) {
                    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        state.innerParts.forEach { p ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("inner-part-${p.path}"), verticalAlignment = Alignment.CenterVertically) {
                                Icon(if (p.type.startsWith("image/")) Icons.Default.Image else Icons.Default.AttachFile, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.width(8.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(p.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(listOfNotNull(p.type, WholeMessage.bytes(p.size)).joinToString(" · "), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { pendingInner = p; innerSaver.launch(p.name) }, modifier = Modifier.testTag("inner-save-${p.path}")) { Icon(Icons.Default.Save, "Save ${p.name}", tint = MaterialTheme.colorScheme.primary) }
                                IconButton(onClick = { vm.innerFile(p) { f -> openFile(f, p.type) } }, modifier = Modifier.testTag("inner-open-${p.path}")) { Icon(Icons.AutoMirrored.Filled.OpenInNew, "Open ${p.name}", tint = MaterialTheme.colorScheme.primary) }
                            }
                        }
                        if (state.innerParts.isNotEmpty()) HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        SelectionContainer { Text(state.innerText ?: "(no text)", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("attached-text")) }
                    }
                } else MonoTextViewer(state.text, Modifier.weight(1f), tag = "source-text")
            }
        }
    }
}

/** All parts (0.14.0): every MIME part of the message under Details, indented by depth; containers are not tappable. */
@Composable
fun PartsList(parts: List<MailPart>, busy: Set<String>, onPart: (MailPart) -> Unit) {
    val rows = remember(parts) { WholeMessage.rows(parts) }
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).testTag("parts-list")) {
        Text("All parts (${rows.count { !it.part.isContainer }})", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        rows.forEach { r ->
            val tappable = WholeMessage.actionFor(r.part) != WholeMessage.PartAction.NONE
            Row(Modifier.fillMaxWidth().clickable(enabled = tappable && r.part.id !in busy) { onPart(r.part) }.padding(start = (r.depth * 16).dp, top = 6.dp, bottom = 6.dp).testTag("part-${r.part.id}"),
                verticalAlignment = Alignment.CenterVertically) {
                Icon(when {
                    r.part.isContainer -> Icons.Default.Folder
                    r.part.isMessage -> Icons.Default.Email
                    r.part.isImage -> Icons.Default.Image
                    r.part.mime.startsWith("text/") -> Icons.AutoMirrored.Filled.Notes
                    else -> Icons.Default.AttachFile
                }, null, Modifier.size(18.dp), tint = if (tappable) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(r.detail, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (r.part.id in busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
            }
        }
    }
}

/** What can be done with one part: View (an image, a text, an attached message), Open with, Save to Downloads, Save .eml. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PartSheet(part: MailPart, onView: (() -> Unit)?, onOpen: () -> Unit, onSave: () -> Unit, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 24.dp).testTag("part-sheet")) {
            Text(WholeMessage.partFileName(part), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull("part ${part.id}", part.mime, WholeMessage.bytes(part.size).takeIf { it.isNotEmpty() }).joinToString(" · "),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            onView?.let { v -> SheetRow(if (part.isMessage) "Open the message" else if (part.isImage) "View" else "Show the text", Icons.AutoMirrored.Filled.Notes, "part-view", v) }
            SheetRow("Open with", Icons.AutoMirrored.Filled.OpenInNew, "part-open", onOpen)
            SheetRow(if (part.isMessage) "Save .eml to Downloads" else "Save to Downloads", Icons.Default.Download, "part-save", onSave)
        }
    }
}

@Composable
private fun SheetRow(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, tag: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 12.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Start) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
