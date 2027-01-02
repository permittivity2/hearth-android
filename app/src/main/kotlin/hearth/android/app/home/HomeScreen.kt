package hearth.android.app.home

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Search
import hearth.android.core.api.hasSearch
import hearth.android.core.api.hasInvites
import hearth.android.core.api.hasMailIdentities
import hearth.android.core.api.hasBlocks
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.viewmodel.initializer
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import android.net.Uri
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import androidx.navigation.NavType
import androidx.navigation.navArgument
import hearth.android.app.HearthGraph
import hearth.android.app.OpenMessage
import hearth.android.app.io.MediaStoreDownloader
import hearth.android.core.api.DriveItem
import hearth.android.core.ui.QuickViewScreen
import hearth.android.core.ui.quickViewKind
import hearth.android.feature.drive.DriveFilePicker
import hearth.android.feature.drive.DriveRepository
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.userMessage
import hearth.android.app.AccountGraph
import hearth.android.app.ConnectTarget
import hearth.android.app.onboarding.ConnectScreen
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.feature.chat.ChatRoot
import hearth.android.feature.chat.AddressSuggestion
import hearth.android.feature.drive.DriveScreen
import hearth.android.feature.mail.MailRoutes
import hearth.android.feature.mail.mailGraph
import hearth.android.feature.notes.NotesRoutes
import hearth.android.feature.notes.notesGraph
import hearth.android.feature.calendar.CalendarRoutes
import hearth.android.feature.calendar.calendarGraph
import hearth.android.feature.calendar.hasCalendar
import hearth.android.feature.contacts.ContactsRoutes
import hearth.android.feature.contacts.contactsGraph
import hearth.android.feature.contacts.hasContacts
import hearth.android.feature.mail.ComposeSeed
import hearth.android.app.Pim
import kotlinx.coroutines.launch

internal data class Tab(val route: String, val label: String, val icon: ImageVector) {
    /** The route's root: what the order is kept by. */
    val key: String get() = route.substringBefore('/').substringBefore('?')
}

/**
 * One tab of the bar (or the rail on a tablet): a tap opens it; a long press offers to move it left or right (up or down
 * on the rail) and to put the default order back.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun TabButton(tab: Tab, selected: Boolean, vertical: Boolean, canLeft: Boolean, canRight: Boolean, onClick: () -> Unit, onMove: (Int) -> Unit, onReset: () -> Unit, modifier: Modifier = Modifier) {
    var menu by remember { mutableStateOf(false) }
    val colors = androidx.compose.material3.MaterialTheme.colorScheme
    Box(modifier.testTag("tab-${tab.key}").semantics(mergeDescendants = true) { this.selected = selected; role = androidx.compose.ui.semantics.Role.Tab }
        .combinedClickable(onClick = onClick, onLongClick = { if (tab.key != "more") menu = true }, onLongClickLabel = "Move ${tab.label}")
        .padding(vertical = if (vertical) 6.dp else 10.dp, horizontal = 4.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.background(if (selected) colors.secondaryContainer else androidx.compose.ui.graphics.Color.Transparent, androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).padding(horizontal = 18.dp, vertical = 4.dp)) {
                Icon(tab.icon, contentDescription = tab.label, tint = if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant)
            }
            Text(tab.label, maxLines = 1, style = androidx.compose.material3.MaterialTheme.typography.labelMedium, color = if (selected) colors.onSurface else colors.onSurfaceVariant)
        }
        androidx.compose.material3.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            if (canLeft) androidx.compose.material3.DropdownMenuItem(text = { Text(if (vertical) "Move up" else "Move left") }, leadingIcon = { Icon(if (vertical) Icons.Default.KeyboardArrowUp else Icons.AutoMirrored.Filled.KeyboardArrowLeft, null) },
                onClick = { menu = false; onMove(-1) }, modifier = Modifier.testTag("move-left"))
            if (canRight) androidx.compose.material3.DropdownMenuItem(text = { Text(if (vertical) "Move down" else "Move right") }, leadingIcon = { Icon(if (vertical) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                onClick = { menu = false; onMove(1) }, modifier = Modifier.testTag("move-right"))
            androidx.compose.material3.DropdownMenuItem(text = { Text("Default order") }, onClick = { menu = false; onReset() }, modifier = Modifier.testTag("order-reset"))
        }
    }
}

/** Settings' own screens; under `settings/` so the Settings tab stays lit. */
object SettingsRoutes {
    const val BLOCKED = "settings/blocked"
    const val IDENTITIES = "settings/identities"
    const val IDENTITY = "settings/identity?id={id}"
    const val AI = "settings/ai"
    const val ENTRY = "settings/entry"
    fun identity(id: Long) = "settings/identity?id=$id"
}

