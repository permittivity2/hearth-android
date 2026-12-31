package hearth.android.feature.contacts

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.util.LruCache
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.compose.foundation.Image
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.PhoneAndroid
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Message
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cake
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Label
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Notes
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.ui.CacheAgeLine
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.SectionLabel
import kotlinx.coroutines.launch

// ---- the list ------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsListScreen(
    repo: ContactsRepository,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onTrash: () -> Unit,
    invites: (@Composable () -> Unit)? = null,
    /** 0.16.0: the upload preview; true = the contacts an earlier version kept on this phone only. */
    onPhoneImport: (legacy: Boolean) -> Unit = {},
) {
    val vm: ContactsListViewModel = viewModel(factory = viewModelFactory { initializer { ContactsListViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.noticeShown() } }
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) readText(context, uri)?.let { (name, text) -> vm.imported(text, name) }
    }
    var confirmRemovePhone by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Contacts") }, actions = {
                invites?.invoke()
                IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") }
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Default.MoreVert, "More") }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Import a vCard or CSV file") }, onClick = { menu = false; importer.launch(arrayOf("text/vcard", "text/x-vcard", "text/directory", "text/csv", "text/comma-separated-values", "application/octet-stream", "*/*")) })
                        DropdownMenuItem(text = { Text(if (state.everUploaded) "Update Hearth from my phone's contacts" else "Import my phone's contacts into Hearth") },
                            onClick = { menu = false; onPhoneImport(false) }, modifier = Modifier.testTag("menu-phone-import"))
                        if (state.phone.isNotEmpty()) DropdownMenuItem(text = { Text("Upload the contacts only on this phone") }, onClick = { menu = false; onPhoneImport(true) })
                        if (state.phone.isNotEmpty()) DropdownMenuItem(text = { Text("Remove the contacts only on this phone") }, onClick = { menu = false; confirmRemovePhone = true })
                        DropdownMenuItem(text = { Text("Trash") }, onClick = { menu = false; onTrash() })
                    }
                }
            })
        },
        floatingActionButton = { FloatingActionButton(onClick = onNew) { Icon(Icons.Default.Add, "New contact") } },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(value = state.query, onValueChange = { vm.search(it) }, placeholder = { Text("Search contacts") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).testTag("contacts-search"),
                trailingIcon = { if (state.query.isNotEmpty()) IconButton(onClick = { vm.search("") }) { Icon(Icons.Default.Close, "Clear") } })
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !state.favoritesOnly && state.label == null, onClick = { vm.filterLabel(null) }, label = { Text("All") })
                FilterChip(selected = state.favoritesOnly, onClick = { vm.favorites(!state.favoritesOnly) }, label = { Text("Favorites") }, leadingIcon = { Icon(Icons.Default.Star, null, Modifier.size(16.dp)) })
                state.labels.forEach { l -> FilterChip(selected = state.label == l.name, onClick = { vm.filterLabel(if (state.label == l.name) null else l.name) }, label = { Text("${l.name} ${l.count}") }) }
            }
            CacheAgeLine(fetchedAt = state.fetchedAt, refreshing = state.refreshing, failed = state.error?.takeIf { state.all.isNotEmpty() })
            PendingBanner(state.pending, onRetry = { op, force -> vm.retry(op, force) }, onDiscard = { vm.discard(it) })
            // 0.16.0: the one-time offer for what an earlier version kept on this phone only
            if (state.phone.isNotEmpty() && !state.legacyDismissed) Surface(color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("legacy-offer")) {
                Column(Modifier.padding(12.dp)) {
                    Text(legacyOffer(state.phone.size), color = MaterialTheme.colorScheme.onTertiaryContainer)
                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                        TextButton(onClick = { vm.dismissLegacyOffer() }) { Text("Not now") }
                        TextButton(onClick = { onPhoneImport(true) }, modifier = Modifier.testTag("legacy-upload")) { Text("Upload") }
                    }
                }
            }
            state.error?.takeIf { state.all.isEmpty() }?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            val shown = state.shown
            when {
                state.loading && state.all.isEmpty() -> LoadingBox(label = "Loading contacts")
                shown.isEmpty() -> EmptyState(if (state.narrowed) "No contact matches" else "No contacts yet", detail = if (state.narrowed) null else "Add one with the + button, or import a .vcf file from the menu.", icon = Icons.Default.Contacts)
                else -> ContactList(repo, shown, showFavorites = !state.narrowed, onOpen = onOpen, onStar = { c -> vm.star(c, !c.starred) })
            }
        }
    }
    if (confirmRemovePhone) ConfirmDialog("Remove the contacts only on this phone?", "The ${state.phone.size} contacts an earlier version kept only on this phone go from Hearth's list without being uploaded. The phone's own address book is not touched.", "Remove",
        onConfirm = { confirmRemovePhone = false; vm.removePhoneImports() }, onDismiss = { confirmRemovePhone = false }, destructive = true)
}

@Composable
private fun ContactList(repo: ContactsRepository, shown: List<Contact>, showFavorites: Boolean, onOpen: (String) -> Unit, onStar: (Contact) -> Unit) {
    val sections = remember(shown, showFavorites) { ContactFilter.sections(shown, showFavorites) }
    val bar = remember(sections) { ContactFilter.bar(sections.letters.containsKey('★')) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    hearth.android.core.ui.OnTabReselect("contacts") { listState.animateScrollToItem(0) }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 24.dp).testTag("contacts-list")) {
            items(sections.rows, key = { r -> when (r) { is ContactFilter.Row.Header -> "h:${r.title}"; is ContactFilter.Row.Card -> "c:${r.section}:${r.contact.uid}" } }) { r ->
                when (r) {
                    is ContactFilter.Row.Header -> Text(r.title, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold,
                        modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).padding(horizontal = 16.dp, vertical = 6.dp))
                    is ContactFilter.Row.Card -> ContactRowView(repo, r.contact, onClick = { onOpen(r.contact.uid) }, onStar = { onStar(r.contact) })
                }
            }
        }
        // the A-Z bar: a tap or a slide along it jumps to the letter
        var barHeight by remember { mutableIntStateOf(1) }
        fun jump(y: Float) {
            val i = ((y / barHeight) * bar.size).toInt().coerceIn(0, bar.size - 1)
            ContactFilter.jumpIndex(sections, bar[i], bar)?.let { idx -> scope.launch { listState.scrollToItem(idx) } }
        }
        Column(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(bottom = 80.dp).width(24.dp).testTag("alphabet-bar")
                .onSizeChanged { barHeight = it.height.coerceAtLeast(1) }
                .pointerInput(bar, sections) { detectTapGestures { o -> jump(o.y) } }
                .pointerInput(bar, sections) { detectVerticalDragGestures { change, _ -> jump(change.position.y) } },
            verticalArrangement = Arrangement.SpaceEvenly, horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            bar.forEach { l -> Text(l.toString(), fontSize = 11.sp, color = if (sections.letters.containsKey(l)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) }
        }
    }
}

@Composable
private fun ContactRowView(repo: ContactsRepository, c: Contact, onClick: () -> Unit, onStar: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        val photo by produceState<ByteArray?>(null, c.uid, c.etag, c.photoStored) { value = repo.cachedPhoto(c) ?: if (c.photoStored) runCatching { repo.photo(c) }.getOrNull() else null }
        Avatar(c, 40, photo)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(c.shownName, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val second = listOfNotNull(c.org?.takeIf { it.isNotBlank() }, c.firstTel, c.firstEmail).firstOrNull()
            if (second != null) Text(second, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (c.isLocal) Text("waiting", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (c.isPhoneOnly) { PhoneOnlyChip(); Spacer(Modifier.width(12.dp)); return@Row }
        IconButton(onClick = onStar) { Icon(if (c.starred) Icons.Default.Star else Icons.Default.StarBorder, if (c.starred) "Favorite" else "Not a favorite", tint = if (c.starred) Color(0xFFF2B01E) else MaterialTheme.colorScheme.outline) }
    }
}

private val AVATAR_COLORS = listOf(0xFF2F6DB5, 0xFF2E8B57, 0xFFC0392B, 0xFF8E44AD, 0xFFD35400, 0xFF16A085, 0xFF7F8C8D, 0xFFB7950B)

/** "On this phone only": a phone import, never sent to the suite. */
@Composable
fun PhoneOnlyChip() {
    Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.tertiaryContainer, modifier = Modifier.testTag("phone-only")) {
        Row(Modifier.padding(horizontal = 6.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.PhoneAndroid, null, Modifier.size(12.dp), tint = MaterialTheme.colorScheme.onTertiaryContainer)
            Spacer(Modifier.width(3.dp))
            Text(PHONE_ONLY_LABEL, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onTertiaryContainer)
        }
    }
}

