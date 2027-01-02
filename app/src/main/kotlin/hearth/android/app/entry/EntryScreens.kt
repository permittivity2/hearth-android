package hearth.android.app.entry

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxHeight
import kotlinx.coroutines.delay

/** The four kinds as chips; choosing one starts the draft over. */
@Composable
fun KindChooser(draft: EntryDraft, onChange: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("What kind of code?", style = MaterialTheme.typography.labelLarge)
        // an even 2 x 2 of equal buttons
        EntryKind.entries.chunked(2).forEach { pair ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                pair.forEach { k ->
                    FilterChip(selected = draft.kind == k, onClick = { if (draft.kind != k) { draft.kind = k; draft.clear(); onChange() } },
                        label = { Text(k.label, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) },
                        modifier = Modifier.weight(1f).height(56.dp).testTag("kind-${k.key}"))
                }
            }
        }
        Text(if (draft.kind.pictures) "Pick ${EntryRules.MIN} to ${EntryRules.MAX_PICTURES} pictures, in an order you will remember." else "${EntryRules.MIN} to ${EntryRules.MAX_TEXT} characters.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * Making a code: the kind, the code, the same again, then [onSave] with what was chosen. Used for the first code, a changed
 * one and the new one after "Forgot it". [intro] says why it is being asked.
 */
@Composable
fun EntrySetup(title: String, intro: String, onSave: (EntryKind, String, List<String>) -> Unit, onCancel: (() -> Unit)?, saveLabel: String = "Save the Entry Code") {
    val draft = remember { EntryDraft() }
    val again = remember { EntryDraft() }
    var step by remember { mutableStateOf(1) }
    var error by remember { mutableStateOf<String?>(null) }
    fun next() {
        val why = draft.problem()
        if (why != null) { error = why; return }
        error = null; again.kind = draft.kind; again.clear(); step = 2
    }
    fun save() {
        if (!draft.sameAs(again)) { error = "The two are not the same. Try the second one again, or go back."; return }
        onSave(draft.kind, draft.text, draft.picks.toList())
    }
    Surface(Modifier.fillMaxSize().testTag("entry-setup"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(intro, style = MaterialTheme.typography.bodyMedium)
            if (step == 1) {
                KindChooser(draft) { error = null }
                DraftEntry(draft, tag = "entry", onDone = ::next)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("entry-error")) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::next, modifier = Modifier.testTag("entry-next")) { Text("Next") }
                    onCancel?.let { OutlinedButton(onClick = it, modifier = Modifier.testTag("entry-cancel")) { Text("Cancel") } }
                }
            } else {
                Text("Now the same again.", style = MaterialTheme.typography.titleMedium)
                DraftEntry(again, tag = "again", onDone = ::save)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("entry-error")) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = ::save, modifier = Modifier.testTag("entry-save")) { Text(saveLabel) }
                    OutlinedButton(onClick = { step = 1; error = null; again.clear() }, modifier = Modifier.testTag("entry-back")) { Text("Back") }
                }
            }
        }
    }
}

/** The one-time offer after sign-in (and once after an update that removed the old lock). */
@Composable
fun EntryOffer(oldLockWasOn: Boolean, onSet: () -> Unit, onNotNow: () -> Unit) {
    Surface(Modifier.fillMaxSize().testTag("entry-offer"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(16.dp))
            Text("Lock the app with an Entry Code?", style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Spacer(Modifier.height(12.dp))
            Text(
                (if (oldLockWasOn) "The fingerprint and face lock is gone from this app. " else "") +
                    "An Entry Code is a short code or a few pictures that opens this app, and nothing else does. " +
                    "It is asked after a time away and after the phone restarts. You can set it up or remove it later in Settings.",
                textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(24.dp))
            Button(onClick = onSet, modifier = Modifier.testTag("offer-set")) { Text("Set an Entry Code") }
            TextButton(onClick = onNotNow, modifier = Modifier.testTag("offer-later")) { Text("Not now") }
        }
    }
}

private enum class GateStep { ENTER, FORGOT, SIGN_IN, NEW_CODE }

/**
 * The screen over everything while the app is locked. Only this shows until the right code is given (or the person signs in
 * again through [signIn] and chooses a new one). [vault] holds the code and the wait; [onOpened] opens the app.
 * [signIn] is the app's own OAuth sign-in screen (a slot, so the tests can put a mock in its place).
 */
