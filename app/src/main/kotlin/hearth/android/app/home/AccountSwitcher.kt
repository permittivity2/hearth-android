package hearth.android.app.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material3.Badge
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import hearth.android.app.AccountLabel
import hearth.android.app.AccountRow
import hearth.android.app.ConnectTarget
import hearth.android.app.HearthGraph
import hearth.android.app.UnreadSummary
import hearth.android.app.onboarding.OnboardingScreen
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.SectionLabel
import kotlinx.coroutines.flow.combine

/** Every attached account with its address and INBOX unread, as they change. */
@Composable
fun rememberAccountRows(graph: HearthGraph): List<AccountRow> {
    val accounts by graph.accounts.collectAsState()
    val active by graph.active.collectAsState()
    val flow = remember(accounts) {
        combine(accounts.map { a -> combine(a.address, a.unread) { address, unread -> Triple(a.baseDomain, address, unread) } }) { it.toList() }
    }
    val values by flow.collectAsState(initial = accounts.map { Triple(it.baseDomain, it.address.value, null as Long?) })
    return UnreadSummary.rows(values.map { it.first to it.second }, values.associate { it.first to it.third }, active?.baseDomain)
}

/**
 * The control right of the folder's name: the active account (shortened to the room there is), a drop-down arrow, and
 * in red the unread of the other accounts (none when 0). The menu lists every account with its unread, the active one
 * checked, and "Modify Hearth Domains" last.
 */
@Composable
fun AccountSwitcher(rows: List<AccountRow>, onSwitch: (String) -> Unit, onModify: () -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val active = rows.firstOrNull { it.active } ?: rows.firstOrNull()
    val others = UnreadSummary.othersTotal(rows)
    Box(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { open = true }.testTag("account-switcher")
            .semantics { contentDescription = "Accounts: ${active?.address ?: ""}" + if (others > 0) ", $others unread in the others" else "" }) {
            BoxWithConstraints(Modifier.weight(1f, fill = false)) {
                val style = MaterialTheme.typography.labelLarge
                val measurer = rememberTextMeasurer()
                val room = constraints.maxWidth
                val label = remember(active?.address, room) {
                    AccountLabel.fit(active?.address ?: "") { s -> measurer.measure(s, style, maxLines = 1, softWrap = false).size.width <= room }
                }
                Text(label, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.testTag("account-label"))
            }
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            UnreadSummary.badge(others)?.let { n ->
                Badge(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError, modifier = Modifier.testTag("others-unread")) { Text(n) }
            }
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            rows.forEach { r ->
                DropdownMenuItem(
                    text = { Text(r.address, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { if (r.active) Icon(Icons.Default.Check, contentDescription = "Active") else Spacer(Modifier.size(24.dp)) },
                    trailingIcon = { UnreadSummary.badge(r.unread)?.let { Badge { Text(it) } } },
                    onClick = { open = false; if (!r.active) onSwitch(r.baseDomain) },
                    modifier = Modifier.testTag("account-${r.baseDomain}"),
                )
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Modify Hearth Domains") }, leadingIcon = { Icon(Icons.Default.Dns, contentDescription = null) },
                onClick = { open = false; onModify() }, modifier = Modifier.testTag("modify-domains"))
        }
    }
}

/** Attach another suite, or detach one: the suite's own data is never touched, only what this phone keeps. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModifyDomainsScreen(rows: List<AccountRow>, onBack: () -> Unit, onAttach: () -> Unit, onSwitch: (String) -> Unit, onDetach: (String) -> Unit) {
    var confirm by remember { mutableStateOf<AccountRow?>(null) }
    Scaffold(topBar = { TopAppBar(title = { Text("Hearth Domains") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionLabel("Attached")
            rows.forEach { r ->
                Row(Modifier.fillMaxWidth().clickable { onSwitch(r.baseDomain) }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("attached-${r.baseDomain}"), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(r.address, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(r.baseDomain + (if (r.active) ", on the screen" else "") + (UnreadSummary.badge(r.unread)?.let { ", $it unread" } ?: ""),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    OutlinedButton(onClick = { confirm = r }, modifier = Modifier.testTag("detach-${r.baseDomain}")) { Text("Detach", color = MaterialTheme.colorScheme.error) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            Spacer(Modifier.width(1.dp).padding(8.dp))
            Row(Modifier.fillMaxWidth().clickable(onClick = onAttach).padding(16.dp).testTag("attach"), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(16.dp))
                Column {
                    Text("Attach another domain", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    Text("Sign in to another Hearth suite; each keeps its own mail, files and notes in this app.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text("Detaching forgets an account on this phone only: its tokens (revoked at its login), its copy of the lists, its outbox, its notifications and its chat on this phone (the messages kept here go with it). Nothing on the suite changes.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
    }
    confirm?.let { r ->
        ConfirmDialog("Detach ${r.baseDomain}?",
            "This phone forgets ${r.address}: its tokens are revoked at login.${r.baseDomain}, and its copy of the lists, its unsent messages, its notifications and its chat on this phone (with the chat messages kept here) are removed. Your mail, files and notes on ${r.baseDomain} stay as they are.",
            "Detach", onConfirm = { confirm = null; onDetach(r.baseDomain) }, onDismiss = { confirm = null }, destructive = true)
    }
}

/** The first run's three ways in (QR, connect link, typed suite), under a bar with Back: attaching another suite. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AttachScreen(defaultBaseDomain: String, onBack: () -> Unit, onConnect: (ConnectTarget) -> Unit) {
    Scaffold(topBar = { TopAppBar(title = { Text("Attach a domain") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { padding ->
        Box(Modifier.padding(padding)) { OnboardingScreen(defaultBaseDomain = defaultBaseDomain, onConnect = onConnect) }
    }
}
