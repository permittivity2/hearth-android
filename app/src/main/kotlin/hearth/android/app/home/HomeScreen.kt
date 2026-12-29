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
import hearth.android.feature.chat.ChatScreen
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

private data class Tab(val route: String, val label: String, val icon: ImageVector)

private const val DRIVE_PICK = "drive/pick"
private const val ACCOUNTS = "accounts"
private const val ATTACH = "accounts/attach"
private fun connectRoute(t: ConnectTarget) = "$ACCOUNTS/connect/${t.baseDomain}?u=${Uri.encode(t.email ?: "")}"

/** Home: the bottom bar with the tabs the suite's index allows, each a nested graph. */
@Composable
fun HomeScreen(graph: HearthGraph, acct: AccountGraph, openUri: (String, String?) -> Unit, open: OpenMessage? = null, onOpenTaken: () -> Unit = {},
               link: ConnectTarget? = null, onLinkTaken: () -> Unit = {}) {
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
        else -> HomeTabs(graph, acct, index, openUri, open, onOpenTaken, link, onLinkTaken)
    }
}

@Composable
private fun HomeTabs(graph: HearthGraph, acct: AccountGraph, index: AbilityIndex, openUri: (String, String?) -> Unit, open: OpenMessage?, onOpenTaken: () -> Unit,
                     link: ConnectTarget?, onLinkTaken: () -> Unit) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val rows = rememberAccountRows(graph)
    val accountControl: @Composable (Modifier) -> Unit = { m -> AccountSwitcher(rows, onSwitch = { graph.switchTo(it) }, onModify = { nav.navigate(ACCOUNTS) }, modifier = m) }
    // a connect link opened while signed in: attach that suite too
    LaunchedEffect(link) { if (link != null) { nav.navigate(connectRoute(link)); onLinkTaken() } }
    // a notification's message: straight to it
    LaunchedEffect(open) { if (open != null && index.hasMail) { nav.navigate(MailRoutes.message(open.mailbox, open.uid)); onOpenTaken() } }
    // the active account's invite box (hearthd 0.113.0); a suite without the abilities shows none
    val invites = if (index.hasInvites) acct.invites else null
    val tabs = buildList {
        if (index.hasMail) add(Tab(MailRoutes.LIST, "Mail", Icons.Default.Email))
        if (index.hasCalendar) add(Tab(CalendarRoutes.HOME, "Calendar", Icons.Default.CalendarMonth))
        if (index.hasContacts) add(Tab(ContactsRoutes.LIST, "Contacts", Icons.Default.Contacts))
        if (index.hasDrive) add(Tab("drive", "Drive", Icons.Default.Folder))
        if (index.hasNotes) add(Tab(NotesRoutes.LIST, "Notes", Icons.AutoMirrored.Filled.Note))
        if (index.hasSearch) add(Tab("search", "Search", Icons.Default.Search))
        add(Tab("chat", "Chat", Icons.AutoMirrored.Filled.Chat))
        add(Tab("settings", "Settings", Icons.Default.Settings))
    }
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    fun isOn(tab: Tab) = current?.hierarchy?.any { it.route?.substringBefore('/')?.substringBefore('?') == tab.route.substringBefore('/') } == true
    fun go(tab: Tab) = nav.navigate(tab.route) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
    // a phone shows five tabs and More (the rest) once the suite offers more than six; a tablet shows them all in a rail
    val wide = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    val (primary, more) = if (wide || tabs.size <= 6) tabs to emptyList() else tabs.take(5) to tabs.drop(5)
    Scaffold(
        bottomBar = {
            if (!wide) NavigationBar {
                primary.forEach { tab -> NavigationBarItem(selected = isOn(tab), onClick = { go(tab) }, icon = { Icon(tab.icon, contentDescription = tab.label) }, label = { Text(tab.label, maxLines = 1) }) }
                if (more.isNotEmpty()) {
                    var open by remember { mutableStateOf(false) }
                    val on = more.firstOrNull { isOn(it) }
                    NavigationBarItem(selected = on != null, onClick = { open = true }, label = { Text(on?.label ?: "More", maxLines = 1) }, icon = {
                        androidx.compose.foundation.layout.Box {
                            Icon(on?.icon ?: Icons.Default.MoreHoriz, contentDescription = "More")
                            androidx.compose.material3.DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                                more.forEach { tab -> androidx.compose.material3.DropdownMenuItem(text = { Text(tab.label) }, leadingIcon = { Icon(tab.icon, null) }, onClick = { open = false; go(tab) }) }
                            }
                        }
                    })
                }
            }
        },
    ) { padding ->
        androidx.compose.foundation.layout.Row(Modifier.padding(padding).consumeWindowInsets(padding)) {
        if (wide) androidx.compose.material3.NavigationRail {
            tabs.forEach { tab -> androidx.compose.material3.NavigationRailItem(selected = isOn(tab), onClick = { go(tab) }, icon = { Icon(tab.icon, contentDescription = tab.label) }, label = { Text(tab.label, maxLines = 1) }) }
        }
        NavHost(nav, startDestination = tabs.first().route, modifier = Modifier.weight(1f)) {
            if (index.hasMail) mailGraph(nav, acct.mail, graph.downloader, openUri, enqueueSend = { graph.jobs.runOutbox() }, driveFilePickerRoute = if (index.hasDrive) DRIVE_PICK else null, accountControl = accountControl, invites = invites,
                onViewAttachment = { mailbox, uid, a -> nav.navigate("mail/attachment/${Uri.encode(mailbox)}/$uid/${a.index}?name=${Uri.encode(a.name ?: "")}&type=${Uri.encode(a.type ?: "")}") })
            if (index.hasDrive) {
                composable("drive") { DriveScreen(acct.drive, graph.downloader, onOpenFile = openUri, invites = invites, onQuickView = { item -> nav.navigate("drive/view/${item.id}?name=${Uri.encode(item.name)}&kind=${Uri.encode(item.kind ?: "")}") }) }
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
                        is SearchTarget.Folder -> if (index.hasDrive) nav.navigate("drive/folder/${t.id}?name=${Uri.encode(t.name)}")
                        is SearchTarget.File -> if (index.hasDrive) {
                            val item = DriveItem(id = t.id, name = t.name)
                            if (quickViewKind(t.name, null, DriveRepository.mimeOf(item)) != null) nav.navigate("drive/view/${t.id}?name=${Uri.encode(t.name)}&kind=")
                            else scope.launch { runCatching { acct.drive.download(item, graph.downloader) }.onSuccess { f -> openUri(f.uri, f.mimeType) } }
                        }
                        is SearchTarget.Event -> if (index.hasCalendar) nav.navigate(CalendarRoutes.event(t.calendar, t.file, null)) else t.url?.let { u -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))) } }
                        is SearchTarget.Contact -> if (index.hasContacts) nav.navigate(ContactsRoutes.contact(t.uid)) else t.url?.let { u -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(u))) } }
                        is SearchTarget.Web -> runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(t.url))) }
                    }
                }, invites = invites)
            }
            composable("chat") { ChatScreen(invites = invites) }
            composable("settings") { SettingsScreen(graph, acct, onAbout = { nav.navigate("about") }, onModifyDomains = { nav.navigate(ACCOUNTS) }, invites = invites) }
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
            })
        }
        }
    }
}