@Composable
fun EntryGate(
    vault: EntryVault, appName: String, realmName: String?, suite: String?,
    onOpened: () -> Unit,
    signIn: @Composable (onDone: () -> Unit, onCancel: () -> Unit) -> Unit,
) {
    var step by remember { mutableStateOf(GateStep.ENTER) }
    when (step) {
        GateStep.SIGN_IN -> signIn({ step = GateStep.NEW_CODE }, { step = GateStep.FORGOT })
        GateStep.NEW_CODE -> EntrySetup("Choose a new Entry Code", "You are signed in again. Nothing was lost. Choose the code that opens this app from now on.",
            onSave = { k, t, p -> vault.set(k, t, p); onOpened() }, onCancel = null, saveLabel = "Save and open")
        else -> GateEnter(vault, appName, realmName, suite, onOpened, forgot = step == GateStep.FORGOT, onForgot = { step = GateStep.FORGOT }, onBack = { step = GateStep.ENTER }, onSignIn = { step = GateStep.SIGN_IN })
    }
}

@Composable
private fun GateEnter(vault: EntryVault, appName: String, realmName: String?, suite: String?, onOpened: () -> Unit, forgot: Boolean, onForgot: () -> Unit, onBack: () -> Unit, onSignIn: () -> Unit) {
    val kind = vault.kind() ?: EntryKind.TEXT
    val draft = remember { EntryDraft(kind) }
    var remaining by remember { mutableStateOf(vault.remainingMillis()) }
    var message by remember { mutableStateOf<String?>(null) }
    // the countdown: read again each second from the stored wait (which survives a kill), never from a timer of its own
    LaunchedEffect(Unit) {
        while (true) {
            remaining = vault.remainingMillis()
            if (remaining <= 0 && message?.startsWith("Try again in") == true) message = null
            delay(500)
        }
    }
    fun open() {
        when (val r = vault.check(draft.kind, draft.text, draft.picks.toList())) {
            EntryResult.Opened -> { draft.clear(); onOpened() }
            is EntryResult.Waiting -> { remaining = r.remainingMillis }
            is EntryResult.Wrong -> {
                draft.clear(); remaining = vault.remainingMillis()
                message = if (r.waitMillis > 0) null else "That is not the code." + if (r.triesLeft > 0) " ${r.triesLeft} more ${if (r.triesLeft == 1) "try" else "tries"} before a wait." else ""
            }
            EntryResult.NoCode -> onOpened()
        }
    }
    Surface(Modifier.fillMaxSize().testTag("lock-screen"), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(12.dp))
            Text(realmName?.takeIf { it.isNotBlank() } ?: appName, style = MaterialTheme.typography.headlineSmall)
            suite?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            Spacer(Modifier.height(16.dp))
            if (forgot) {
                Text("Sign in again with your password (and second factor) and you can choose a new Entry Code. Nothing is lost, and the app does not need to be installed again.",
                    textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(16.dp))
                Button(onClick = onSignIn, modifier = Modifier.testTag("forgot-signin")) { Text("Sign in again") }
                TextButton(onClick = onBack, modifier = Modifier.testTag("forgot-back")) { Text("Back") }
            } else {
                Text("Enter your Entry Code", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                if (remaining > 0) {
                    Text("Try again in ${WrongCodeWait.say(remaining)}", color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.testTag("entry-wait"))
                } else {
                    DraftEntry(draft, tag = "gate", onDone = ::open)
                    message?.let { Text(it, color = MaterialTheme.colorScheme.error, textAlign = TextAlign.Center, modifier = Modifier.testTag("entry-wrong")) }
                    Spacer(Modifier.height(8.dp))
                    Button(onClick = ::open, modifier = Modifier.testTag("entry-open")) { Text("Open") }
                }
                TextButton(onClick = onForgot, modifier = Modifier.testTag("entry-forgot")) { Text("Forgot it?") }
            }
        }
    }
}

/** The entry timeout's editor: quick buttons and a box taking `90` or `2d4h5m`. */
@Composable
fun TimeoutEditor(currentMinutes: Long, maxMinutes: Long, onChoose: (Long) -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Ask for the code again after being away: ${EntryTimeout.say(currentMinutes)}", modifier = Modifier.testTag("timeout-current"))
        @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            EntryTimeout.PRESETS.filter { it.second <= maxMinutes }.forEach { (label, m) ->
                FilterChip(selected = currentMinutes == m, onClick = { error = null; text = ""; onChoose(m) }, label = { Text(label) }, modifier = Modifier.testTag("timeout-$m"))
            }
        }
        OutlinedTextField(value = text, onValueChange = { text = it; error = null }, singleLine = true, label = { Text("Or type a length: 90, 2h30m, 1d, 2d4h5m") },
            isError = error != null, supportingText = { Text(error ?: "Most: ${EntryTimeout.say(maxMinutes)}. Units: w d h m.") },
            modifier = Modifier.fillMaxWidth().testTag("timeout-input"))
        OutlinedButton(onClick = {
            when (val r = EntryTimeout.parse(text, maxMinutes)) {
                is EntryTimeout.Parsed.Ok -> { error = null; onChoose(r.minutes); text = "" }
                is EntryTimeout.Parsed.Bad -> error = r.why
            }
        }, modifier = Modifier.testTag("timeout-set")) { Text("Use this length") }
    }
}