/** Decoded photos by card and etag, so a scrolled list does not decode them again. */
private val decoded = object : LruCache<String, ImageBitmap>(150) {}

private fun decode(key: String, bytes: ByteArray): ImageBitmap? = decoded.get(key)
    ?: runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }.getOrNull()?.also { decoded.put(key, it) }

@Composable
fun Avatar(c: Contact, sizeDp: Int, photo: ByteArray? = null) {
    val image = remember(c.uid, c.etag, photo) { photo?.takeIf { it.isNotEmpty() }?.let { decode("${c.uid}@${c.etag}@${it.size}", it) } }
    if (image != null) {
        Image(image, contentDescription = "Photo of ${c.shownName}", contentScale = ContentScale.Crop, modifier = Modifier.size(sizeDp.dp).clip(CircleShape).testTag("contact-photo"))
        return
    }
    val color = Color(AVATAR_COLORS[(c.shownName.hashCode() and 0x7fffffff) % AVATAR_COLORS.size])
    Box(Modifier.size(sizeDp.dp).clip(CircleShape).background(color), contentAlignment = Alignment.Center) {
        Text(ContactFilter.initials(c), color = Color.White, fontSize = (sizeDp * 0.4).sp, fontWeight = FontWeight.Medium)
    }
}

/** The changes waiting for the suite: a count while they wait, each refusal with its sentence and what to do. */
@Composable
fun PendingBanner(pending: List<PendingOp>, onRetry: (PendingOp, Boolean) -> Unit, onDiscard: (PendingOp) -> Unit) {
    if (pending.isEmpty()) return
    val failed = pending.filter { it.failed }
    val waiting = pending.size - failed.size
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 16.dp, vertical = 6.dp).testTag("pending-banner")) {
        if (waiting > 0) Text(if (waiting == 1) "1 change waiting to be sent" else "$waiting changes waiting to be sent", style = MaterialTheme.typography.labelMedium)
        failed.forEach { op ->
            Text("Not saved (${opWords(op.kind)}): ${op.error ?: "refused"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Row {
                if (op.conflict) TextButton(onClick = { onRetry(op, true) }) { Text("Keep mine") } else TextButton(onClick = { onRetry(op, false) }) { Text("Retry") }
                TextButton(onClick = { onDiscard(op) }) { Text("Discard") }
            }
        }
    }
}

