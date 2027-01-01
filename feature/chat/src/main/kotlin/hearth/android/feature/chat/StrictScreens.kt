package hearth.android.feature.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.silverliningsllc.hearth.chat.core.Passcode
import kotlinx.coroutines.launch

/** The first screen's words: large, in the order they were made, one tap to hide them; hidden they are dots and are not read out. */
@Composable
fun WordsDisplay(words: List<String>, shown: Boolean, onToggle: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.fillMaxWidth().testTag("words-block").semantics { if (!shown) contentDescription = "The four words are hidden" }) {
            words.forEachIndexed { i, w ->
                Text(if (shown) w else "••••••", fontSize = 28.sp, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("word-$i"))
            }
        }
        TextButton(onClick = onToggle, modifier = Modifier.testTag("words-toggle")) { Text(if (shown) StrictCopy.HIDE else StrictCopy.SHOW) }
    }
}

/** Step 1 (deck strict.1.*): the four words, Save to password manager, Print recovery sheet, "I saved them". */
@Composable
fun WordsPanel(setup: StrictSetup, address: String, onSaved: () -> Unit) {
    val activity = LocalContext.current.findActivity()
    val actions = LocalRecoveryActions.current
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf(true) }
    var said by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(StrictCopy.S1_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }.testTag("strict-1-title"))
        Text(StrictCopy.S1_BODY, modifier = Modifier.testTag("strict-1-body"))
        WordsDisplay(setup.words, shown) { shown = !shown }
        OutlinedButton(modifier = Modifier.fillMaxWidth().testTag("save-words"), onClick = {
            val a = activity ?: return@OutlinedButton
            scope.launch {
                said = when (actions.save(a, address, setup.line)) {
                    SaveResult.SAVED -> StrictCopy.SAVED_OK
                    SaveResult.COPIED -> StrictCopy.SAVE_FALLBACK
                    SaveResult.CANCELLED -> null
                }
            }
        }) { Text(StrictCopy.S1_SAVE) }
        OutlinedButton(modifier = Modifier.fillMaxWidth().testTag("print-sheet"), onClick = {
            val a = activity ?: return@OutlinedButton
            actions.print(a, CoreFacts.sheet(setup.words, address, SheetContent.date()))
        }) { Text(StrictCopy.S1_PRINT) }
        said?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("save-said").semantics { liveRegion = LiveRegionMode.Polite }) }
        Button(modifier = Modifier.fillMaxWidth().testTag("words-saved"), onClick = { setup.saved(); onSaved() }) { Text(StrictCopy.S1_NEXT) }
    }
}

/** Step 2 (deck strict.2.*): type them once. The wrong words never say which one is wrong. */
@Composable
fun ConfirmPanel(setup: StrictSetup, busy: Boolean, outside: String?, onBack: () -> Unit, onConfirmed: () -> Unit) {
    var typed by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(StrictCopy.S2_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }.testTag("strict-2-title"))
        Text(StrictCopy.S2_BODY)
        SecretField(typed, { typed = it; error = null }, "Your four words", false, show, "confirm-words")
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { show = !show }) {
            androidx.compose.material3.Checkbox(checked = show, onCheckedChange = { show = it }); Text("Show what I type")
        }
        (error ?: outside)?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("confirm-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("confirm-go"), onClick = {
            val wrong = setup.confirm(typed)
            if (wrong != null) { error = wrong; typed = "" } else onConfirmed()
        }) {
            if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Setting up (a few seconds)…") } else Text("Continue")
        }
        TextButton(enabled = !busy, onClick = onBack, modifier = Modifier.testTag("look-again")) { Text("Look at the words again") }
    }
}

/**
 * First use (deck 9.1): three steps, Hearth's four words; "More options" hides the lock's timing, the erase rule, the
 * phone's name and -- only there -- the 10-animal grid instead of words. PIN and the 7 to 9 animal grid are gone.
 */