private const val SUITE_PAGE = "suite/page"

/** The new-event form filled from a mail (the footer's "Add this to your calendar"): its subject, its sender, date and text. */
private fun calendarFromMail(m: hearth.android.core.api.MailMessage): String =
    CalendarRoutes.newEvent(title = hearth.android.feature.mail.MailLink.eventTitle(m.subject), notes = hearth.android.feature.mail.MailLink.eventNotes(m), day = null)

private const val DRIVE_PICK = "drive/pick"
private const val ACCOUNTS = "accounts"
private const val ATTACH = "accounts/attach"
private fun connectRoute(t: ConnectTarget) = "$ACCOUNTS/connect/${t.baseDomain}?u=${Uri.encode(t.email ?: "")}"

/** Home: the bottom bar with the tabs the suite's index allows, each a nested graph. */
@Composable
fun HomeScreen(graph: HearthGraph, acct: AccountGraph, openUri: (String, String?) -> Unit, open: OpenMessage? = null, onOpenTaken: () -> Unit = {},
               link: ConnectTarget? = null, onLinkTaken: () -> Unit = {}, chatOpen: Boolean = false, onChatTaken: () -> Unit = {}) {
    val index by acct.index.collectAsStateWithLifecycle()
    var loading by remember { mutableStateOf(index.abilities.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(acct.baseDomain) {
        if (index.abilities.isEmpty()) {
            // the stored index opens the tabs at once (and without a network); the suite's own answer follows
            val restored = acct.restoreIndex()
            loading = !restored
            runCatching { acct.loadIndex() }.onFailure { if (!restored) error = it.userMessage() }
            loading = false
        } else if (!acct.indexFresh) {
            // the index was restored from the phone (the poll worker may have done it first): ask the suite once a
            // process, so what a suite's upgrade adds (0.113.0's invites) shows without signing in again
            runCatching { acct.loadIndex() }
        }
        // asked once the tabs stand; a launcher not registered yet (a switch of account recomposing) is skipped, not a crash
        if (Build.VERSION.SDK_INT >= 33 && !graph.notifier.allowed()) runCatching { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }
    }

    when {
        loading -> LoadingBox(label = "Asking ${acct.baseDomain} what it offers")
        index.abilities.isEmpty() -> Column(Modifier.fillMaxSize()) {
            ErrorBanner(error ?: "the suite listed no abilities", onRetry = { scope.launch { loading = true; runCatching { acct.loadIndex() }.onFailure { error = it.userMessage() }; loading = false } })
            EmptyState("Could not read ${acct.baseDomain}'s abilities", detail = "The sign-in may have been revoked, or the suite is down.")
            Button(onClick = { scope.launch { graph.detach(acct.baseDomain) } }, modifier = Modifier.padding(24.dp)) { Text("Detach ${acct.baseDomain}") }
            // another attached account stays one tap away
            val others = graph.accounts.collectAsStateWithLifecycle().value.filter { it.baseDomain != acct.baseDomain }
            others.forEach { o -> androidx.compose.material3.OutlinedButton(onClick = { graph.switchTo(o.baseDomain) }, modifier = Modifier.padding(horizontal = 24.dp)) { Text("Switch to ${o.address.collectAsStateWithLifecycle().value}") } }
        }
        else -> HomeTabs(graph, acct, index, openUri, open, onOpenTaken, link, onLinkTaken, chatOpen, onChatTaken)
    }
}

@Composable
private fun HomeTabs(graph: HearthGraph, acct: AccountGraph, index: AbilityIndex, openUri: (String, String?) -> Unit, open: OpenMessage?, onOpenTaken: () -> Unit,
                     link: ConnectTarget?, onLinkTaken: () -> Unit, chatOpen: Boolean = false, onChatTaken: () -> Unit = {}) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val rows = rememberAccountRows(graph)
    val accountControl: @Composable (Modifier) -> Unit = { m -> AccountSwitcher(rows, onSwitch = { graph.switchTo(it) }, onModify = { nav.navigate(ACCOUNTS) }, modifier = m) }
    // a connect link opened while signed in: attach that suite too
    LaunchedEffect(link) { if (link != null) { nav.navigate(connectRoute(link)); onLinkTaken() } }
    // a notification's message: straight to it
    LaunchedEffect(open) { if (open != null && index.hasMail) { nav.navigate(MailRoutes.message(open.mailbox, open.uid)); onOpenTaken() } }
    // a tapped event reminder (0.8.0): straight to its event
    if (index.hasCalendar) hearth.android.feature.calendar.FollowCalendarLinks(nav, acct.baseDomain)
    // the active account's invite box (hearthd 0.113.0); a suite without the abilities shows none
    val invites = if (index.hasInvites) acct.invites else null
    val all = buildList {
        if (index.hasMail) add(Tab(MailRoutes.LIST, "Mail", Icons.Default.Email))
        if (index.hasCalendar) add(Tab(CalendarRoutes.HOME, "Calendar", Icons.Default.CalendarMonth))
        if (index.hasContacts) add(Tab(ContactsRoutes.LIST, "Contacts", Icons.Default.Contacts))
        if (index.hasDrive) add(Tab("drive", "Drive", Icons.Default.Folder))
        if (index.hasNotes) add(Tab(NotesRoutes.LIST, "Notes", Icons.AutoMirrored.Filled.Note))
        if (index.hasSearch) add(Tab("search", "Search", Icons.Default.Search))
        add(Tab("chat", "Chat", Icons.AutoMirrored.Filled.Chat))
        add(Tab("settings", "Settings", Icons.Default.Settings))
    }.associateBy { it.key }
    // the order (0.8.0): the account's own, kept on this phone, else Search, Mail, Chat, Calendar, Drive, Contacts, Notes; Settings last
    var saved by remember(acct.baseDomain) { mutableStateOf(graph.tabOrders.load(acct.baseDomain)) }
    val tabs = TabOrder.arrange(all.keys, saved).mapNotNull { all[it] }
    fun move(tab: Tab, delta: Int) {
        val next = TabOrder.move(tabs.map { it.key }, saved, tab.key, delta)
        graph.tabOrders.save(acct.baseDomain, next); saved = next
    }
    fun resetOrder() { graph.tabOrders.reset(acct.baseDomain); saved = null }
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    fun isOn(tab: Tab) = current?.hierarchy?.any { it.route?.substringBefore('/')?.substringBefore('?') == tab.key } == true
    // 0.10.0: a tab tap lands at the tab's root, a re-tap scrolls it to the top (TabNav)
    val reselect = remember { hearth.android.core.ui.TabReselect() }
    fun go(tab: Tab) { if (TabNav.go(nav, tab.route, tabs.firstOrNull { isOn(it) }?.route)) reselect.bump(tab.key) }
    // the chat notification was tapped: the Chat tab (its lock asks as usual)
    LaunchedEffect(chatOpen) { if (chatOpen) { all["chat"]?.let { TabNav.go(nav, it.route, tabs.firstOrNull { t -> isOn(t) }?.route) }; onChatTaken() } }
    // "Open in Drive" (after Save to Drive) and a folder hit of the search: the Drive tab itself, at that folder
    var driveOpen by remember { mutableStateOf<hearth.android.feature.drive.Crumb?>(null) }
    fun openDriveFolder(id: Long?, name: String) {
        val drive = all["drive"] ?: return
        driveOpen = hearth.android.feature.drive.Crumb(id, if (id == null) "Drive" else name)
        TabNav.go(nav, drive.route, tabs.firstOrNull { isOn(it) }?.route)
    }
    // a phone shows five tabs and More (the rest) once the suite offers more than six; a tablet shows them all in a rail
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    val (primary, more) = if (wide || tabs.size <= 6) tabs to emptyList() else tabs.take(5) to tabs.drop(5)
    val keys = tabs.map { it.key }
    Scaffold(
        bottomBar = {
            if (!wide) androidx.compose.material3.NavigationBar {
                primary.forEach { tab ->
                    TabButton(tab, selected = isOn(tab), vertical = false, canLeft = TabOrder.canMove(keys, tab.key, -1), canRight = TabOrder.canMove(keys, tab.key, 1),
                        onClick = { go(tab) }, onMove = { d -> move(tab, d) }, onReset = ::resetOrder, modifier = Modifier.weight(1f))
                }
                if (more.isNotEmpty()) {
                    var open by remember { mutableStateOf(false) }
                    val on = more.firstOrNull { isOn(it) }
                    Box(Modifier.weight(1f)) {
                        TabButton(Tab("more", on?.label ?: "More", on?.icon ?: Icons.Default.MoreHoriz), selected = on != null, vertical = false, canLeft = false, canRight = false,
                            onClick = { open = true }, onMove = {}, onReset = ::resetOrder)
                        androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                            more.forEach { tab ->
                                androidx.compose.material3.DropdownMenuItem(text = { Text(tab.label) }, leadingIcon = { Icon(tab.icon, null) }, onClick = { open = false; go(tab) },
                                    modifier = Modifier.testTag("more-${tab.key}"),
                                    trailingIcon = {
                                        // the tabs under More move too: left takes one into the bar's last place
                                        Row {
                                            if (TabOrder.canMove(keys, tab.key, -1)) IconButton(onClick = { move(tab, -1) }, modifier = Modifier.testTag("more-left-${tab.key}")) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Move ${tab.label} left") }
                                            if (TabOrder.canMove(keys, tab.key, 1)) IconButton(onClick = { move(tab, 1) }, modifier = Modifier.testTag("more-right-${tab.key}")) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Move ${tab.label} right") }
                                        }
                                    })
                            }
                        }
                    }
                }
            }
        },
    ) { padding ->
        androidx.compose.runtime.CompositionLocalProvider(hearth.android.core.ui.LocalTabReselect provides reselect) {
        androidx.compose.foundation.layout.Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
        if (wide) androidx.compose.material3.NavigationRail {
            tabs.forEach { tab ->
                TabButton(tab, selected = isOn(tab), vertical = true, canLeft = TabOrder.canMove(keys, tab.key, -1), canRight = TabOrder.canMove(keys, tab.key, 1),
                    onClick = { go(tab) }, onMove = { d -> move(tab, d) }, onReset = ::resetOrder)
            }
        }
        // Mail is the tab the app opens on, wherever the person put it
        val start = (all[MailRoutes.LIST] ?: tabs.first()).route
        NavHost(nav, startDestination = start, modifier = Modifier.weight(1f)) {
            if (index.hasMail) mailGraph(nav, acct.mail, graph.downloader, openUri, enqueueSend = { graph.jobs.runOutbox() }, driveFilePickerRoute = if (index.hasDrive) DRIVE_PICK else null, accountControl = accountControl, invites = invites,
                onViewAttachment = { mailbox, uid, a -> nav.navigate("mail/attachment/${Uri.encode(mailbox)}/$uid/${a.index}?name=${Uri.encode(a.name ?: "")}&type=${Uri.encode(a.type ?: "")}") },
                // 0.14.0: an image part of the message by its id (mail-part), e.g. inside an attached message
                onViewPart = if (index.hasMailPart) ({ mailbox, uid, p -> nav.navigate("mail/partview/${Uri.encode(mailbox)}/$uid/${Uri.encode(p.id)}?name=${Uri.encode(hearth.android.feature.mail.WholeMessage.partFileName(p))}&type=${Uri.encode(p.mime)}") }) else null,
                // the footer links of a mail (0.8.0): "Add this to your calendar" opens the app's event form, the suite's other pages an in-app page
                onAddToCalendar = if (index.hasCalendar) ({ m -> nav.navigate(calendarFromMail(m)) }) else null,
                onSuitePage = { url -> nav.navigate(SUITE_PAGE + "?url=" + Uri.encode(url)) },
                onManageBlocked = if (index.hasBlocks) ({ nav.navigate(SettingsRoutes.BLOCKED) }) else null,
                // 0.9.0: Save to Drive, and the long press's Add to Notes / calendar entry
                driveSaver = if (index.hasDrive && index.has(hearth.android.core.api.Abilities.Ids.DRIVE_MKDIR)) acct.driveSaver else null,
                onOpenDriveFolder = { id, name -> openDriveFolder(id, name) },
                actions = hearth.android.feature.mail.MessageActions(
                    createNote = if (index.hasNotes && index.has(hearth.android.core.api.Abilities.Ids.NOTES_CREATE)) ({ t, b -> acct.notes.create(t, b).noteId }) else null,
                    openNote = { id, edit -> nav.navigate(if (edit) NotesRoutes.edit(id) else NotesRoutes.note(id)) },
                    openEvent = if (index.hasCalendar) ({ p -> nav.navigate(CalendarRoutes.newEvent(p.title, p.notes, p.date, p.time, p.allDay, p.location, p.suggestion)) }) else null,
                ))
            composable("$SUITE_PAGE?url={url}", arguments = listOf(navArgument("url") { type = NavType.StringType; defaultValue = "" })) { entry ->
                val url = entry.arguments?.getString("url") ?: ""
                hearth.android.core.ui.SuitePageScreen(url, isSuite = { u -> hearth.android.feature.mail.MailLink.classify(u, acct.baseDomain) !is hearth.android.feature.mail.MailLink.External },
                    onExternal = { u -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))) } }, onClose = { nav.popBackStack() })
            }
            if (index.hasDrive) {
                composable("drive") { DriveScreen(acct.drive, graph.downloader, onOpenFile = openUri, invites = invites, onQuickView = { item -> nav.navigate("drive/view/${item.id}?name=${Uri.encode(item.name)}&kind=${Uri.encode(item.kind ?: "")}") },
                    openFolder = driveOpen, onOpenFolderTaken = { driveOpen = null }, tabKey = "drive") }
                composable("drive/view/{id}?name={name}&kind={kind}", arguments = listOf(navArgument("id") { type = NavType.LongType }, navArgument("name") { type = NavType.StringType; defaultValue = "" }, navArgument("kind") { type = NavType.StringType; defaultValue = "" })) { entry ->
                    val id = entry.arguments?.getLong("id") ?: 0L
                    val name = entry.arguments?.getString("name")?.ifBlank { "file" } ?: "file"
                    val kind = entry.arguments?.getString("kind")?.ifBlank { null }
                    val item = DriveItem(id = id, name = name, kind = kind)
                    val scope = rememberCoroutineScope()
                    QuickViewScreen(
                        title = name, kind = quickViewKind(name, kind, DriveRepository.mimeOf(item)) ?: "image", cacheDir = context.cacheDir, cacheName = "drive-$id-${MediaStoreDownloader.safeName(name)}",
                        fetch = { into, progress -> acct.drive.stream(id, into, progress) },
                        onBack = { nav.popBackStack() },
                        onSave = { scope.launch { runCatching { acct.drive.download(item, graph.downloader) } } },
                        onOpenWith = { f -> openUri(FileProvider.getUriForFile(context, "${context.packageName}.files", f).toString(), DriveRepository.mimeOf(item)) },
                    )
                }
                // a folder opened from elsewhere (a search hit): the drive screen starting there, Up goes to the top
                composable("drive/folder/{id}?name={name}", arguments = listOf(navArgument("id") { type = NavType.LongType }, navArgument("name") { type = NavType.StringType; defaultValue = "" })) { entry ->
                    val id = entry.arguments?.getLong("id") ?: 0L
                    val name = entry.arguments?.getString("name")?.ifBlank { "Folder" } ?: "Folder"
                    DriveScreen(acct.drive, graph.downloader, onOpenFile = openUri, startAt = hearth.android.feature.drive.Crumb(id, name), invites = invites,
                        onQuickView = { item -> nav.navigate("drive/view/${item.id}?name=${Uri.encode(item.name)}&kind=${Uri.encode(item.kind ?: "")}") })
                }
                composable(DRIVE_PICK) {
                    DriveFilePicker(acct.drive, graph.downloader, title = "Attach from your drive",
                        onPick = { item -> nav.previousBackStackEntry?.savedStateHandle?.set(MailRoutes.PICKED_DRIVE_FILE, "${item.id}|${item.size ?: ""}|${item.name}"); nav.popBackStack() },
                        onCancel = { nav.popBackStack() })
                }
            }
            if (index.hasMail) composable("mail/attachment/{mailbox}/{uid}/{n}?name={name}&type={type}",
                arguments = listOf(navArgument("mailbox") { type = NavType.StringType }, navArgument("uid") { type = NavType.LongType }, navArgument("n") { type = NavType.IntType },
                    navArgument("name") { type = NavType.StringType; defaultValue = "" }, navArgument("type") { type = NavType.StringType; defaultValue = "" })) { entry ->
                val a = entry.arguments
                val mailbox = a?.getString("mailbox") ?: "INBOX"; val uid = a?.getLong("uid") ?: 0L; val n = a?.getInt("n") ?: 1
                val name = a?.getString("name")?.ifBlank { "attachment $n" } ?: "attachment $n"; val type = a?.getString("type")?.ifBlank { null }
                QuickViewScreen(title = name, kind = quickViewKind(name, null, type) ?: "image", cacheDir = context.cacheDir, cacheName = "mail-${MediaStoreDownloader.safeName(mailbox)}-$uid-$n-${MediaStoreDownloader.safeName(name)}",
                    fetch = { into, progress -> acct.mail.attachmentBytes(mailbox, uid, n, into, progress) }, onBack = { nav.popBackStack() },
                    onOpenWith = { f -> openUri(FileProvider.getUriForFile(context, "${context.packageName}.files", f).toString(), type) })
            }
            if (index.hasMail) composable("mail/partview/{mailbox}/{uid}/{id}?name={name}&type={type}",
                arguments = listOf(navArgument("mailbox") { type = NavType.StringType }, navArgument("uid") { type = NavType.LongType }, navArgument("id") { type = NavType.StringType },
                    navArgument("name") { type = NavType.StringType; defaultValue = "" }, navArgument("type") { type = NavType.StringType; defaultValue = "" })) { entry ->
                val a = entry.arguments
                val mailbox = a?.getString("mailbox") ?: "INBOX"; val uid = a?.getLong("uid") ?: 0L; val id = a?.getString("id") ?: "1"
                val name = a?.getString("name")?.ifBlank { "part $id" } ?: "part $id"; val type = a?.getString("type")?.ifBlank { null }
                QuickViewScreen(title = name, kind = quickViewKind(name, null, type) ?: "image", cacheDir = context.cacheDir, cacheName = "mailpart-${MediaStoreDownloader.safeName(mailbox)}-$uid-p$id-${MediaStoreDownloader.safeName(name)}",
                    fetch = { into, progress -> acct.mail.partBytes(mailbox, uid, id, into, progress = progress) }, onBack = { nav.popBackStack() },
                    onOpenWith = { f -> openUri(FileProvider.getUriForFile(context, "${context.packageName}.files", f).toString(), type) })
            }
            if (index.hasNotes) notesGraph(nav, acct.notes, invites)
            if (index.hasSearch) composable("search") {
                val scope = rememberCoroutineScope()
                SearchScreen(graph, onOpen = { t ->
                    when (t) {
                        is SearchTarget.Message -> if (index.hasMail) nav.navigate(MailRoutes.message(t.mailbox, t.uid))
                        is SearchTarget.Note -> if (index.hasNotes) nav.navigate(NotesRoutes.note(t.id))
                        is SearchTarget.NoteByTitle -> if (index.hasNotes) scope.launch {
                            // the suite gave no id: the notes matching the title, else every note, and the one the hit names
                            val id = runCatching { NoteMatch.pick(acct.notes.list(query = t.title), t.title, t.`when`) }.getOrNull()
                                ?: runCatching { NoteMatch.pick(acct.notes.list(), t.title, t.`when`) }.getOrNull()
                            if (id != null) nav.navigate(NotesRoutes.note(id))
                            else android.widget.Toast.makeText(context, "Could not find the note \"${t.title}\"", android.widget.Toast.LENGTH_SHORT).show()
                        }
                        is SearchTarget.Folder -> if (index.hasDrive) openDriveFolder(t.id, t.name)
                        is SearchTarget.File -> if (index.hasDrive) {
                            val item = DriveItem(id = t.id, name = t.name)
                            if (quickViewKind(t.name, null, DriveRepository.mimeOf(item)) != null) nav.navigate("drive/view/${t.id}?name=${Uri.encode(t.name)}&kind=")
                            else scope.launch { runCatching { acct.drive.download(item, graph.downloader) }.onSuccess { f -> openUri(f.uri, f.mimeType) } }
                        }
                        is SearchTarget.Event -> if (index.hasCalendar) nav.navigate(CalendarRoutes.event(t.calendar, t.file, null)) else t.url?.let { u -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))) } }
                        is SearchTarget.Contact -> if (index.hasContacts) nav.navigate(ContactsRoutes.contact(t.uid)) else t.url?.let { u -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))) } }
                        is SearchTarget.Web -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(t.url))) }
                    }
                }, invites = invites, onAiSettings = { nav.navigate(SettingsRoutes.AI) })
            }
            // Hearth Chat (0.17.0): end-to-end encrypted, its own lock; suggestions for a new chat from the Hearth address book
            composable("chat") {
                ChatRoot(acct.chat, invites = invites?.let { m -> { hearth.android.core.ui.InviteAction(m) } },
                    suggest = { q -> acct.recipients.suggest(q).items.map { AddressSuggestion(it.name, it.address) } },
                    notify = graph.chatNotify)
            }
            composable("settings") { SettingsScreen(graph, acct, onAbout = { nav.navigate("about") }, onModifyDomains = { nav.navigate(ACCOUNTS) }, invites = invites, onOpen = { nav.navigate(it) }) }
            // Settings' own screens (0.8.0): the block list, the identities, the AI approvals -- in the app, over the API
            val settingsSource = AccountSettingsSource.of({ acct.client() }, { acct.index.value.hasMailIdentities })
            composable(SettingsRoutes.BLOCKED) { BlockedScreen(settingsSource, onBack = { nav.popBackStack() }) }
            composable(SettingsRoutes.ENTRY) {
                hearth.android.app.entry.EntryCodeScreen(graph.entry, graph.entryRules().defaultTimeoutMinutes, graph.entryRules().maxTimeoutMinutes, onBack = { nav.popBackStack() }, onChanged = { graph.entryChanged() })
            }
            composable(SettingsRoutes.AI) { AiApprovalsScreen(settingsSource, onBack = { nav.popBackStack() }) }
            composable(SettingsRoutes.IDENTITIES) { entry ->
                val vm: IdentitiesViewModel = androidx.lifecycle.viewmodel.compose.viewModel(entry, factory = androidx.lifecycle.viewmodel.viewModelFactory { initializer { IdentitiesViewModel(settingsSource) } })
                IdentitiesScreen(vm, onBack = { nav.popBackStack() }, onOpen = { nav.navigate(SettingsRoutes.identity(it.id)) }, onNew = { nav.navigate(SettingsRoutes.identity(0)) })
            }
            composable(SettingsRoutes.IDENTITY, arguments = listOf(navArgument("id") { type = NavType.LongType; defaultValue = 0L })) { entry ->
                val id = entry.arguments?.getLong("id") ?: 0L
                val parent = remember(entry) { runCatching { nav.getBackStackEntry(SettingsRoutes.IDENTITIES) }.getOrNull() }
                val list: IdentitiesViewModel? = parent?.let { androidx.lifecycle.viewmodel.compose.viewModel(it, factory = androidx.lifecycle.viewmodel.viewModelFactory { initializer { IdentitiesViewModel(settingsSource) } }) }
                val row = if (id == 0L) null else list?.state?.value?.items?.firstOrNull { it.id == id }
                IdentityEditScreen(settingsSource, row, onBack = { nav.popBackStack() }, onSaved = { r -> list?.changed(r) }, onDeleted = { i -> list?.removed(i) })
            }
            composable(ACCOUNTS) {
                val scope = rememberCoroutineScope()
                ModifyDomainsScreen(rows, onBack = { nav.popBackStack() }, onAttach = { nav.navigate(ATTACH) }, onSwitch = { graph.switchTo(it) },
                    onDetach = { bd -> scope.launch { graph.detach(bd) } })
            }
            composable(ATTACH) {
                AttachScreen(defaultBaseDomain = "", onBack = { nav.popBackStack() }, onConnect = { target -> nav.navigate(connectRoute(target)) })
            }
            composable("$ACCOUNTS/connect/{bd}?u={u}") { entry ->
                val bd = entry.arguments?.getString("bd") ?: ""
                val u = entry.arguments?.getString("u")?.takeIf { it.isNotBlank() }
                ConnectScreen(graph, ConnectTarget(bd, u), onBack = { nav.popBackStack() }, onDone = { nav.popBackStack(ACCOUNTS, inclusive = false) })
            }
            composable("about") { AboutScreen(graph, acct, onBack = { nav.popBackStack() }) }
            // contacts and calendar (0.7.0): each account's own copy and waiting changes (Pim)
            val inviteIcon: (@Composable () -> Unit)? = invites?.let { m -> { hearth.android.core.ui.InviteAction(m) } }
            if (index.hasCalendar) calendarGraph(nav, { Pim.calendar(context, acct) }, invites = inviteIcon)
            if (index.hasContacts) contactsGraph(nav, { Pim.contacts(context, acct) }, invites = inviteIcon, onMail = { address ->
                if (index.hasMail) nav.navigate(MailRoutes.compose(ComposeSeed(to = address)))
                else runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_SENDTO, Uri.parse("mailto:" + Uri.encode(address)))) }
            }, startUpload = { hearth.android.app.ContactsUploadWorker.start(context, acct.baseDomain) }, stopUpload = { hearth.android.app.ContactsUploadWorker.stop(context, acct.baseDomain) })
        }
        }
        }
    }
}