private fun opWords(kind: String) = when (kind) { PendingOp.CREATE -> "new contact"; PendingOp.UPDATE -> "edit"; PendingOp.DELETE -> "delete"; PendingOp.STAR, PendingOp.UNSTAR -> "favorite"; else -> kind }

/** A picked file's name and text (10 MB at most), or null. */
private fun readText(context: Context, uri: Uri): Pair<String?, String>? = runCatching {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readNBytesCompat(10 * 1024 * 1024) } ?: return null
    name to String(bytes, Charsets.UTF_8)
}.getOrNull()

private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
    val out = java.io.ByteArrayOutputStream()
    val buf = ByteArray(64 * 1024)
    while (out.size() < max) { val n = read(buf); if (n < 0) break; out.write(buf, 0, minOf(n, max - out.size())) }
    return out.toByteArray()
}

// ---- one contact ---------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactScreen(repo: ContactsRepository, uid: String, onBack: () -> Unit, onEdit: (String) -> Unit, onMail: (String) -> Unit) {
    val vm: ContactViewModel = viewModel(key = "contact/$uid", factory = viewModelFactory { initializer { ContactViewModel(repo, uid) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRemovePhoto by remember { mutableStateOf(false) }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.deleted) { if (state.deleted) onBack() }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.noticeShown() } }
    // the system's photo picker (no permission needed); the picked image is made to fit the suite's 2 MB here
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { vm.setPhoto(withContext(Dispatchers.Default) { PhotoBytes.forUpload(context, uri) }) }
    }
    Scaffold(snackbarHost = { SnackbarHost(snackbar) }, topBar = {
        TopAppBar(title = { Text(state.contact?.shownName ?: "Contact", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                state.contact?.takeIf { !it.isPhoneOnly }?.let { c ->
                    IconButton(onClick = { vm.star(!c.starred) }) { Icon(if (c.starred) Icons.Default.Star else Icons.Default.StarBorder, if (c.starred) "Take out of favorites" else "Make a favorite", tint = if (c.starred) Color(0xFFF2B01E) else MaterialTheme.colorScheme.onSurface) }
                    IconButton(onClick = { onEdit(c.uid) }) { Icon(Icons.Default.Edit, "Edit") }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
                }
            })
    }) { padding ->
        val c = state.contact
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            PendingBanner(state.pending, onRetry = { _, _ -> }, onDiscard = { })
            when {
                c == null && state.loading -> LoadingBox()
                c == null -> EmptyState("Contact not found")
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).widthIn(max = 720.dp).testTag("contact-detail")) {
                    Column(Modifier.fillMaxWidth().padding(top = 20.dp, bottom = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Avatar(c, 112, state.photo)
                        val abilities = repo.abilities
                        if (!c.isPhoneOnly && !c.isLocal && (abilities.setPhoto || abilities.removePhoto)) Row(verticalAlignment = Alignment.CenterVertically) {
                            if (state.photoBusy) CircularProgressIndicator(Modifier.padding(6.dp).size(16.dp), strokeWidth = 2.dp)
                            if (abilities.setPhoto) TextButton(enabled = !state.photoBusy, onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                                Text(if (state.photo != null || c.photoStored) "Change photo" else "Add photo")
                            }
                            if (abilities.removePhoto && (state.photo != null || c.photoStored)) TextButton(enabled = !state.photoBusy, onClick = { confirmRemovePhoto = true }) { Text("Remove photo") }
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(c.shownName, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
                        listOfNotNull(c.nickname?.takeIf { it.isNotBlank() }?.let { "“$it”" }, listOfNotNull(c.title?.takeIf { it.isNotBlank() }, c.org?.takeIf { it.isNotBlank() }).joinToString(", ").takeIf { it.isNotBlank() })
                            .forEach { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                        if (state.loading) CircularProgressIndicator(Modifier.padding(top = 6.dp).size(16.dp), strokeWidth = 2.dp)
                        if (c.isPhoneOnly) {
                            Spacer(Modifier.height(8.dp))
                            PhoneOnlyChip()
                            Text(PHONE_ONLY_DETAIL, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                        }
                    }
                    // quick actions
                    val firstTel = c.firstTel
                    val firstMail = c.firstEmail
                    val firstAddr = c.addresses.firstOrNull()?.lines()?.takeIf { it.isNotBlank() }
                    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                        QuickAction(Icons.Default.Call, "Call", firstTel != null) { firstTel?.let { dial(context, it) } }
                        QuickAction(Icons.AutoMirrored.Filled.Message, "Text", firstTel != null) { firstTel?.let { sms(context, it) } }
                        QuickAction(Icons.Default.Email, "Mail", firstMail != null) { firstMail?.let(onMail) }
                        QuickAction(Icons.Default.Map, "Map", firstAddr != null) { firstAddr?.let { map(context, it) } }
                    }
                    HorizontalDivider()
                    c.tels.forEach { t -> DetailRow(Icons.Default.Phone, t.value, ContactKinds.word(ContactKinds.TEL, t.type), onClick = { dial(context, t.value) }, trailing = { IconButton(onClick = { sms(context, t.value) }) { Icon(Icons.AutoMirrored.Filled.Message, "Text ${t.value}") } }) }
                    if (c.tels.isEmpty()) c.tel?.takeIf { it.isNotBlank() }?.let { DetailRow(Icons.Default.Phone, it, "Phone", onClick = { dial(context, it) }) }
                    c.emails.forEach { e -> DetailRow(Icons.Default.Email, e.value, ContactKinds.word(ContactKinds.EMAIL, e.type), onClick = { onMail(e.value) }) }
                    if (c.emails.isEmpty()) c.email?.takeIf { it.isNotBlank() }?.let { DetailRow(Icons.Default.Email, it, "Email", onClick = { onMail(it) }) }
                    c.addresses.forEach { a -> DetailRow(Icons.Default.Place, a.lines(), ContactKinds.word(ContactKinds.ADDRESS, a.type), onClick = { map(context, a.lines()) }) }
                    ContactKinds.birthday(c.birthday)?.let { DetailRow(Icons.Default.Cake, it, "Birthday") }
                    c.urls.forEach { u -> DetailRow(Icons.Default.Link, u.value, "Website", onClick = { open(context, if (u.value.contains("://")) u.value else "https://${u.value}") }) }
                    c.labels.filterNot { it.equals("Starred", true) }.takeIf { it.isNotEmpty() }?.let { DetailRow(Icons.Default.Label, it.joinToString(", "), "Labels") }
                    c.note?.takeIf { it.isNotBlank() }?.let { DetailRow(Icons.Default.Notes, it, "Notes", maxLines = 40) }
                    if (!c.isFull && !c.isLocal && !c.isPhoneOnly && !state.loading) Text("Addresses, websites and notes show once the suite has answered.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    Spacer(Modifier.height(48.dp))
                }
            }
        }
    }
    if (confirmRemovePhoto) ConfirmDialog("Remove the photo?", "The photo goes from this contact on the suite and on every phone that syncs it.", "Remove",
        onConfirm = { confirmRemovePhoto = false; vm.removePhoto() }, onDismiss = { confirmRemovePhoto = false }, destructive = true)
    if (confirmDelete) ConfirmDialog("Move to the trash?", "The contact can be restored from Contacts > Trash for 30 days.", "Delete", onConfirm = { confirmDelete = false; vm.delete() }, onDismiss = { confirmDelete = false }, destructive = true)
}

@Composable
private fun QuickAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clip(MaterialTheme.shapes.medium).clickable(enabled = enabled, onClick = onClick).padding(8.dp)) {
        Surface(shape = CircleShape, color = if (enabled) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant) {
            Icon(icon, null, Modifier.padding(12.dp).size(22.dp), tint = if (enabled) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.outline)
        }
        Text(label, style = MaterialTheme.typography.labelMedium, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun DetailRow(icon: ImageVector, value: String, kind: String, onClick: (() -> Unit)? = null, maxLines: Int = 4, trailing: (@Composable () -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(20.dp))
        Column(Modifier.weight(1f)) {
            Text(value, style = MaterialTheme.typography.bodyLarge, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
            Text(kind, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        trailing?.invoke()
    }
}

private fun start(context: Context, intent: Intent) { runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
private fun dial(context: Context, number: String) = start(context, Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(number.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }))))
private fun sms(context: Context, number: String) = start(context, Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(number.filter { it.isDigit() || it == '+' }))))
private fun map(context: Context, address: String) = start(context, Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(address.replace('\n', ' ')))))
private fun open(context: Context, url: String) = start(context, Intent(Intent.ACTION_VIEW, Uri.parse(url)))

