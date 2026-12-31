package hearth.android.app.home

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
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
import hearth.android.app.Settings
import hearth.android.app.lock.lockUnavailableReason
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import hearth.android.core.api.Suite
import hearth.android.app.AccountGraph
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.KeyValueRow
import hearth.android.core.ui.ListRow
import hearth.android.core.ui.SectionLabel
import hearth.android.app.ThemeChoice
import androidx.compose.ui.platform.testTag
import hearth.android.core.ui.formatBytes
import hearth.android.core.api.hasBlocks
import hearth.android.core.api.hasIdentityRows
import hearth.android.core.api.hasAiConsents
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(graph: HearthGraph, acct: AccountGraph, onAbout: () -> Unit, onModifyDomains: () -> Unit = {}, invites: hearth.android.core.ui.InviteBoxModel? = null, onOpen: (String) -> Unit = {}) {
    val session = acct.session
    val account by acct.account.collectAsStateWithLifecycle()
    val index by acct.index.collectAsStateWithLifecycle()
    val attached by graph.accounts.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var confirmSignOut by remember { mutableStateOf(false) }
    val settings by graph.settings.state.collectAsStateWithLifecycle()
    var cacheSize by remember { mutableStateOf(acct.cache.sizeBytes()) }
    var cleared by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    val suite = session?.let { Suite.of(it.baseDomain) }
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    // a fresh count of the space each time Settings opens (the account answer is otherwise the one read at start)
    androidx.compose.runtime.LaunchedEffect(acct.baseDomain) { acct.refreshAccount() }
    var folderDialog by remember { mutableStateOf(false) }
    var sendersDialog by remember { mutableStateOf(false) }
    var remoteDialog by remember { mutableStateOf(false) }
    var remotePolicy by remember { mutableStateOf(acct.mailPrefs.remotePolicy()) }
    var showAs by remember { mutableStateOf(acct.mailPrefs.showAs()) }
    var showAsMenu by remember { mutableStateOf(false) }
    var sendersCount by remember { mutableStateOf(acct.mailPrefs.imageSenders().size) }
    var attachmentFolder by remember(acct.baseDomain) { mutableStateOf(acct.mailPrefs.attachmentFolder()) }
    var swipeDialog by remember { mutableStateOf(false) }
    var swipeRight by remember { mutableStateOf(acct.mailPrefs.swipeRight()) }
    var swipeLeft by remember { mutableStateOf(acct.mailPrefs.swipeLeft()) }
    // 0.15.0: the phone's own address book as recipient suggestions, asked for READ_CONTACTS only when switched on
    var contactsRefused by remember { mutableStateOf(false) }
    val contactsPermission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { ok ->
        contactsRefused = !ok
        graph.settings.update { it.copy(suggestPhoneContacts = ok) }
    }

    Scaffold(topBar = { TopAppBar(title = { Text("Settings") }, actions = { invites?.let { hearth.android.core.ui.InviteAction(it) } }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            SectionLabel("Account")
            KeyValueRow("Suite", session?.baseDomain ?: "")
            KeyValueRow("Address", account?.email ?: session?.email ?: "(known after the first call)")
            account?.displayName?.let { KeyValueRow("Name", it) }
            // an older suite's account answer has no `space`: its usage and limits, as before
            if (account?.space == null) {
                account?.usage?.get("mail")?.bytes?.let { KeyValueRow("Mailbox", formatBytes(it) + (account?.limits?.get("mail")?.limitMb?.let { l -> " of ${formatBytes(l * 1024 * 1024)}" } ?: "")) }
                account?.usage?.get("drive")?.bytes?.let { KeyValueRow("Drive", formatBytes(it) + (account?.limits?.get("drive")?.limitMb?.let { l -> " of ${formatBytes(l * 1024 * 1024)}" } ?: "")) }
            }
            index.hearthd?.let { KeyValueRow("hearthd", it) }
            KeyValueRow("This app may", session?.tokens?.scope?.replace("offline_access", "stay connected") ?: "")
            account?.space?.takeIf { it.mail != null || it.drive != null }?.let { sp ->
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
                SectionLabel("Your space")
                SpaceSection(sp)
            }
            ListRow("Hearth Domains", subtitle = "${attached.size} attached: ${attached.joinToString(", ") { it.baseDomain }}. Attach another or detach one.", modifier = Modifier.clickable(onClick = onModifyDomains).testTag("settings-domains"))
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            // the account's own settings, in the app (0.8.0); each only where the suite lists its abilities
            if (index.hasBlocks || index.hasIdentityRows || index.hasAiConsents) {
                SectionLabel("Mail and privacy")
                if (index.hasIdentityRows) ListRow("Identities", subtitle = "Every From line you write with: name, organization, reply-to, Bcc, signature, the default.", modifier = Modifier.clickable { onOpen(SettingsRoutes.IDENTITIES) }.testTag("settings-identities"))
                if (index.hasBlocks) ListRow("Blocked addresses", subtitle = "Your addresses whose mail is refused; block or unblock one.", modifier = Modifier.clickable { onOpen(SettingsRoutes.BLOCKED) }.testTag("settings-blocked"))
                if (index.hasAiConsents) ListRow("AI approvals", subtitle = "What may be sent to the suite's AI service, and your agreement to each use.", modifier = Modifier.clickable { onOpen(SettingsRoutes.AI) }.testTag("settings-ai"))
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }

            if (index.hasMail) {
                SectionLabel("Mail on this phone")
                if (index.hasDrive) ListRow("Attachment folder: $attachmentFolder", subtitle = "Where Save to Drive puts a mail's attachments in your drive (made when missing; a name already there gets a number).",
                    modifier = Modifier.clickable { folderDialog = true }.testTag("settings-attachment-folder"))
                ListRow("Swipe actions: right ${swipeRight.label.lowercase()}, left ${swipeLeft.label.lowercase()}", subtitle = "What a swipe on a message in the list does. Stop part way to be asked; swipe across to do it at once (with Undo).",
                    modifier = Modifier.clickable { swipeDialog = true }.testTag("settings-swipe"))
                // 0.13.0: Roundcube's "Allow remote resources (images, styles)" and its trusted senders
                ListRow("Remote content: ${remotePolicy.label.lowercase()}", subtitle = "When remote images, styles and fonts load without asking (they tell the sender you opened the mail).",
                    modifier = Modifier.clickable { remoteDialog = true }.testTag("settings-remote"))
                ListRow(if (sendersCount == 0) "Trusted senders: none yet" else "Trusted senders: $sendersCount",
                    subtitle = "Senders whose remote content loads (\"Always allow from\" on a mail adds one). Tap to review or remove them.",
                    modifier = Modifier.clickable(enabled = sendersCount > 0) { sendersDialog = true }.testTag("settings-trusted"))
                SwitchRow("Suggest from my phone's contacts", checked = settings.suggestPhoneContacts && hearth.android.app.OsContactsRecipients.granted(context),
                    subtitle = if (contactsRefused) "Android refused access to your contacts. Allow it in the phone's settings for this app, then switch this on again."
                        else "To, Cc and Bcc also suggest addresses from this phone's address book (Google, Samsung, SIM). They are matched on this phone only and never sent to the server.",
                    onChange = { on ->
                        if (!on) { contactsRefused = false; graph.settings.update { it.copy(suggestPhoneContacts = false) } }
                        else if (hearth.android.app.OsContactsRecipients.granted(context)) { contactsRefused = false; graph.settings.update { it.copy(suggestPhoneContacts = true) } }
                        else contactsPermission.launch(android.Manifest.permission.READ_CONTACTS)
                    }, tag = "settings-suggest-phone")
                Box { ListRow("Show messages as: ${showAs.label}", subtitle = "HTML as the sender made it, or its plain text. Each message has a switch too.",
                        modifier = Modifier.clickable { showAsMenu = true }.testTag("settings-showas"))
                    DropdownMenu(expanded = showAsMenu, onDismissRequest = { showAsMenu = false }) {
                        hearth.android.feature.mail.ShowAs.entries.forEach { v -> DropdownMenuItem(text = { Text(v.label) }, onClick = { showAsMenu = false; acct.mailPrefs.setShowAs(v); showAs = acct.mailPrefs.showAs() }) }
                    } }
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            }

            SectionLabel("Look")
            var themeMenu by remember { mutableStateOf(false) }
            Box { ListRow("Theme: ${settings.theme.label}", subtitle = "Dark, Light, or as the phone is set.", modifier = Modifier.clickable { themeMenu = true }.testTag("theme-row"))
                DropdownMenu(expanded = themeMenu, onDismissRequest = { themeMenu = false }) {
                    ThemeChoice.entries.forEach { t -> DropdownMenuItem(text = { Text(t.label) }, onClick = { themeMenu = false; graph.settings.update { it.copy(theme = t) } }) }
                } }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionLabel("Checking for new mail")
            var pollMenu by remember { mutableStateOf(false) }
            Box { ListRow(Settings.pollLabel(settings.pollMinutes), subtitle = if (settings.pollMinutes > 0) "The app asks ${if (attached.size > 1) "each attached suite" else session?.baseDomain} for new mail in the background and notifies you of each new message." else "No background checks; pull the list to refresh.", modifier = Modifier.clickable { pollMenu = true })
                DropdownMenu(expanded = pollMenu, onDismissRequest = { pollMenu = false }) {
                    Settings.POLL_CHOICES.forEach { m -> DropdownMenuItem(text = { Text(Settings.pollLabel(m)) }, onClick = { pollMenu = false; graph.settings.update { it.copy(pollMinutes = m) }; graph.settingsChanged() }) }
                } }
            SwitchRow("Notify me of new mail", checked = settings.notifyNewMail, enabled = settings.pollMinutes > 0, onChange = { on -> graph.settings.update { it.copy(notifyNewMail = on) } })
            ListRow("Check now", subtitle = "One check right away.", modifier = Modifier.clickable { graph.jobs.pollNow(); checked = true })
            if (checked) Text("Checking in the background; new messages are notified.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionLabel("Lock")
            val lockReason = lockUnavailableReason(context)
            SwitchRow("Lock the app", checked = settings.lockEnabled && lockReason == null, enabled = lockReason == null,
                subtitle = lockReason ?: "Your fingerprint, face or the phone's screen lock is asked when the app opens and after ${settings.lockAfterSeconds / 60} minutes in the background.",
                onChange = { on -> graph.settings.update { it.copy(lockEnabled = on) }; graph.settingsChanged() })
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionLabel("On this phone")
            ListRow("Cached lists of ${session?.baseDomain ?: "this account"}", subtitle = "The newest headers of each folder, your notes and the drive's listings, ${formatBytes(cacheSize)} on this phone, so the lists open at once. Tap to clear.",
                modifier = Modifier.clickable { scope.launch { acct.cache.clear(); cacheSize = acct.cache.sizeBytes(); cleared = true } })
            if (cleared) Text("Cleared. The lists fill again from the suite.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)

            SectionLabel("On the web")
            suite?.let { s ->
                ListRow("Your account page", subtitle = "Connected apps, the second factor, sessions, tokens.", modifier = Modifier.clickable { open(s.accountBase.toString()) })
                ListRow("The API reference", subtitle = s.referenceUrl, modifier = Modifier.clickable { open(s.referenceUrl) })
            }
            ListRow("About ${graph.appName}", subtitle = "Version ${BuildConfig.VERSION_NAME}, licence, source", modifier = Modifier.clickable(onClick = onAbout))

            if (!graph.tokensEncrypted) Text("This device's Keystore refused: the tokens are kept in plain app storage.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(16.dp))

            OutlinedButton(onClick = { confirmSignOut = true }, modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text(if (attached.size > 1) "Sign out of ${session?.baseDomain}" else "Sign out", color = MaterialTheme.colorScheme.error) }
        }
    }
    if (folderDialog) AttachmentFolderDialog(acct, current = attachmentFolder, onDone = { p -> if (p != null) { acct.mailPrefs.setAttachmentFolder(p); attachmentFolder = acct.mailPrefs.attachmentFolder() }; folderDialog = false })
    if (swipeDialog) SwipeActionsDialog(swipeRight, swipeLeft, onDone = { r, l -> if (r != null && l != null) { acct.mailPrefs.setSwipe(r, l); swipeRight = acct.mailPrefs.swipeRight(); swipeLeft = acct.mailPrefs.swipeLeft() }; swipeDialog = false })
    if (sendersDialog) ImageSendersDialog(acct.mailPrefs, onDone = { sendersDialog = false; sendersCount = acct.mailPrefs.imageSenders().size })
    if (remoteDialog) RemoteContentDialog(remotePolicy, onDone = { p -> if (p != null) { acct.mailPrefs.setRemotePolicy(p); remotePolicy = acct.mailPrefs.remotePolicy() }; remoteDialog = false })
    if (confirmSignOut) ConfirmDialog("Sign out?", "The app's tokens are revoked at ${session?.baseDomain} and forgotten here, with this account's copy of the lists and its outbox. Nothing of your mail, files or notes is on this phone except what you downloaded.", "Sign out",
        onConfirm = { confirmSignOut = false; scope.launch { graph.detach(acct.baseDomain) } }, onDismiss = { confirmSignOut = false }, destructive = true)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen(graph: HearthGraph, acct: AccountGraph, onBack: () -> Unit) {
    val context = LocalContext.current
    fun open(url: String) = context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    Scaffold(topBar = { TopAppBar(title = { Text("About") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState())) {
            KeyValueRow(graph.appName, "version ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
            KeyValueRow("Package", graph.applicationId)
            KeyValueRow("Licence", "GNU AGPL 3.0")
            ListRow("Source code", subtitle = BuildConfig.HEARTH_SOURCE_URL, modifier = Modifier.clickable { open(BuildConfig.HEARTH_SOURCE_URL) })
            ListRow("Licence text", subtitle = "gnu.org/licenses/agpl-3.0", modifier = Modifier.clickable { open("https://www.gnu.org/licenses/agpl-3.0.html") })
            acct.session?.let { s ->
                val suite = Suite.of(s.baseDomain)
                ListRow("Your suite's API reference", subtitle = suite.referenceUrl, modifier = Modifier.clickable { open(suite.referenceUrl) })
            }
            Text("A client of a Hearth suite's API: mail, drive and notes as you, signed in through the suite's own login. No analytics, no crash reporting, nothing leaves your phone but the calls to your suite.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
        }
    }
}


/** A row with a switch at its end. */
@Composable
fun SwitchRow(title: String, checked: Boolean, onChange: (Boolean) -> Unit, subtitle: String? = null, enabled: Boolean = true, tag: String? = null) {
    Column(if (tag != null) Modifier.testTag(tag) else Modifier) {
        Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { onChange(!checked) }.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}


/**
 * The attachment folder (0.9.0): a path in the drive typed (folders under folders with "/"), or one of the drive's
 * top folders picked; "Email Attachments" back with Default.
 */
@Composable
fun AttachmentFolderDialog(acct: AccountGraph, current: String, onDone: (String?) -> Unit) {
    var text by remember { mutableStateOf(current) }
    var folders by remember { mutableStateOf<List<String>?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) { folders = runCatching { acct.drive.list(null).items.filter { it.isDir }.map { it.name } }.getOrDefault(emptyList()) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Attachment folder") },
        text = {
            Column {
                androidx.compose.material3.OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true, label = { Text("Folder in your drive") }, modifier = Modifier.fillMaxWidth().testTag("attachment-folder-field"))
                Text("Made when missing. Use / for a folder inside another.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                val list = folders
                if (list == null) Text("Asking the drive for its folders", style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(top = 8.dp))
                else if (list.isNotEmpty()) {
                    Text("Or pick one:", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp))
                    Column(Modifier.height(220.dp).verticalScroll(rememberScrollState())) { list.take(30).forEach { f -> androidx.compose.material3.TextButton(onClick = { text = f }) { Text(f, maxLines = 1) } } }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onDone(text) }, modifier = Modifier.testTag("attachment-folder-save")) { Text("Save") } },
        dismissButton = { Row { androidx.compose.material3.TextButton(onClick = { onDone(hearth.android.feature.mail.MailPrefs.DEFAULT_ATTACHMENT_FOLDER) }) { Text("Default") }; androidx.compose.material3.TextButton(onClick = { onDone(null) }) { Text("Cancel") } } },
    )
}

/** The trusted senders: their remote content loads without asking; each can be taken off. */
@Composable
fun ImageSendersDialog(prefs: hearth.android.app.MailPrefsStore, onDone: () -> Unit) {
    var list by remember { mutableStateOf(prefs.imageSenders()) }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDone,
        title = { Text("Trusted senders") },
        text = {
            Column(Modifier.height(300.dp).verticalScroll(rememberScrollState())) {
                if (list.isEmpty()) Text("No sender yet: \"Always allow from <sender>\" on a mail adds one.")
                list.forEach { a -> Row(verticalAlignment = Alignment.CenterVertically) { Text(a, modifier = Modifier.weight(1f), maxLines = 1); androidx.compose.material3.TextButton(onClick = { prefs.forgetImages(a); list = prefs.imageSenders() }, modifier = Modifier.testTag("trusted-remove-$a")) { Text("Remove") } } }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = onDone) { Text("Done") } },
    )
}

/**
 * Swipe actions (0.12.0): what a swipe to the right and to the left does on a row of the mail list -- Archive, Trash,
 * Read / unread, Star / unstar or nothing. The phone's choice, the same for every attached account. Defaults: right
 * Archive, left Trash (as on iOS).
 */
@Composable
fun SwipeActionsDialog(right: hearth.android.feature.mail.SwipeKind, left: hearth.android.feature.mail.SwipeKind, onDone: (hearth.android.feature.mail.SwipeKind?, hearth.android.feature.mail.SwipeKind?) -> Unit) {
    var r by remember { mutableStateOf(right) }
    var l by remember { mutableStateOf(left) }
    @Composable
    fun Choices(title: String, value: hearth.android.feature.mail.SwipeKind, tag: String, onPick: (hearth.android.feature.mail.SwipeKind) -> Unit) {
        Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
        hearth.android.feature.mail.SwipeKind.entries.forEach { k ->
            Row(Modifier.fillMaxWidth().clickable { onPick(k) }.testTag("$tag-${k.key}"), verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.RadioButton(selected = value == k, onClick = { onPick(k) })
                Text(k.label)
            }
        }
    }
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null, null) },
        title = { Text("Swipe actions") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Choices("Swipe right", r, "swipe-right") { r = it }
                Choices("Swipe left", l, "swipe-left") { l = it }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onDone(r, l) }, modifier = Modifier.testTag("swipe-save")) { Text("Save") } },
        dismissButton = { Row { androidx.compose.material3.TextButton(onClick = { onDone(hearth.android.feature.mail.SwipeKind.ARCHIVE, hearth.android.feature.mail.SwipeKind.TRASH) }) { Text("Default") }; androidx.compose.material3.TextButton(onClick = { onDone(null, null) }) { Text("Cancel") } } },
    )
}

/**
 * Remote content (0.13.0, Roundcube's four levels): never; from my contacts (the suite's contacts, and the trusted
 * senders); from trusted senders (the default; empty at first, so the same as never); always.
 */
@Composable
fun RemoteContentDialog(current: hearth.android.feature.mail.RemotePolicy, onDone: (hearth.android.feature.mail.RemotePolicy?) -> Unit) {
    var pick by remember { mutableStateOf(current) }
    val about = mapOf(
        hearth.android.feature.mail.RemotePolicy.NEVER to "Every mail asks.",
        hearth.android.feature.mail.RemotePolicy.CONTACTS to "Senders in your contacts, and your trusted senders.",
        hearth.android.feature.mail.RemotePolicy.TRUSTED to "Only senders you chose with \"Always allow from\".",
        hearth.android.feature.mail.RemotePolicy.ALWAYS to "Every mail: senders learn when you open their mail.",
    )
    androidx.compose.material3.AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Remote content") },
        text = {
            Column {
                hearth.android.feature.mail.RemotePolicy.entries.forEach { p ->
                    Row(Modifier.fillMaxWidth().clickable { pick = p }.padding(vertical = 2.dp).testTag("remote-${p.key}"), verticalAlignment = Alignment.CenterVertically) {
                        androidx.compose.material3.RadioButton(selected = pick == p, onClick = { pick = p })
                        Column { Text(p.label); Text(about[p].orEmpty(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        },
        confirmButton = { androidx.compose.material3.TextButton(onClick = { onDone(pick) }, modifier = Modifier.testTag("remote-save")) { Text("Save") } },
        dismissButton = { androidx.compose.material3.TextButton(onClick = { onDone(null) }) { Text("Cancel") } },
    )
}
