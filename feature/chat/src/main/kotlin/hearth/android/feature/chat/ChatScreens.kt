package hearth.android.feature.chat

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GroupAdd
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Verified
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A name and an address the new-chat field may offer (the Hearth address book's suggestions, mail-recipients). */
data class AddressSuggestion(val name: String, val address: String)

/** The notification switch of chat (the app keeps it; the background check reads it). */
interface ChatNotifySetting {
    val on: Boolean
    fun set(on: Boolean)
}

private sealed class Route {
    data object List : Route()
    data object Requests : Route()
    data class Thread(val gid: String) : Route()
    data class About(val gid: String) : Route()
    data class Verify(val gid: String?, val address: String) : Route()
    data object New : Route()
    data object NewGroup : Route()
    data object Settings : Route()
    data object Alpha : Route()
}

/**
 * The Chat tab: the alpha banner on every screen, FLAG_SECURE and no keyboard learning while it is shown, then by the
 * phase -- first use, the lock, the conversations (list, Requests, a thread, a group's page, a safety number, a new
 * chat, the settings). Routes hold ids only; the text lives in the engine's encrypted store and on the screen.
 */
@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun ChatRoot(
    session: ChatSession?,
    invites: (@Composable () -> Unit)? = null,
    suggest: (suspend (String) -> List<AddressSuggestion>)? = null,
    notify: ChatNotifySetting? = null,
) {
    SecureChatWindow()
    NoPersonalizedLearning {
        if (session == null) {
            Column(Modifier.fillMaxSize()) {
                AlphaBanner {}
                hearth.android.core.ui.EmptyState("Chat needs a signed-in account")
            }
            return@NoPersonalizedLearning
        }
        LaunchedEffect(session) { session.start() }
        val phase by session.phase.collectAsState()
        var stack by remember(session) { mutableStateOf(listOf<Route>(Route.List)) }
        val route = stack.last()
        fun go(r: Route) { stack = stack + r }
        fun back() { if (stack.size > 1) stack = stack.dropLast(1) }
        fun home() { stack = listOf(Route.List) }
        // while locked only the alpha page is a place to come back from; the lock itself is not left by Back
        BackHandler(enabled = stack.size > 1 && (phase == ChatPhase.Ready || route == Route.Alpha)) { back() }
        val live by session.live.collectAsState()
        val flash by session.flash.collectAsState()
        val ready = phase == ChatPhase.Ready
        val welcome by session.welcome.collectAsState()
        val title = if (!ready && route != Route.Alpha) "Chat" else when (route) {
            Route.Alpha -> "Alpha"
            Route.Settings -> "Chat settings"
            Route.New -> "New chat"
            Route.NewGroup -> "New group"
            is Route.About -> "About this conversation"
            is Route.Verify -> "Safety number"
            else -> "Chat"
        }
        // the screens' tags as resource ids, so UI Automator (the live proof's scripts, accessibility tools) can find them
        Scaffold(modifier = Modifier.semantics { testTagsAsResourceId = true }, topBar = {
            TopAppBar(
                title = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = { if (stack.size > 1 && (ready || route == Route.Alpha)) IconButton(onClick = { back() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
                actions = {
                    if (ready && (route == Route.List || route == Route.Requests)) {
                        LiveBadge(live)
                        IconButton(onClick = { go(Route.New) }, modifier = Modifier.testTag("chat-new")) { Icon(Icons.Default.Add, "New chat") }
                        IconButton(onClick = { go(Route.NewGroup) }, modifier = Modifier.testTag("chat-new-group")) { Icon(Icons.Default.GroupAdd, "New group") }
                        IconButton(onClick = { go(Route.Settings) }, modifier = Modifier.testTag("chat-settings")) { Icon(Icons.Default.Settings, "Chat settings") }
                    }
                    if (route == Route.List || route == Route.Requests) invites?.invoke()
                },
            )
        }) { padding ->
            Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
                AlphaBanner { if (route != Route.Alpha) go(Route.Alpha) }
                flash?.let { f -> InfoCard(f, Modifier.padding(8.dp).clickable { session.flash.value = null }) }
                if (route == Route.Alpha) { AlphaScreen(onBack = { back() }); return@Column }
                when (val p = phase) {
                    ChatPhase.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.semantics { contentDescription = "Opening chat" }) }
                    ChatPhase.NoAddress -> Notice("Chat needs your address", "This phone does not know the address of the account yet. Open Settings once, or sign in again.")
                    is ChatPhase.Failed -> Notice("Chat could not start", p.message) { Button(onClick = { session.start() }, modifier = Modifier.testTag("chat-retry")) { Text("Try again") } }
                    ChatPhase.SignedOut -> Notice("You were signed out", "Sign in again to keep chatting. Your messages stay encrypted on this phone.")
                    ChatPhase.Removed -> {
                        val scope = rememberCoroutineScope()
                        var confirm by remember { mutableStateOf(false) }
                        Notice("This phone is no longer a chat device", "It was removed from your account, so nothing more reaches it. To chat here again, forget chat on this phone and set it up anew.") {
                            Button(onClick = { confirm = true }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Forget chat on this phone") }
                        }
                        if (confirm) EraseDialog(onConfirm = { confirm = false; scope.launch { session.forget(); home() } }, onDismiss = { confirm = false })
                    }
                    is ChatPhase.Blocked -> Notice("Chat is off on this phone", p.message)
                    is ChatPhase.NeedsCode -> CodeScreen(session, p.message)
                    is ChatPhase.Tampered -> {
                        val scope = rememberCoroutineScope()
                        var confirm by remember { mutableStateOf(false) }
                        Notice("Chat's files on this phone were changed outside the app", TamperWords.text) {
                            Text(p.reason, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("tamper-reason"))
                            Button(onClick = { scope.launch { session.backToLock() } }, modifier = Modifier.testTag("tamper-back")) { Text("Back to the lock") }
                            OutlinedButton(onClick = { confirm = true }) { Text("Erase chat on this phone and set it up again") }
                        }
                        if (confirm) EraseDialog(onConfirm = { confirm = false; scope.launch { session.forget(); home() } }, onDismiss = { confirm = false })
                    }
                    ChatPhase.KeyGone -> {
                        val scope = rememberCoroutineScope()
                        var confirm by remember { mutableStateOf(false) }
                        Notice("Chat cannot be opened", KeyPresence.WORDS) {
                            Button(onClick = { confirm = true }, modifier = Modifier.testTag("key-gone-reset")) { Text("Set chat up again") }
                        }
                        if (confirm) EraseDialog(onConfirm = { confirm = false; scope.launch { session.forget(); home() } }, onDismiss = { confirm = false })
                    }
                    is ChatPhase.Setup -> SetupScreen(session, p.existing)
                    is ChatPhase.Locked -> LockScreen(session, p.info)
                    ChatPhase.Reset -> ResetScreen(session)
                    ChatPhase.Ready -> if (welcome) ChatReadyScreen { session.welcome.value = false } else ReadyScreens(session, route, live, ::go, ::back, ::home, suggest, notify)
                }
            }
        }
    }
}

@Composable
private fun Notice(title: String, text: String, action: (@Composable () -> Unit)? = null) {
    Column(Modifier.padding(24.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        Text(text)
        action?.invoke()
    }
}

/** The alpha banner: the core's sentence, verbatim, and the link to the short page. On every chat screen. */
@Composable
fun AlphaBanner(onLink: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.tertiaryContainer, contentColor = MaterialTheme.colorScheme.onTertiaryContainer, modifier = Modifier.fillMaxWidth().testTag("alpha-banner")) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.Top) {
            Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.size(16.dp).padding(top = 2.dp))
            Column(Modifier.padding(start = 8.dp).semantics(mergeDescendants = true) {}) {
                Text("Alpha. " + CoreFacts.alphaNotice, style = MaterialTheme.typography.bodySmall)
                Text(CoreFacts.alphaLink, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onLink() }.padding(vertical = 2.dp).testTag("alpha-link"))
            }
        }
    }
}