/**
 * Settings > Entry Code. On or off (off asks for the code), change the code, the entry timeout, where the hidden lock is,
 * and what "Forgot it" does. [maxMinutes] and [defaultMinutes] are the realm's.
 */
@Composable
fun EntryCodeSettings(vault: EntryVault, defaultMinutes: Long, maxMinutes: Long, modifier: Modifier = Modifier, onChanged: () -> Unit = {}) {
    val enabled by vault.enabled.collectAsStateWithLifecycleCompat()
    var mode by remember { mutableStateOf("main") }          // main | verify-off | verify-change | setup
    var timeout by remember { mutableStateOf(vault.effectiveTimeoutMinutes(defaultMinutes, maxMinutes)) }
    if (mode == "setup") {
        EntrySetup("Entry Code", if (enabled) "Choose the new code." else "Choose the code that will open this app. Nothing else will.",
            onSave = { k, t, p -> vault.set(k, t, p); mode = "main"; onChanged() }, onCancel = { mode = "main" })
        return
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp).testTag("entry-settings"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Entry Code", style = MaterialTheme.typography.bodyLarge)
                Text(if (enabled) "On: ${vault.kind()?.label?.lowercase() ?: ""}. Nothing else opens the app." else "Off. Anyone who opens the phone can open the app.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { on -> mode = if (on) "setup" else "verify-off" }, modifier = Modifier.testTag("entry-switch"))
        }
        if (mode.startsWith("verify")) {
            VerifyBox(vault, if (mode == "verify-off") "Type your Entry Code to turn it off." else "Type your current Entry Code first.",
                onRight = { if (mode == "verify-off") { vault.clear(); onChanged(); mode = "main" } else mode = "setup" }, onCancel = { mode = "main" })
        }
        if (enabled && !mode.startsWith("verify")) {
            OutlinedButton(onClick = { mode = "verify-change" }, modifier = Modifier.padding(horizontal = 16.dp).testTag("entry-change")) { Text("Change the code or its kind") }
            TimeoutEditor(timeout, maxMinutes) { m -> vault.setTimeoutMinutes(m); timeout = vault.effectiveTimeoutMinutes(defaultMinutes, maxMinutes); onChanged() }
        }
        Text("Press and hold the name at the top to lock the app at once.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp).testTag("entry-hidden-sentence"))
        Text("Forgot it? On the lock screen choose Forgot it, sign in again with your password and second factor, and pick a new code. Nothing is lost.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        Text("The Entry Code is a gate for this app on this phone. It is not encryption, and the phone's own lock is the phone's business.", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
    }
}

@Composable
private fun VerifyBox(vault: EntryVault, prompt: String, onRight: () -> Unit, onCancel: () -> Unit) {
    val draft = remember { EntryDraft(vault.kind() ?: EntryKind.TEXT) }
    var remaining by remember { mutableStateOf(vault.remainingMillis()) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { while (true) { remaining = vault.remainingMillis(); delay(500) } }
    fun go() {
        when (val r = vault.check(draft.kind, draft.text, draft.picks.toList())) {
            EntryResult.Opened -> onRight()
            is EntryResult.Waiting -> remaining = r.remainingMillis
            is EntryResult.Wrong -> { draft.clear(); remaining = vault.remainingMillis(); message = "That is not the code." }
            EntryResult.NoCode -> onRight()
        }
    }
    Column(Modifier.padding(horizontal = 16.dp).testTag("entry-verify"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(prompt)
        if (remaining > 0) Text("Try again in ${WrongCodeWait.say(remaining)}", color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("entry-wait"))
        else {
            DraftEntry(draft, tag = "verify", onDone = ::go)
            message?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("entry-wrong")) }
            Button(onClick = ::go, modifier = Modifier.testTag("verify-go")) { Text("Continue") }
        }
        TextButton(onClick = onCancel, modifier = Modifier.testTag("verify-cancel")) { Text("Cancel") }
    }
}

@Composable
private fun <T> kotlinx.coroutines.flow.StateFlow<T>.collectAsStateWithLifecycleCompat() = this.collectAsState()

/** The Settings page: a bar titled "Entry Code" and [EntryCodeSettings] under it. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun EntryCodeScreen(vault: EntryVault, defaultMinutes: Long, maxMinutes: Long, onBack: () -> Unit, onChanged: () -> Unit) {
    androidx.compose.material3.Scaffold(topBar = {
        androidx.compose.material3.TopAppBar(title = { Text("Entry Code") }, navigationIcon = {
            androidx.compose.material3.IconButton(onClick = onBack) { Icon(androidx.compose.material.icons.Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        })
    }) { padding ->
        androidx.compose.foundation.layout.Box(Modifier.padding(padding).fillMaxSize()) {
            EntryCodeSettings(vault, defaultMinutes, maxMinutes, Modifier, onChanged)
        }
    }
}
