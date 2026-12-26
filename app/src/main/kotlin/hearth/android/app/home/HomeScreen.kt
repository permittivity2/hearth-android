package hearth.android.app.home

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Chat
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Settings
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
import hearth.android.app.HearthGraph
import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.userMessage
import hearth.android.core.auth.StoredSession
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.feature.chat.ChatScreen
import hearth.android.feature.drive.DriveScreen
import hearth.android.feature.mail.MailRoutes
import hearth.android.feature.mail.mailGraph
import hearth.android.feature.notes.NotesRoutes
import hearth.android.feature.notes.notesGraph
import kotlinx.coroutines.launch

private data class Tab(val route: String, val label: String, val icon: ImageVector)

/** Home: the bottom bar with the tabs the suite's index allows, each a nested graph. */
@Composable
fun HomeScreen(graph: HearthGraph, session: StoredSession, openUri: (String, String?) -> Unit) {
    val index by graph.index.collectAsStateWithLifecycle()
    var loading by remember { mutableStateOf(index.abilities.isEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(session.baseDomain) {
        if (index.abilities.isEmpty()) {
            loading = true
            runCatching { graph.loadIndex() }.onFailure { error = it.userMessage() }
            loading = false
        }
        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    when {
        loading -> LoadingBox(label = "Asking ${session.baseDomain} what it offers")
        index.abilities.isEmpty() -> Column(Modifier.fillMaxSize()) {
            ErrorBanner(error ?: "the suite listed no abilities", onRetry = { scope.launch { loading = true; runCatching { graph.loadIndex() }.onFailure { error = it.userMessage() }; loading = false } })
            EmptyState("Could not read ${session.baseDomain}'s abilities", detail = "The sign-in may have been revoked, or the suite is down.")
            Button(onClick = { scope.launch { graph.signOut() } }, modifier = Modifier.padding(24.dp)) { Text("Sign out") }
        }
        else -> HomeTabs(graph, index, openUri)
    }
}

@Composable
private fun HomeTabs(graph: HearthGraph, index: AbilityIndex, openUri: (String, String?) -> Unit) {
    val nav = rememberNavController()
    val tabs = buildList {
        if (index.hasMail) add(Tab(MailRoutes.LIST, "Mail", Icons.Default.Email))
        if (index.hasDrive) add(Tab("drive", "Drive", Icons.Default.Folder))
        if (index.hasNotes) add(Tab(NotesRoutes.LIST, "Notes", Icons.AutoMirrored.Filled.Note))
        if (index.hasChat) add(Tab("chat", "Chat", Icons.AutoMirrored.Filled.Chat))
        add(Tab("settings", "Settings", Icons.Default.Settings))
    }
    val backStack by nav.currentBackStackEntryAsState()
    val current = backStack?.destination
    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEach { tab ->
                    val selected = current?.hierarchy?.any { it.route?.substringBefore('/')?.substringBefore('?') == tab.route.substringBefore('/') } == true
                    NavigationBarItem(selected = selected, onClick = {
                        nav.navigate(tab.route) { popUpTo(nav.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true }
                    }, icon = { Icon(tab.icon, contentDescription = tab.label) }, label = { Text(tab.label) })
                }
            }
        },
    ) { padding ->
        NavHost(nav, startDestination = tabs.first().route, modifier = Modifier.padding(padding)) {
            if (index.hasMail) mailGraph(nav, graph.mail, graph.downloader, openUri)
            if (index.hasDrive) composable("drive") { DriveScreen(graph.drive, graph.downloader, onOpenFile = openUri) }
            if (index.hasNotes) notesGraph(nav, graph.notes)
            if (index.hasChat) composable("chat") { ChatScreen(graph.chat) }
            composable("settings") { SettingsScreen(graph, onAbout = { nav.navigate("about") }) }
            composable("about") { AboutScreen(graph, onBack = { nav.popBackStack() }) }
        }
    }
}