@Composable
fun AlphaScreen(onBack: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("alpha-page"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(AlphaPage.TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(AlphaPage.INTRO)
        Text(AlphaPage.RISKS_HEADING, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        AlphaPage.RISKS.forEach { Text("•  $it") }
        Text(AlphaPage.FACTS_HEADING, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        AlphaPage.FACTS.forEach { Text("•  $it") }
        OutlinedButton(onClick = onBack) { Text("Back to chat") }
    }
}

@Composable
private fun LiveBadge(state: String) {
    val words = when (state) { "live" -> "Live"; "polling" -> "Connected"; "reconnecting" -> "Reconnecting…"; else -> "Offline" }
    val color = when (state) { "live", "polling" -> MaterialTheme.colorScheme.primary; "reconnecting" -> MaterialTheme.colorScheme.tertiary; else -> MaterialTheme.colorScheme.outline }
    Text(words, style = MaterialTheme.typography.labelSmall, color = color, modifier = Modifier.padding(end = 4.dp).testTag("live-$state").semantics { liveRegion = LiveRegionMode.Polite })
}

// ---- the conversations ---------------------------------------------------------------------------------------------------

@Composable
private fun ReadyScreens(session: ChatSession, route: Route, live: String, go: (Route) -> Unit, back: () -> Unit, home: () -> Unit,
                         suggest: (suspend (String) -> List<AddressSuggestion>)?, notify: ChatNotifySetting?) {
    val e = session.engine ?: return
    val version by session.version.collectAsState()
    when (route) {
        Route.List, Route.Requests -> ConversationList(e, version, requests = route == Route.Requests, onTab = { if (it) go(Route.Requests) else home() }, open = { go(Route.Thread(it)) })
        is Route.Thread -> ThreadScreen(e, route.gid, version, live, go, back)
        is Route.About -> AboutScreen(e, route.gid, version, go, home)
        is Route.Verify -> VerifyScreen(e, route.address, version)
        Route.New -> NewChatScreen(e, group = false, suggest = suggest, opened = { gid -> home(); go(Route.Thread(gid)) }, review = { a -> go(Route.Verify(null, a)) })
        Route.NewGroup -> NewChatScreen(e, group = true, suggest = suggest, opened = { gid -> home(); go(Route.Thread(gid)) }, review = { a -> go(Route.Verify(null, a)) })
        Route.Settings -> SettingsScreen(session, e, notify, go)
        Route.Alpha -> {}
    }
}

private val zone: ZoneId get() = ZoneId.systemDefault()
private fun clock(ts: Long): String = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(Instant.ofEpochMilli(ts).atZone(zone))
private fun dayLabel(ts: Long): String {
    val d = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (d) {
        today -> "Today"
        today.minusDays(1) -> "Yesterday"
        else -> DateTimeFormatter.ofPattern(if (d.year == today.year) "EEE d MMM" else "EEE d MMM yyyy").format(d)
    }
}
private fun timeShort(ts: Long): String {
    val d = Instant.ofEpochMilli(ts).atZone(zone).toLocalDate()
    return if (d == LocalDate.now(zone)) clock(ts) else DateTimeFormatter.ofPattern("d MMM").format(d)
}

@Composable
private fun Avatar(text: String, group: Boolean) {
    Box(Modifier.size(40.dp).background(MaterialTheme.colorScheme.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        if (group) Icon(Icons.Default.Groups, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
        else Text(text.take(1).uppercase(), color = MaterialTheme.colorScheme.onPrimaryContainer, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun ConversationList(e: ChatEngine, version: Long, requests: Boolean, onTab: (Boolean) -> Unit, open: (String) -> Unit) {
    var convs by remember { mutableStateOf<List<ConversationRow>?>(null) }
    var q by remember { mutableStateOf("") }
    var hits by remember { mutableStateOf<List<SearchHit>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(version) { runCatching { convs = e.conversations(); pending = e.replacements().map { it.gid }.toSet(); e.view(null) }.onFailure { error = it.chatWords() } }
    LaunchedEffect(q, version) { hits = if (q.isBlank()) null else runCatching { e.search(q) }.getOrNull() }
    val all = convs ?: emptyList()
    val reqs = all.filter { it.request }
    val list = if (requests) reqs else all.filter { !it.request }
    Column(Modifier.fillMaxSize()) {
        OutlinedTextField(q, { q = it }, placeholder = { Text("Search messages on this phone") }, singleLine = true,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).testTag("chat-search"))
        SecondaryTabRow(selectedTabIndex = if (requests) 1 else 0) {
            Tab(selected = !requests, onClick = { onTab(false) }, text = { Text("Chats") }, modifier = Modifier.testTag("tab-chats"))
            Tab(selected = requests, onClick = { onTab(true) }, modifier = Modifier.testTag("tab-requests"), text = {
                Row(verticalAlignment = Alignment.CenterVertically) { Text("Requests"); if (reqs.isNotEmpty()) Badge(Modifier.padding(start = 6.dp)) { Text("${reqs.size}", modifier = Modifier.semantics { contentDescription = "${reqs.size} waiting" }) } }
            })
        }
        error?.let { hearth.android.core.ui.ErrorBanner(it) }
        val h = hits
        LazyColumn(Modifier.fillMaxSize().testTag("chat-list")) {
            if (h != null) {
                if (h.isEmpty()) item { Text("Nothing found on this phone.", Modifier.padding(16.dp)) }
                items(h, key = { "hit-" + it.id }) { m ->
                    val c = all.firstOrNull { it.gid == m.gid }
                    ConvItem(c?.title ?: "A conversation", timeShort(m.ts), "${if (m.from == e.address) "You" else m.from}: ${m.text}", c?.group == true, false, 0, false, false, onClick = { open(m.gid) })
                }
            } else {
                if (convs == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
                else if (list.isEmpty()) item { Text(if (requests) "No message requests." else "No conversations yet. Start one with someone’s address.", Modifier.padding(16.dp)) }
                items(list, key = { it.gid }) { c ->
                    val preview = when {
                        !c.active -> "You are no longer in this conversation"
                        c.preview.isNotEmpty() -> (if (c.previewMine) "You: " else "") + c.preview
                        c.request -> "Wants to chat with you"
                        else -> ""
                    }
                    ConvItem(c.title, if (c.lastTs > 0) timeShort(c.lastTs) else "", if (c.gid in pending) "Another copy of this conversation waits for your choice" else preview, c.group, c.request, c.unread, c.changed, true, onClick = { open(c.gid) })
                }
            }
        }
    }
}

@Composable
private fun ConvItem(title: String, time: String, preview: String, group: Boolean, request: Boolean, unread: Int, changed: Boolean, bold: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp).testTag("conv-row"), verticalAlignment = Alignment.CenterVertically) {
        Avatar(title, group)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontWeight = if (bold && unread > 0) FontWeight.Bold else FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                if (changed) Text("  safety number changed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
            }
            Text(preview, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(time, style = MaterialTheme.typography.labelSmall)
            if (request) Text("Request", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            else if (unread > 0) Badge { Text("$unread", modifier = Modifier.semantics { contentDescription = "$unread unread" }) }
        }
    }
    HorizontalDivider()
}

private val REACTIONS = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ThreadScreen(e: ChatEngine, gid: String, version: Long, live: String, go: (Route) -> Unit, back: () -> Unit) {
    val scope = rememberCoroutineScope()
    var t by remember { mutableStateOf<ChatThread?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var replyTo by remember { mutableStateOf<ThreadMessage?>(null) }
    var draft by remember(gid) { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    var confirmBlock by remember { mutableStateOf(false) }
    LaunchedEffect(version, gid) { e.view(gid); t = runCatching { e.thread(gid) }.getOrNull(); loaded = true }
    androidx.compose.runtime.DisposableEffect(gid) { onDispose { scope.launch { runCatching { e.view(null) } } } }
    val th = t
    if (th == null) {
        if (loaded) Notice("This conversation is not on this phone.", "") { OutlinedButton(onClick = back) { Text("Back to the list") } }
        return
    }
    val c = th.conv
    val listState = rememberLazyListState()
    LaunchedEffect(th.messages.size) { if (th.messages.isNotEmpty()) listState.scrollToItem(maxOf(0, listState.layoutInfo.totalItemsCount - 1)) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() }.testTag("thread-title"))
                val verified = c.others.size == 1 && th.idents[c.others[0]]?.verified == true
                Text(if (c.group) "${c.people.size} people" else if (verified) "Verified" else "Not verified", style = MaterialTheme.typography.labelSmall,
                    color = if (verified) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = { go(Route.About(gid)) }, modifier = Modifier.testTag("thread-about")) { Icon(Icons.Default.Info, "About this conversation") }
        }
        th.replacement?.let { r ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer), modifier = Modifier.fillMaxWidth().padding(8.dp).testTag("replace-banner")) {
                Column(Modifier.padding(12.dp)) {
                    Text("${r.inviter ?: "Someone"} added you to a conversation that replaces the one you have with ${r.mine.filter { it != e.address }.ifEmpty { listOf("nobody else") }.joinToString(", ")}. " +
                        "The new one is with ${r.offered.filter { it != e.address }.ifEmpty { listOf("nobody else") }.joinToString(", ")}. Nothing changed yet.")
                    Text("If you did not expect this, keep yours: a member's app may have made a second copy.", style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { scope.launch { runCatching { e.confirmReplace(gid) }.onFailure { error = it.chatWords() } } }, modifier = Modifier.testTag("replace-yes")) { Text("Replace it") }
                        OutlinedButton(onClick = { scope.launch { runCatching { e.declineReplace(gid) }.onFailure { error = it.chatWords() } } }, modifier = Modifier.testTag("replace-no")) { Text("Keep mine") }
                    }
                }
            }
        }
        if (c.active && c.stale > 0) WarnRow("Old devices are still in this conversation (someone set chat up again).", "Remove") { go(Route.About(gid)) }
        for ((a, id) in th.idents) if (id.changed) WarnRow("$a's safety number changed. They may have set up chat again, or someone may be in between.", "Review") { go(Route.Verify(gid, a)) }
        if (live != "live" && live != "polling") InfoCard("Not connected. Sending needs a connection: a message that could not go stays here as “not sent” with Retry.", Modifier.padding(horizontal = 8.dp).testTag("offline-note"))
        if (c.request) Card(Modifier.fillMaxWidth().padding(8.dp).testTag("request-banner")) {
            Column(Modifier.padding(12.dp)) {
                Text("${c.others.joinToString(", ").ifEmpty { "Someone" }} wants to chat with you. They do not know if you read this until you answer.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { scope.launch { runCatching { e.answerRequest(gid, "accept") }.onFailure { error = it.chatWords() } } }, modifier = Modifier.testTag("request-accept")) { Text("Accept") }
                    OutlinedButton(onClick = { scope.launch { runCatching { e.answerRequest(gid, "decline"); back() }.onFailure { error = it.chatWords() } } }, modifier = Modifier.testTag("request-decline")) { Text("Decline") }
                    TextButton(onClick = { confirmBlock = true }, modifier = Modifier.testTag("request-block")) { Text("Block", color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        error?.let { hearth.android.core.ui.ErrorBanner(it) }
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("messages").semantics { contentDescription = "Messages" }, state = listState, contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp)) {
            items(threadRows(th, c.group), key = { it.key }) { row ->
                when (row) {
                    is TRow.Sep -> Separator(row.text)
                    is TRow.Sys -> SystemLine(row.text)
                    is TRow.Msg -> {
                        val m = row.m
                        Bubble(m, row.showFrom, me = e.address, active = c.active,
                            onReply = { replyTo = m },
                            onReact = { emoji -> scope.launch { runCatching { e.react(gid, m.id, emoji) }.onFailure { error = it.chatWords() } } },
                            onRetry = { scope.launch { runCatching { e.retry(gid, m.id) }.onFailure { error = it.chatWords() } } })
                    }
                }
            }
        }
        if (!c.active) {
            Card(Modifier.fillMaxWidth().padding(8.dp)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("You are no longer in this conversation.", Modifier.weight(1f))
                    TextButton(onClick = { scope.launch { e.removeConversation(gid); back() } }) { Text("Remove it from this phone") }
                }
            }
        } else Composer(c.title, draft, { draft = it }, replyTo, { replyTo = null }) {
            val text = draft
            if (text.isBlank()) return@Composer
            val rt = replyTo?.id
            draft = ""; replyTo = null
            scope.launch { runCatching { e.send(gid, text, rt) }.onFailure { error = it.chatWords() } }
        }
    }
    if (confirmBlock) AlertDialog(onDismissRequest = { confirmBlock = false }, title = { Text("Block them?") }, text = { Text("They cannot start a chat with you again, and this request goes.") },
        confirmButton = { TextButton(onClick = { confirmBlock = false; scope.launch { runCatching { e.answerRequest(gid, "block"); back() }.onFailure { error = it.chatWords() } } }) { Text("Block", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = { confirmBlock = false }) { Text("Cancel") } })
}

/** The rows of a thread: day separators, an hour's gap, the system lines, the bubbles (a sender's name once per run). */
private sealed class TRow(val key: String) {
    class Sep(key: String, val text: String) : TRow(key)
    class Sys(key: String, val text: String) : TRow(key)
    class Msg(val m: ThreadMessage, val showFrom: Boolean) : TRow(m.id)
}

private fun threadRows(th: ChatThread, group: Boolean): List<TRow> {
    val rows = ArrayList<TRow>()
    var lastDay: String? = null
    var lastFrom: String? = null
    var lastTs = 0L
    for (m in th.messages) {
        val day = dayLabel(m.ts)
        if (day != lastDay) { rows.add(TRow.Sep("day-${m.id}", day)); lastDay = day; lastFrom = null }
        else if (m.ts - lastTs > 3_600_000) { rows.add(TRow.Sep("gap-${m.id}", clock(m.ts))); lastFrom = null }
        lastTs = m.ts
        if (m.kind == "system") { rows.add(TRow.Sys(m.id, m.text ?: "")); lastFrom = null; continue }
        rows.add(TRow.Msg(m, group && !m.mine && lastFrom != m.from))
        lastFrom = m.from
    }
    if (th.messages.isEmpty()) rows.add(TRow.Sys("none", "No messages yet."))
    return rows
}

@Composable
private fun WarnRow(text: String, action: String, onAction: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Warning, null, Modifier.size(18.dp)); Text(text, Modifier.weight(1f).padding(horizontal = 8.dp), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onAction) { Text(action) }
        }
    }
}

@Composable
private fun Separator(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp), contentAlignment = Alignment.Center) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(50)).padding(horizontal = 10.dp, vertical = 2.dp))
    }
}