// ---- the form ------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactEditScreen(repo: ContactsRepository, uid: String?, onDone: (String?) -> Unit) {
    val vm: ContactEditViewModel = viewModel(key = "contact-edit/$uid", factory = viewModelFactory { initializer { ContactEditViewModel(repo, uid) } })
    val state by vm.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) { state.saved?.let { onDone(it) } }
    Scaffold(topBar = {
        TopAppBar(title = { Text(if (uid == null) "New contact" else "Edit contact") },
            navigationIcon = { IconButton(onClick = { onDone(null) }) { Icon(Icons.Default.Close, "Cancel") } },
            actions = { IconButton(onClick = { vm.save() }, enabled = !state.loading) { Icon(Icons.Default.Check, "Save") } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            state.error?.let { ErrorBanner(it) }
            if (state.loading) { LoadingBox(); return@Column }
            val f = state.form
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp).widthIn(max = 720.dp).testTag("contact-form")) {
                Spacer(Modifier.height(8.dp))
                Field("First name", f.given, "given") { v -> vm.edit { it.copy(given = v) } }
                Field("Last name", f.family, "family") { v -> vm.edit { it.copy(family = v) } }
                Field("Company", f.org, "org") { v -> vm.edit { it.copy(org = v) } }
                Field("Job title", f.title, "title") { v -> vm.edit { it.copy(title = v) } }
                SectionLabel("Phones", Modifier.padding(top = 8.dp))
                f.tels.forEachIndexed { i, (v, t) ->
                    TypedRow(v, t, ContactKinds.TEL, KeyboardType.Phone, "Phone", "tel-$i",
                        onValue = { nv -> vm.edit { it.copy(tels = it.tels.toMutableList().also { l -> l[i] = nv to l[i].second }) } },
                        onType = { nt -> vm.edit { it.copy(tels = it.tels.toMutableList().also { l -> l[i] = l[i].first to nt }) } },
                        onRemove = { vm.edit { it.copy(tels = it.tels.filterIndexed { j, _ -> j != i }) } })
                }
                TextButton(onClick = { vm.edit { it.copy(tels = it.tels + ("" to "cell")) } }) { Text("Add a phone") }
                SectionLabel("Emails")
                f.emails.forEachIndexed { i, (v, t) ->
                    TypedRow(v, t, ContactKinds.EMAIL, KeyboardType.Email, "Email", "email-$i",
                        onValue = { nv -> vm.edit { it.copy(emails = it.emails.toMutableList().also { l -> l[i] = nv to l[i].second }) } },
                        onType = { nt -> vm.edit { it.copy(emails = it.emails.toMutableList().also { l -> l[i] = l[i].first to nt }) } },
                        onRemove = { vm.edit { it.copy(emails = it.emails.filterIndexed { j, _ -> j != i }) } })
                }
                TextButton(onClick = { vm.edit { it.copy(emails = it.emails + ("" to "home")) } }) { Text("Add an email") }
                SectionLabel("Addresses")
                f.addresses.forEachIndexed { i, a ->
                    fun set(x: AddressWrite) = vm.edit { it.copy(addresses = it.addresses.toMutableList().also { l -> l[i] = x }) }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        KindMenu(a.type ?: "home", ContactKinds.ADDRESS) { set(a.copy(type = it)) }
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { vm.edit { it.copy(addresses = it.addresses.filterIndexed { j, _ -> j != i }) } }) { Icon(Icons.Default.Close, "Remove the address") }
                    }
                    Field("Street", a.street ?: "", "street-$i") { set(a.copy(street = it)) }
                    Row { Box(Modifier.weight(1f)) { Field("City", a.city ?: "", "city-$i") { set(a.copy(city = it)) } }; Spacer(Modifier.width(8.dp)); Box(Modifier.weight(1f)) { Field("State / region", a.region ?: "", "region-$i") { set(a.copy(region = it)) } } }
                    Row { Box(Modifier.weight(1f)) { Field("Postal code", a.code ?: "", "code-$i") { set(a.copy(code = it)) } }; Spacer(Modifier.width(8.dp)); Box(Modifier.weight(1f)) { Field("Country", a.country ?: "", "country-$i") { set(a.copy(country = it)) } } }
                }
                TextButton(onClick = { vm.edit { it.copy(addresses = it.addresses + AddressWrite(type = "home")) } }) { Text("Add an address") }
                SectionLabel("More")
                Field("Birthday (YYYY-MM-DD)", f.birthday, "birthday", KeyboardType.Number) { v -> vm.edit { it.copy(birthday = v) } }
                Field("Nickname", f.nickname, "nickname") { v -> vm.edit { it.copy(nickname = v) } }
                Field("Labels, separated by commas", f.labels, "labels") { v -> vm.edit { it.copy(labels = v) } }
                OutlinedTextField(value = f.note, onValueChange = { v -> vm.edit { it.copy(note = v) } }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth().height(140.dp).testTag("field-note"))
                Spacer(Modifier.height(80.dp))
            }
        }
    }
}

