package hearth.android.app.home

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hearth.android.app.BuildConfig
import hearth.android.app.HearthGraph
import hearth.android.core.api.Suite
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.KeyValueRow
import hearth.android.core.ui.ListRow
import hearth.android.core.ui.SectionLabel
import hearth.android.core.ui.formatBytes
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(graph: HearthGraph, onAbout: () -> Unit) {
    val session = graph.sessions.session
    val account by graph.account.collectAsStateWithLifecycle()
    val index by graph.index.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmSignOut by remember { mutableStateOf(false) }
    val suite = session?.let { Suite.of(it.baseDomain) }
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))

    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionLabel("Account")
            KeyValueRow("Suite", session?.baseDomain ?: "")
            KeyValueRow("Address", account?.email ?: session?.email ?: "(known after the first call)")
            account?.displayName?.let { KeyValueRow("Name", it) }
            account?.usage?.get("mail")?.bytes?.let { KeyValueRow("Mailbox", formatBytes(it) + (account?.limits?.get("mail")?.limitMb?.let { l -> " of ${formatBytes(l * 1024 * 1024)}" } ?: "")) }
            account?.usage?.get("drive")?.bytes?.let { KeyValueRow("Drive", formatBytes(it) + (account?.limits?.get("drive")?.limitMb?.let { l -> " of ${formatBytes(l * 1024 * 1024)}" } ?: "")) }
            index.hearthd?.let { KeyValueRow("hearthd", it) }
            KeyValueRow("This app may", session?.tokens?.scope?.replace("offline_access", "stay connected") ?: "")
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionLabel("Checking for new mail")
            ListRow("Every 15 minutes", subtitle = "Background checks and notifications come with the next release; for now pull the list to refresh.")

            SectionLabel("On the web")
            suite?.let { s ->
                ListRow("Your account page", subtitle = "Connected apps, the second factor, blocked addresses, sessions.", modifier = Modifier.clickable { open(s.accountBase.toString()) })
                ListRow("The API reference", subtitle = s.referenceUrl, modifier = Modifier.clickable { open(s.referenceUrl) })
            }
            ListRow("About ${graph.appName}", subtitle = "Version ${BuildConfig.VERSION_NAME}, licence, source", modifier = Modifier.clickable(onClick = onAbout))

            if (!graph.tokensEncrypted) Text("This device's Keystore refused: the tokens are kept in plain app storage.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(16.dp))

            OutlinedButton(onClick = { confirmSignOut = true }, modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Sign out", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (confirmSignOut) ConfirmDialog("Sign out?", "The app's tokens are revoked at ${session?.baseDomain} and forgotten here. Nothing of your mail, files or notes is on this phone except what you downloaded.", "Sign out",
        onConfirm = { confirmSignOut = false; scope.launch { graph.signOut() } }, onDismiss = { confirmSignOut = false }, destructive = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(graph: HearthGraph, onBack: () -> Unit) {
    val context = LocalContext.current
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    Scaffold(topBar = { TopAppBar(title = { Text("About") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            KeyValueRow(graph.appName, "version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            KeyValueRow("Package", graph.applicationId)
            KeyValueRow("Licence", "GNU AGPL 3.0")
            ListRow("Source code", subtitle = BuildConfig.HEARTH_SOURCE_URL, modifier = Modifier.clickable { open(BuildConfig.HEARTH_SOURCE_URL) })
            ListRow("Licence text", subtitle = "gnu.org/licenses/agpl-3.0", modifier = Modifier.clickable { open("https://www.gnu.org/licenses/agpl-3.0.html") })
            graph.sessions.session?.let { s ->
                val suite = Suite.of(s.baseDomain)
                ListRow("Your suite's API reference", subtitle = suite.referenceUrl, modifier = Modifier.clickable { open(suite.referenceUrl) })
            }
            Text("A client of a Hearth suite's API: mail, drive and notes as you, signed in through the suite's own login. No analytics, no crash reporting, nothing leaves your phone but the calls to your suite.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
    }
}