@Composable
private fun SystemLine(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp, horizontal = 24.dp).testTag("sys-line"))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(m: ThreadMessage, showFrom: Boolean, me: String, active: Boolean, onReply: () -> Unit, onReact: (String) -> Unit, onRetry: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val mine = m.mine
    Column(Modifier.fillMaxWidth().padding(vertical = 2.dp), horizontalAlignment = if (mine) Alignment.End else Alignment.Start) {
        Box {
            Surface(
                color = if (mine) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.widthIn(max = 300.dp).combinedClickable(onClick = {}, onLongClick = { if (active && !m.deleted) menu = true }, onLongClickLabel = "Reply or react").testTag("bubble"),
            ) {
                Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    if (showFrom) Text(m.from ?: "", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                    m.quote?.let { q ->
                        Column(Modifier.padding(bottom = 4.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = 0.5f), RoundedCornerShape(6.dp)).padding(6.dp)) {
                            Text(if (q.from == me) "You" else q.from, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
                            Text(q.text, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    if (m.deleted) Text("This message was deleted.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else Text(m.text ?: "", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("bubble-text"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val meta = clock(m.ts) + (if (m.edited) " · edited" else "") + (if (mine && m.state == "sending") " · sending…" else "") + (if (mine && m.state == "failed") " · not sent" else "")
                        Text(meta, style = MaterialTheme.typography.labelSmall, color = androidx.compose.material3.LocalContentColor.current.copy(alpha = 0.75f), modifier = Modifier.testTag(if (m.state == "failed") "not-sent" else "meta"))
                        if (mine && m.state == "failed") TextButton(onClick = onRetry, modifier = Modifier.testTag("retry")) { Text("Retry") }
                    }
                }
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Reply") }, onClick = { menu = false; onReply() })
                Row(Modifier.padding(horizontal = 8.dp)) {
                    REACTIONS.forEach { r -> TextButton(onClick = { menu = false; onReact(r) }, modifier = Modifier.semantics { contentDescription = "React with $r" }) { Text(r) } }
                }
            }
        }
        if (m.reactions.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 2.dp)) {
            m.reactions.forEach { (emoji, who) ->
                Surface(shape = RoundedCornerShape(50), color = if (me in who) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.clickable(enabled = active) { onReact(emoji) }.semantics { contentDescription = "$emoji from ${who.joinToString(", ")}" }) {
                    Text("$emoji ${who.size}", Modifier.padding(horizontal = 8.dp, vertical = 2.dp), style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

@Composable
private fun Composer(title: String, draft: String, onDraft: (String) -> Unit, replyTo: ThreadMessage?, cancelReply: () -> Unit, send: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Column(Modifier.fillMaxWidth().padding(8.dp)) {
            replyTo?.let { r ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Replying to ${if (r.mine) "yourself" else r.from}: ${(r.text ?: "").take(140)}", style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = cancelReply) { Icon(Icons.Default.Close, "Cancel the reply") }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(draft, { onDraft(it.take(20_000)) }, placeholder = { Text("Message") }, maxLines = 6,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, autoCorrectEnabled = true, keyboardType = KeyboardType.Text),
                    modifier = Modifier.weight(1f).testTag("composer").semantics { contentDescription = "Message $title" })
                IconButton(onClick = send, enabled = draft.isNotBlank(), modifier = Modifier.testTag("send")) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
            }
        }
    }
}

// ---- a conversation's page, a safety number, a new chat --------------------------------------------------------------------

@Composable
private fun AboutScreen(e: ChatEngine, gid: String, version: Long, go: (Route) -> Unit, home: () -> Unit) {
    val scope = rememberCoroutineScope()
    var t by remember { mutableStateOf<ChatThread?>(null) }
    LaunchedEffect(version) { t = runCatching { e.thread(gid, limit = 1) }.getOrNull() }
    val th = t ?: return
    val c = th.conv
    var name by remember(c.gid) { mutableStateOf(if (c.named) c.title else "") }
    var add by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    fun act(f: suspend () -> Unit) { busy = true; error = null; scope.launch { runCatching { f() }.onFailure { error = it.chatWords() }; busy = false } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("about"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(c.title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
        if (c.active) {
            Text("Name", style = MaterialTheme.typography.titleSmall)
            Text("Everyone in the conversation sees it. It is encrypted like the messages: the realm never sees it.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(name, { name = it.take(100) }, placeholder = { Text("No name") }, singleLine = true, modifier = Modifier.weight(1f).testTag("conv-name"))
                TextButton(enabled = !busy, onClick = { act { e.rename(gid, name) } }, modifier = Modifier.testTag("conv-name-save")) { Text("Save the name") }
            }
        }
        if (c.active && c.stale > 0) Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer), modifier = Modifier.fillMaxWidth().testTag("stale-card")) {
            Column(Modifier.padding(12.dp)) {
                Text("${c.stale} old device${if (c.stale == 1) " is" else "s are"} still in this conversation: left over from before someone set chat up again. They cannot read anything new once removed.")
                TextButton(enabled = !busy, onClick = { act { e.removeStale(gid) } }, modifier = Modifier.testTag("remove-stale")) { Text("Remove old devices") }
            }
        }
        Text("People (${c.people.size} of at most ${ChatEngine.MAX_PEOPLE})", style = MaterialTheme.typography.titleSmall)
        c.people.forEach { a ->
            val me = a == e.address
            val id = th.idents[a]
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Avatar(a, false)
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(if (me) "$a (you)" else a, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (!me) when {
                        id?.changed == true -> Text("safety number changed", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                        id?.verified == true -> Text("verified", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        else -> {}
                    }
                }
                if (!me) TextButton(onClick = { go(Route.Verify(gid, a)) }, modifier = Modifier.testTag("safety-$a")) { Text("Safety number") }
                if (!me && c.active && c.group) TextButton(enabled = !busy, onClick = { confirm = "Take $a out of this conversation?" to { act { e.remove(gid, a) } } }) { Text("Remove") }
            }
        }
        if (c.active) {
            Text("Add someone", style = MaterialTheme.typography.titleSmall)
            Text("Their exact address. They see the conversation from now on, not what was said before.", style = MaterialTheme.typography.bodySmall)
            Row(verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(add, { add = it }, placeholder = { Text("name@" + e.address.substringAfter('@')) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false), modifier = Modifier.weight(1f).testTag("add-address"))
                TextButton(enabled = !busy && add.isNotBlank(), onClick = { act { e.add(gid, add.split(Regex("[\\s,;]+"))); add = "" } }, modifier = Modifier.testTag("add-go")) { Text("Add") }
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("about-error")) }
            Button(enabled = !busy, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), modifier = Modifier.testTag("leave"),
                onClick = { confirm = "Leave this conversation? You stop getting its messages." to { act { e.leave(gid) } } }) { Text("Leave the conversation") }
        } else error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
    confirm?.let { (q, f) ->
        AlertDialog(onDismissRequest = { confirm = null }, text = { Text(q) },
            confirmButton = { TextButton(onClick = { confirm = null; f() }, modifier = Modifier.testTag("confirm-yes")) { Text("Yes") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

/** A QR of [text] drawn from ZXing's encoder (no image file, nothing leaves the phone). */
@Composable
fun QrCode(text: String, modifier: Modifier = Modifier) {
    val matrix = remember(text) {
        runCatching { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 4)) }.getOrNull()
    }
    Canvas(modifier.size(220.dp).background(Color.White).semantics { contentDescription = "QR code of the safety number" }) {
        val m = matrix ?: return@Canvas
        val cell = size.minDimension / m.width
        for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
    }
}

@Composable
private fun VerifyScreen(e: ChatEngine, address: String, version: Long) {
    val scope = rememberCoroutineScope()
    var s by remember { mutableStateOf<SafetyInfo?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(version, tick) { runCatching { s = e.safety(address) }.onFailure { error = it.chatWords() } }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("verify"), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("Safety number with $address", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val info = s ?: run { if (error == null) CircularProgressIndicator(); return@Column }
        if (info.changed) WarningCard {
            Text("$address's chat identity changed since you last talked: they may have set up chat again on a new device, or someone may be in between. Messages from them are held until you accept the new one.")
            Button(onClick = { scope.launch { runCatching { e.acceptIdentityChange(address); tick++ }.onFailure { error = it.chatWords() } } }) { Text("Accept the new safety number") }
        }
        Text("Compare these 60 digits with $address, in person or on a call you trust. If they are the same on both screens, nobody is in between: mark them verified. One check covers all of their devices.")
        val groups = info.number.trim().split(Regex("\\s+"))
        Column(Modifier.semantics(mergeDescendants = true) { contentDescription = "Safety number: " + groups.joinToString(", ") }.testTag("safety-number")) {
            groups.chunked(4).forEach { row -> Text(row.joinToString("   "), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.titleMedium) }
        }
        QrCode(info.qr)
        Text("The same number as a QR code.", style = MaterialTheme.typography.bodySmall)
        if (info.verified) {
            Row(verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Default.Verified, null, tint = MaterialTheme.colorScheme.primary); Text(" Verified", modifier = Modifier.testTag("is-verified")) }
            OutlinedButton(onClick = { scope.launch { runCatching { e.setVerified(address, false); tick++ }.onFailure { error = it.chatWords() } } }) { Text("Remove the verified mark") }
        } else Button(enabled = !info.changed, onClick = { scope.launch { runCatching { e.setVerified(address, true); tick++ }.onFailure { error = it.chatWords() } } }, modifier = Modifier.testTag("mark-verified")) { Text("They match: mark as verified") }
    }
}

@Composable
private fun NewChatScreen(e: ChatEngine, group: Boolean, suggest: (suspend (String) -> List<AddressSuggestion>)?, opened: (String) -> Unit, review: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var addr by remember { mutableStateOf("") }
    var name by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var options by remember { mutableStateOf<List<AddressSuggestion>>(emptyList()) }
    var toReview by remember { mutableStateOf<String?>(null) }
    val realm = e.address.substringAfter('@')
    // the entry being typed: the text after the last separator
    val typing = addr.split(Regex("[\\s,;]+")).lastOrNull()?.trim() ?: ""
    LaunchedEffect(typing) {
        options = if (suggest == null || typing.length < 1 || typing.contains('@') && typing.endsWith('.').not() && typing.substringAfter('@').contains('.')) emptyList()
        else { kotlinx.coroutines.delay(150); runCatching { suggest(typing) }.getOrDefault(emptyList()).filter { it.address.lowercase() != e.address }.take(6) }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("new-chat"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(if (group) "A group holds up to ${ChatEngine.MAX_PEOPLE} people. Type each person’s exact address, one per line." else "Type the exact address of someone on this realm. Nobody can be found by name or browsed: only their address finds them.")
        if (group) OutlinedTextField(name, { name = it.take(100) }, label = { Text("Group name (optional; encrypted, the realm never sees it)") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("group-name"))
        OutlinedTextField(addr, { addr = it }, label = { Text(if (group) "Addresses" else "Address") }, placeholder = { Text(if (group) "ann@$realm\nbob@$realm" else "name@$realm") },
            singleLine = !group, minLines = if (group) 3 else 1,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth().testTag("new-address"))
        if (options.isNotEmpty()) Card(Modifier.fillMaxWidth()) {
            Text("From your address book: only an address on this realm can be reached by chat.", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(8.dp))
            options.forEach { o ->
                Row(Modifier.fillMaxWidth().clickable {
                    val head = addr.dropLast(typing.length)
                    addr = head + o.address + if (group) "\n" else ""
                    options = emptyList()
                }.padding(horizontal = 12.dp, vertical = 8.dp).testTag("suggestion").semantics(mergeDescendants = true) {}) {
                    Column { if (o.name.isNotBlank()) Text(o.name, fontWeight = FontWeight.SemiBold); Text(o.address, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("new-go"), onClick = {
            val list = addr.split(Regex("[\\s,;]+")).filter { it.isNotBlank() }
            if (list.isEmpty()) { error = "Type an address."; return@Button }
            if (group && list.size > ChatEngine.MAX_PEOPLE - 1) { error = "A group holds ${ChatEngine.MAX_PEOPLE} people, you included."; return@Button }
            busy = true; error = null
            scope.launch {
                runCatching { e.newConversation(list, if (group) name else "") }.onSuccess { opened(it) }.onFailure { error = it.chatWords(); toReview = (it as? IdentityNotAccepted)?.address }
                busy = false
            }
        }) { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text(if (group) "Create the group" else "Start chatting") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("new-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
        toReview?.let { a -> OutlinedButton(onClick = { review(a) }, modifier = Modifier.testTag("review-safety")) { Text("Review $a's safety number") } }
    }
}

// ---- the settings ----------------------------------------------------------------------------------------------------------

@Composable
private fun SettingsScreen(session: ChatSession, e: ChatEngine, notify: ChatNotifySetting?, go: (Route) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var s by remember { mutableStateOf<ChatSettings?>(null) }
    var who by remember { mutableStateOf("anyone") }
    var reqs by remember { mutableStateOf(true) }
    var saved by remember { mutableStateOf<String?>(null) }
    var devices by remember { mutableStateOf<List<DeviceRow>?>(null) }
    var lock by remember { mutableStateOf(e.lockStatus()) }
    var editLock by remember { mutableStateOf(false) }
    var changePass by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    var notifyOn by remember { mutableStateOf(notify?.on == true) }
    var notifyWords by remember { mutableStateOf<String?>(null) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { notify?.set(true); notifyOn = true; notifyWords = "On." } else { notify?.set(false); notifyOn = false; notifyWords = "Android did not allow notifications for the app." }
    }
    LaunchedEffect(Unit) {
        runCatching { e.settings() }.onSuccess { s = it; who = it.whoMayStart; reqs = it.messageRequests }.onFailure { saved = it.chatWords() }
        devices = runCatching { e.devices() }.getOrNull()
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-settings-page"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text("Who can start a chat with me", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text("Nobody can search for you: only someone who types your exact address can find you at all.", style = MaterialTheme.typography.bodySmall)
        listOf("anyone" to "Anyone on this realm who knows my address", "known" to "Only people I have chatted with or have in my contacts").forEach { (k, words) ->
            Row(Modifier.fillMaxWidth().selectable(selected = who == k) { who = k }.testTag("who-$k"), verticalAlignment = Alignment.CenterVertically) { RadioButton(who == k, null); Text(words, Modifier.padding(start = 8.dp)) }
        }
        CheckRow(reqs, { reqs = it }, "Put a first chat from someone new into Requests until I accept it", "message-requests")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(enabled = s != null, onClick = { scope.launch { runCatching { e.setSettings(who, reqs) }.onSuccess { s = it; saved = "Saved." }.onFailure { saved = it.chatWords() } } }, modifier = Modifier.testTag("settings-save")) { Text("Save") }
            saved?.let { Text(it, Modifier.padding(start = 12.dp).semantics { liveRegion = LiveRegionMode.Polite }) }
        }
        HorizontalDivider()
        Text("App lock", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        val l = lock
        if (l != null) {
            val kind = when (l.kind?.type()) { PasscodeType.PIN -> "a PIN"; PasscodeType.PASSPHRASE -> "a passphrase"; PasscodeType.ANIMALS -> "animals from the grid"; else -> "your four words" }
            val win = when (l.window) { UnlockWindow.DAILY -> "once a day"; UnlockWindow.WEEKLY -> "once a week"; else -> "every time you open chat" }
            Text("Your chat key is $kind; chat asks for it $win, and always after the phone restarts. " +
                if (l.wipeAfter > 0u) "After ${l.wipeAfter} wrong passcodes in a row, chat on this phone is erased." else "Wrong passcodes never erase anything: each wrong guess past ${CoreFacts.rules.freeAttempts} waits longer.")
        }
        if (editLock && l != null) LockSettingForm(e, l.window?.key() ?: "every-open", l.wipeAfter.toInt(), done = { st -> if (st != null) lock = st; editLock = false; saved = if (st != null) "The new lock setting is in place." else saved })
        else if (changePass && l != null) ChangePasscodeForm(e, session.address(), l.kind?.type() ?: PasscodeType.WORDS, done = { ok -> changePass = false; if (ok) { lock = e.lockStatus(); saved = "Your new four words are in place." } })
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { editLock = true }, modifier = Modifier.testTag("lock-setting")) { Text("Change the lock setting") }
            OutlinedButton(onClick = { changePass = true }, modifier = Modifier.testTag("change-passcode")) { Text("Make new words") }
            OutlinedButton(onClick = { scope.launch { session.lockNow() } }, modifier = Modifier.testTag("lock-now")) { Icon(Icons.Default.Lock, null, Modifier.size(16.dp)); Text(" Lock now") }
        }
        HorizontalDivider()
        Text("Notifications", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text("The app looks for new chat messages every 15 minutes while it is closed (Hearth has no push yet) and shows one notification, “New message”: never who wrote or what. It never opens your chat to look: the messages are decrypted when you open chat.", style = MaterialTheme.typography.bodySmall)
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Notify me of new chat messages", Modifier.weight(1f))
            Switch(checked = notifyOn, enabled = notify != null, modifier = Modifier.testTag("chat-notify"), onCheckedChange = { on ->
                if (!on) { notify?.set(false); notifyOn = false; notifyWords = "Off." }
                else if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                else { notify?.set(true); notifyOn = true; notifyWords = "On." }
            })
        }
        notifyWords?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        HorizontalDivider()
        Text("Your chat devices", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        devices?.forEach { d ->
            Row(Modifier.fillMaxWidth().testTag("device-row"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(d.label.ifBlank { d.kind }); Text(d.kind + (d.lastSeen?.let { " · last seen ${it.take(16).replace('T', ' ')}" } ?: ""), style = MaterialTheme.typography.bodySmall) }
                if (d.current) Text("this phone", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
        } ?: CircularProgressIndicator(Modifier.size(20.dp))
        Text("Each phone, browser and terminal you chat from is a device of its own, with its own copy of what it received. History does not move between them.", style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        Text("This phone", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text("Messages are end-to-end encrypted, and kept on this phone encrypted again under your passcode mixed with a key of the phone's secure hardware (Android Keystore). The chat files are left out of backups and phone-to-phone transfers. Chat core ${CoreFacts.version}.", style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = { go(Route.Alpha) }) { Text(CoreFacts.alphaLink) }
        Button(onClick = { confirmForget = true }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error), modifier = Modifier.testTag("forget")) { Text("Forget chat on this phone") }
    }
    if (confirmForget) EraseDialog(onConfirm = { confirmForget = false; scope.launch { session.forget() } }, onDismiss = { confirmForget = false })
}

@Composable
private fun LockSettingForm(e: ChatEngine, window0: String, wipe0: Int, done: (com.silverliningsllc.hearth.chat.core.LockStatus?) -> Unit) {
    val scope = rememberCoroutineScope()
    var window by remember { mutableStateOf(window0) }
    var wipe by remember { mutableStateOf(wipe0) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WindowChooser(window) { window = it }
        WipeChooser(wipe) { wipe = it }
        Row {
            Button(onClick = { scope.launch { runCatching { e.setLock(windowOf(window), wipe.toUInt()) }.onSuccess { done(it) }.onFailure { error = it.chatWords() } } }, modifier = Modifier.testTag("lock-save")) { Text("Save the lock setting") }
            TextButton(onClick = { done(null) }) { Text("Cancel") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun ChangePasscodeForm(e: ChatEngine, address: String, kind: PasscodeType, done: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val old = remember { PasscodeEntryState(kind, confirm = false) }
    val setup = remember { StrictSetup(CoreFacts.generateWords(), CoreFacts::normaliseWords) }
    var step by remember { mutableStateOf(setup.step) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("change-passcode-form")) {
        Text("Your messages stay as they are; only the key that opens them changes. Forgetting the new words loses the messages on this phone.", style = MaterialTheme.typography.bodySmall)
        Text("Your current key", style = MaterialTheme.typography.titleSmall)
        PasscodeEntry(old)
        if (step == SetupStep.WORDS) WordsPanel(setup, address) { step = setup.step }
        else ConfirmPanel(setup, busy, error, onBack = { setup.lookAgain(); step = setup.step; error = null }) {
            error = null
            old.read().let { r ->
                val cur = r.getOrNull()
                if (cur == null) { error = "Your current key: " + (r.exceptionOrNull()?.message ?: ""); return@let }
                busy = true
                scope.launch {
                    runCatching { e.changePasscode(cur, com.silverliningsllc.hearth.chat.core.Passcode.Words(setup.line)) }
                        .onSuccess { done(true) }
                        .onFailure { x -> error = if (x is com.silverliningsllc.hearth.chat.core.ChatException.WrongPasscode) "That is not your current key." else x.chatWords(); old.reset(); setup.lookAgain(); step = setup.step }
                    busy = false
                }
            }
        }
        TextButton(onClick = { done(false) }) { Text("Cancel") }
    }
}

/** What "changed outside the app" means (hearth-chat-core 0.1.2). */
object TamperWords {
    const val text = "Hearth checks chat's files every time it opens them. This time they did not match what the app last wrote: " +
        "an older copy was put back (a restored backup), or someone edited them. Nothing was sent anywhere. As a precaution " +
        "the next passcode attempt waits longer (up to 3 hours); after that the right passcode opens chat again if only the " +
        "attempt counters were touched. If you did not restore or copy anything, treat this phone as handled by someone else."
}

/** The relay asks a second-factor code before it takes this phone's new chat identity (hearthd 0.144.0). */
@Composable
private fun CodeScreen(session: ChatSession, message: String) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("code-screen"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Confirm with your second factor", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(message)
        Text("Your account already has chat elsewhere. Setting it up again here replaces your chat identity, so the realm asks for proof that it is you. Nothing is sent until the code is right.", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(code, { code = it.take(40) }, label = { Text("Code") }, singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth().testTag("code-input"))
        Button(enabled = !busy && code.isNotBlank(), modifier = Modifier.fillMaxWidth().testTag("code-go"), onClick = {
            busy = true; error = null
            scope.launch { runCatching { session.submitCode(code) }.onFailure { error = it.chatWords(); code = "" }; busy = false }
        }) { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Confirm") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("code-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
    }
}