@Composable
private fun Field(label: String, value: String, tag: String, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).testTag("field-$tag"))
}

@Composable
private fun TypedRow(value: String, type: String, kinds: List<Pair<String, String>>, keyboard: KeyboardType, label: String, tag: String, onValue: (String) -> Unit, onType: (String) -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = value, onValueChange = onValue, label = { Text(label) }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = keyboard),
            modifier = Modifier.weight(1f).padding(vertical = 3.dp).testTag("field-$tag"))
        KindMenu(type, kinds, onType)
        IconButton(onClick = onRemove) { Icon(Icons.Default.Close, "Remove") }
    }
}

@Composable
private fun KindMenu(type: String, kinds: List<Pair<String, String>>, onType: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.padding(start = 6.dp)) { Text(ContactKinds.word(kinds, type)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) { kinds.forEach { (k, w) -> DropdownMenuItem(text = { Text(w) }, onClick = { open = false; onType(k) }) } }
    }
}

// ---- the trash -----------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContactsTrashScreen(repo: ContactsRepository, onBack: () -> Unit) {
    val vm: ContactsTrashViewModel = viewModel(factory = viewModelFactory { initializer { ContactsTrashViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.notice) { state.notice?.let { snackbar.showSnackbar(it); vm.noticeShown() } }
    var confirmEmpty by remember { mutableStateOf(false) }
    var confirmDestroy by remember { mutableStateOf<Contact?>(null) }
    val abilities = repo.abilities
    Scaffold(topBar = { TopAppBar(title = { Text("Contacts' trash") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
        actions = { if (abilities.emptyTrash && state.items.isNotEmpty()) TextButton(onClick = { confirmEmpty = true }) { Text("Empty trash") } }) },
        snackbarHost = { SnackbarHost(snackbar) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            when {
                state.loading -> LoadingBox()
                state.items.isEmpty() -> EmptyState("The trash is empty", detail = "Deleted contacts wait here for 30 days.", icon = Icons.Default.Delete)
                else -> LazyColumn {
                    items(state.items, key = { it.uid }) { c ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Avatar(c, 36); Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(c.shownName, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                c.trashed?.let { Text("deleted ${hearth.android.core.ui.formatStamp(it)}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                            }
                            TextButton(onClick = { vm.restore(c) }) { Icon(Icons.Default.Restore, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Restore") }
                            if (abilities.destroy) IconButton(onClick = { confirmDestroy = c }) { Icon(Icons.Default.DeleteForever, "Delete ${c.shownName} for good", tint = MaterialTheme.colorScheme.error) }
                        }
                    }
                }
            }
        }
    }
    if (confirmEmpty) ConfirmDialog("Empty the trash?", "Every contact in the trash (${state.items.size}) is deleted for good, from the suite and every phone that syncs it. This cannot be undone.", "Delete for good",
        onConfirm = { confirmEmpty = false; vm.emptyTrash() }, onDismiss = { confirmEmpty = false }, destructive = true)
    confirmDestroy?.let { c ->
        ConfirmDialog("Delete for good?", "${c.shownName} is deleted for good, from the suite and every phone that syncs it. This cannot be undone.", "Delete for good",
            onConfirm = { confirmDestroy = null; vm.destroy(c) }, onDismiss = { confirmDestroy = null }, destructive = true)
    }
}