@Composable
fun SetupScreen(session: ChatSession, existing: Boolean) {
    val scope = rememberCoroutineScope()
    val setup = remember(session) { session.draft ?: StrictSetup(CoreFacts.generateWords(), CoreFacts::normaliseWords).also { session.draft = it } }
    var step by remember(setup) { mutableStateOf(setup.step) }
    var window by remember { mutableStateOf("every-open") }
    var wipe by remember { mutableIntStateOf(0) }
    var label by remember { mutableStateOf(session.defaultLabel) }
    var ackExisting by remember { mutableStateOf(false) }
    var more by remember { mutableStateOf(false) }
    var animals by remember { mutableStateOf(false) }
    val animalState = remember { PasscodeEntryState(PasscodeType.ANIMALS, confirm = true) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    fun go(p: Passcode) {
        if (existing && !ackExisting) { error = "Tick the box about your other chat device first."; return }
        busy = true; error = null
        scope.launch { try { session.create(p, windowOf(window), wipe.toUInt(), label) } catch (e: Throwable) { error = e.chatWords(); busy = false } }
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-setup"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (existing) WarningCard {
            Text("Your account already has chat on another browser or app. Linking a new device to it comes in a later version: setting up here makes a new chat identity, and the people you chat with will see your safety number change. Your other chat devices are removed from your account: they stop getting messages, and what they hold cannot be read here.")
            CheckRow(ackExisting, { ackExisting = it }, "I understand: start a new chat identity here", "ack-existing")
        }
        if (animals) {
            Text(StrictCopy.S1_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            Text("These ${Passcodes.range(CoreFacts.rules.minAnimals, CoreFacts.rules.maxAnimals)} animals, in this order, are the only key to your chats. Hearth cannot reset them.")
            PasscodeEntry(animalState)
            animalState.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("setup-go"), onClick = {
                val p = animalState.read()
                p.exceptionOrNull()?.let { error = it.message; if (it.message?.startsWith("The second pick") == true) animalState.reset(); return@Button }
                go(p.getOrThrow())
            }) { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Start chat") }
        } else if (step == SetupStep.WORDS) {
            WordsPanel(setup, session.address()) { step = setup.step }
        } else {
            ConfirmPanel(setup, busy, error, onBack = { setup.lookAgain(); step = setup.step; error = null }) { go(Passcode.Words(setup.line)) }
        }
        if (!busy) TextButton(onClick = { more = !more }, modifier = Modifier.testTag("more-options")) { Text("More options") }
        if (more && !busy) {
            Text("Use", style = MaterialTheme.typography.titleSmall)
            listOf(false to "Four words (recommended)", true to "${Passcodes.range(CoreFacts.rules.minAnimals, CoreFacts.rules.maxAnimals)} animals from a grid").forEach { (a, words) ->
                Row(Modifier.fillMaxWidth().selectable(selected = animals == a, role = Role.RadioButton) { animals = a; error = null }.padding(vertical = 2.dp).testTag(if (a) "opt-animals" else "opt-words"), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = animals == a, onClick = null); Text(words, Modifier.padding(start = 8.dp))
                }
            }
            WindowChooser(window) { window = it }
            WipeChooser(wipe) { wipe = it }
            androidx.compose.material3.OutlinedTextField(label, { label = it.take(60) }, label = { Text("Name of this phone (the people you chat with see it as one of your devices)") }, singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag("device-label"))
        }
        if (animals) error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("setup-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
        else if (step == SetupStep.WORDS) error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("setup-error")) }
    }
}

/** Step 3 (deck strict.3.*): shown once after the store is made; the chat opens from here. */
@Composable
fun ChatReadyScreen(onOpen: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-ready"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(StrictCopy.S3_TITLE, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(StrictCopy.S3_BODY)
        Button(onClick = onOpen, modifier = Modifier.fillMaxWidth().testTag("ready-open")) { Text("Open chat") }
    }
}

/** The reset screen (deck 9.5): one sentence, one button. The store and this phone's key are already erased when it shows. */
@Composable
fun ResetScreen(session: ChatSession) {
    val scope = rememberCoroutineScope()
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-reset"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(ResetWords.BODY, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() }.testTag("reset-body"))
        Button(onClick = { scope.launch { session.acceptReset() } }, modifier = Modifier.fillMaxWidth().testTag("reset-go")) { Text(ResetWords.BUTTON) }
    }
}
