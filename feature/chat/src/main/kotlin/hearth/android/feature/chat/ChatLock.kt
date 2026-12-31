package hearth.android.feature.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.silverliningsllc.hearth.chat.core.ChatException
import com.silverliningsllc.hearth.chat.core.Passcode
import com.silverliningsllc.hearth.chat.core.PasscodeKind
import com.silverliningsllc.hearth.chat.core.UnlockWindow
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.Normalizer

/** The core's numbers and names, read once (cheap native calls; the store enforces them anyway). */
object CoreFacts {
    val rules: Rules by lazy {
        runCatching { com.silverliningsllc.hearth.chat.core.passcodeRules().let { Rules(it.minPinDigits.toInt(), it.minPassphraseChars.toInt(), it.minAnimals.toInt(), it.maxAnimals.toInt(), it.freeAttempts.toInt(), it.minWipeAfter.toInt()) } }
            .getOrDefault(Rules.PHONE)
    }
    val animals: List<String> by lazy { runCatching { com.silverliningsllc.hearth.chat.core.animalNames() }.getOrDefault(ANIMAL_ICONS.keys.toList()) }
    val alphaNotice: String by lazy { runCatching { com.silverliningsllc.hearth.chat.core.alphaNotice() }.getOrDefault(AlphaPage.NOTICE_FALLBACK) }
    val alphaLink: String by lazy { runCatching { com.silverliningsllc.hearth.chat.core.alphaLink() }.getOrDefault(AlphaPage.LINK_FALLBACK) }
    val version: String by lazy { runCatching { com.silverliningsllc.hearth.chat.core.coreVersion() }.getOrDefault("?") }
    fun strengthBits(p: Passcode): Double = runCatching { com.silverliningsllc.hearth.chat.core.passcodeStrength(p) }.getOrDefault(0.0)
}

fun PasscodeKind.type(): PasscodeType = when (this) { PasscodeKind.PIN -> PasscodeType.PIN; PasscodeKind.PASSPHRASE -> PasscodeType.PASSPHRASE; PasscodeKind.ANIMALS -> PasscodeType.ANIMALS }
fun UnlockWindow.key(): String = when (this) { UnlockWindow.EVERY_OPEN -> "every-open"; UnlockWindow.DAILY -> "daily"; UnlockWindow.WEEKLY -> "weekly" }
fun windowOf(key: String): UnlockWindow = when (key) { "daily" -> UnlockWindow.DAILY; "weekly" -> UnlockWindow.WEEKLY; else -> UnlockWindow.EVERY_OPEN }

/** One passcode being typed or picked: the kind, the text (and its confirmation), the animals (and theirs). */
class PasscodeEntryState(type: PasscodeType, val confirm: Boolean) {
    var type by mutableStateOf(type)
    var text by mutableStateOf("")
    var text2 by mutableStateOf("")
    var show by mutableStateOf(false)
    val picks = mutableStateListOf<String>()
    /** Confirming animals: the first round, kept while the second is picked on a newly shuffled grid. */
    var firstRound by mutableStateOf<List<String>?>(null)
    var error by mutableStateOf<String?>(null)

    fun reset() { text = ""; text2 = ""; picks.clear(); firstRound = null }

    fun problem(rules: Rules = CoreFacts.rules): String? = Passcodes.problem(type, text, firstRound ?: picks.toList(), rules, CoreFacts.animals)

    /** The passcode for the core, or the words of what is still wrong. */
    fun read(rules: Rules = CoreFacts.rules): Result<Passcode> {
        if (type == PasscodeType.ANIMALS && confirm && firstRound == null) return Result.failure(ChatProblem("Pick your animals, then confirm them."))
        problem(rules)?.let { return Result.failure(ChatProblem(it)) }
        if (confirm) when (type) {
            PasscodeType.ANIMALS -> if (firstRound != picks.toList()) return Result.failure(ChatProblem("The second pick was not the same animals in the same order. Pick them again."))
            else -> if (text != text2) return Result.failure(ChatProblem("The two ${if (type == PasscodeType.PIN) "PINs" else "passphrases"} are not the same."))
        }
        return Result.success(passcode())
    }

    fun passcode(): Passcode = when (type) {
        PasscodeType.PIN -> Passcode.Pin(text.trim())
        PasscodeType.PASSPHRASE -> Passcode.Passphrase(Normalizer.normalize(text, Normalizer.Form.NFC))
        PasscodeType.ANIMALS -> Passcode.Animals(Passcodes.indexes(firstRound ?: picks.toList(), CoreFacts.animals))
    }
}

/**
 * The animal grid: the 24 animals shuffled every time it is shown (and again when chat comes back from the background),
 * each tile its drawing and its name; picked in order, no repeats, up to [max]. Hidden -- not drawn at all -- while the
 * window has lost focus (the notification shade, Recents, another app over it); the window itself is FLAG_SECURE.
 */
@Composable
fun AnimalGrid(picks: MutableList<String>, max: Int, legend: String, modifier: Modifier = Modifier, shuffleKey: Any = Unit) {
    val focused = LocalWindowInfo.current.isWindowFocused
    var order by remember(shuffleKey) { mutableStateOf(Passcodes.shuffle(CoreFacts.animals.size)) }
    var wasHidden by remember { mutableStateOf(false) }
    LaunchedEffect(focused) {
        if (!focused) wasHidden = true
        else if (wasHidden) { order = Passcodes.shuffle(CoreFacts.animals.size); wasHidden = false }
    }
    var said by remember { mutableStateOf("") }
    // like a masked PIN: only the count shows, unless the person asks to see the picks ("Show my picks", off)
    var show by remember { mutableStateOf(false) }
    val min = CoreFacts.rules.minAnimals
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(legend, style = MaterialTheme.typography.bodyMedium)
        Text(Passcodes.picksLine(picks, show && focused, min, max), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("animal-picks"))
        Row(Modifier.clickable { show = !show }.testTag("show-picks"), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = show, onCheckedChange = { show = it }); Text("Show my picks")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { if (picks.isNotEmpty()) { picks.removeAt(picks.lastIndex); said = "Removed the last animal" } }, enabled = picks.isNotEmpty()) { Text("Undo last") }
            TextButton(onClick = { picks.clear(); said = "Cleared" }, enabled = picks.isNotEmpty()) { Text("Clear") }
        }
        Text(said, style = MaterialTheme.typography.labelSmall, modifier = Modifier.height(1.dp).semantics { liveRegion = LiveRegionMode.Polite })
        if (!focused) {
            Box(Modifier.fillMaxWidth().height(320.dp).background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp)).testTag("animal-veil"), contentAlignment = Alignment.Center) {
                Text("Hidden while chat is not in front", style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            }
        } else BoxWithConstraints(Modifier.fillMaxWidth().testTag("animal-grid")) {
            val cols = maxOf(4, (maxWidth / 84.dp).toInt()).coerceAtMost(8)
            val tile = (maxWidth - 6.dp * (cols - 1)) / cols
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                order.map { CoreFacts.animals[it] }.chunked(cols).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { name ->
                            val taken = name in picks
                            val full = picks.size >= max
                            val enabled = !taken && !full
                            Column(
                                Modifier.width(tile)
                                    .border(BorderStroke(if (taken) 3.dp else 1.dp, if (taken) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(8.dp))
                                    .clickable(enabled = enabled, role = Role.Button) {
                                        picks.add(name)
                                        said = if (show) "${animalLabel(name)}, ${Passcodes.countWords(picks.size, min, max)}" else Passcodes.countWords(picks.size, min, max)
                                    }
                                    .padding(4.dp)
                                    .testTag("animal-$name")
                                    .semantics(mergeDescendants = true) {
                                        contentDescription = animalLabel(name)
                                        // TalkBack names a pick (and its place) only while "Show my picks" is on
                                        if (taken && show) stateDescription = "picked, number ${picks.indexOf(name) + 1}"
                                    },
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Box(contentAlignment = Alignment.TopEnd) {
                                    AnimalPicture(name, size = minOf(tile - 8.dp, 64.dp), modifier = if (taken) Modifier.blur(0.dp) else Modifier)
                                    // a plain mark on a picked tile; its place in the order only with "Show my picks"
                                    if (taken) Text(if (show) "${picks.indexOf(name) + 1}" else "✓", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.background(MaterialTheme.colorScheme.primary, RoundedCornerShape(50)).padding(horizontal = 6.dp).clearAndSetSemantics {})
                                }
                                Text(animalLabel(name), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center, maxLines = 2,
                                    color = if (enabled || taken) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** A PIN or passphrase field: masked, no autocorrect, no suggestions (and no keyboard learning: [NoPersonalizedLearning]). */
@Composable
fun SecretField(value: String, onChange: (String) -> Unit, label: String, pin: Boolean, show: Boolean, tag: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = { v -> onChange(if (pin) v.filter { it.isDigit() } else v) }, label = { Text(label) }, singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password, autoCorrectEnabled = false),
        modifier = modifier.fillMaxWidth().testTag(tag),
    )
}

/** The entry of one passcode (with its confirmation when [PasscodeEntryState.confirm]). */
@Composable
fun PasscodeEntry(state: PasscodeEntryState, max: Int = CoreFacts.rules.maxAnimals) {
    when (state.type) {
        PasscodeType.ANIMALS -> {
            if (!state.confirm) {
                AnimalGrid(state.picks, max, "Pick your ${CoreFacts.rules.minAnimals} to $max animals in order. The grid is shuffled every time.")
            } else if (state.firstRound == null) {
                AnimalGrid(state.picks, max, "Pick ${CoreFacts.rules.minAnimals} to $max animals, in an order you will remember.", shuffleKey = "first")
                OutlinedButton(onClick = {
                    val why = Passcodes.problem(PasscodeType.ANIMALS, "", state.picks.toList(), CoreFacts.rules, CoreFacts.animals)
                    if (why != null) state.error = why else { state.firstRound = state.picks.toList(); state.picks.clear(); state.error = null }
                }, modifier = Modifier.testTag("animals-next")) { Text("Next: confirm them") }
            } else {
                AnimalGrid(state.picks, max, "Now pick the same animals again, in the same order (the grid is shuffled).", shuffleKey = "second")
                TextButton(onClick = { state.reset() }) { Text("Start the animals over") }
            }
        }
        else -> {
            val pin = state.type == PasscodeType.PIN
            SecretField(state.text, { state.text = it }, if (pin) "PIN" else "Passphrase", pin, state.show, "passcode-1")
            if (state.confirm) SecretField(state.text2, { state.text2 = it }, if (pin) "The same PIN again" else "The same passphrase again", pin, state.show, "passcode-2")
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { state.show = !state.show }) {
                Checkbox(checked = state.show, onCheckedChange = { state.show = it }); Text("Show what I type")
            }
        }
    }
}

/** The strength line under a new passcode: the core's estimate in words, and what is still missing. */
@Composable
fun StrengthLine(state: PasscodeEntryState) {
    val has = if (state.type == PasscodeType.ANIMALS) (state.firstRound ?: state.picks).isNotEmpty() else state.text.isNotEmpty()
    val (name, hint) = Passcodes.words(state.type, CoreFacts.rules)
    if (!has) { Text("$hint.", style = MaterialTheme.typography.bodySmall); return }
    val bits = remember(state.type, state.text, state.picks.toList(), state.firstRound) { CoreFacts.strengthBits(state.passcode()) }
    val words = Passcodes.strength(bits)
    val why = state.problem()
    Column(Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        LinearProgressIndicator(progress = { (bits / 60.0).coerceIn(0.05, 1.0).toFloat() }, modifier = Modifier.fillMaxWidth().height(6.dp),
            color = when (words) { "weak" -> MaterialTheme.colorScheme.error; "fair" -> MaterialTheme.colorScheme.tertiary; else -> MaterialTheme.colorScheme.primary })
        Text("Strength: $words (about ${bits.toInt()} bits). " + (why ?: "Long enough."), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("strength"))
        if (false) Text(name)
    }
}

@Composable
fun KindChooser(state: PasscodeEntryState) {
    Text("Kind of passcode", style = MaterialTheme.typography.titleSmall)
    PasscodeType.entries.forEach { t ->
        val (name, hint) = Passcodes.words(t, CoreFacts.rules)
        Row(Modifier.fillMaxWidth().selectable(selected = state.type == t, role = Role.RadioButton) { if (state.type != t) { state.type = t; state.reset(); state.error = null } }.padding(vertical = 4.dp).testTag("kind-${t.name.lowercase()}"),
            verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = state.type == t, onClick = null)
            Column(Modifier.padding(start = 8.dp)) { Text(name, fontWeight = FontWeight.SemiBold); Text(hint, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
fun WindowChooser(window: String, onChange: (String) -> Unit) {
    Text("Ask for the passcode", style = MaterialTheme.typography.titleSmall)
    LockWords.WINDOWS.forEach { (k, words) ->
        Row(Modifier.fillMaxWidth().selectable(selected = window == k, role = Role.RadioButton) { onChange(k) }.padding(vertical = 2.dp).testTag("window-$k"), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = window == k, onClick = null); Text(words, Modifier.padding(start = 8.dp))
        }
    }
    Text("Always after the phone restarts, whatever you choose here.", style = MaterialTheme.typography.bodySmall)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WipeChooser(wipe: Int, onChange: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val options = LockWords.WIPES.filter { it.first == 0 || it.first >= CoreFacts.rules.minWipeAfter }
    ExposedDropdownMenuBox(expanded = open, onExpandedChange = { open = it }) {
        OutlinedTextField(value = options.firstOrNull { it.first == wipe }?.second ?: options[0].second, onValueChange = {}, readOnly = true,
            label = { Text("Erase chat on this phone after wrong passcodes") }, trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = open) },
            modifier = Modifier.fillMaxWidth().menuAnchor(MenuAnchorType.PrimaryNotEditable).testTag("wipe"))
        ExposedDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            options.forEach { (n, words) -> DropdownMenuItem(text = { Text(words) }, onClick = { onChange(n); open = false }) }
        }
    }
}

@Composable
fun WarningCard(content: @Composable () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer, contentColor = MaterialTheme.colorScheme.onErrorContainer), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(12.dp)) {
            Icon(Icons.Default.Warning, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
            Column { content() }
        }
    }
}

@Composable
fun InfoCard(text: String, modifier: Modifier = Modifier) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer), modifier = modifier.fillMaxWidth()) {
        Text(text, Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
fun CheckRow(checked: Boolean, onChange: (Boolean) -> Unit, text: String, tag: String) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }.testTag(tag), verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked = checked, onCheckedChange = onChange); Text(text)
    }
}

/** First use: the passcode, the lock setting, the plain warning, this phone's name. */
@Composable
fun SetupScreen(session: ChatSession, existing: Boolean) {
    val scope = rememberCoroutineScope()
    val state = remember { PasscodeEntryState(PasscodeType.PIN, confirm = true) }
    var window by remember { mutableStateOf("every-open") }
    var wipe by remember { mutableIntStateOf(0) }
    var ack by remember { mutableStateOf(false) }
    var ackExisting by remember { mutableStateOf(false) }
    var label by remember { mutableStateOf(session.defaultLabel) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-setup"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Set up chat on this phone", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text("Chat is end-to-end encrypted: only the people in a conversation can read it. Nobody who runs ${session.realm}, its administrators included, can.")
        Text("This phone keeps your messages encrypted with a passcode you choose now, mixed with a key this phone's secure hardware holds and will not give out. Each phone and browser you use is a device of its own.")
        if (existing) WarningCard {
            Text("Your account already has chat on another browser or app. Linking a new device to it comes in a later version: setting up here makes a new chat identity, and the people you chat with will see your safety number change. Your other chat devices are removed from your account: they stop getting messages, and what they hold cannot be read here.")
            CheckRow(ackExisting, { ackExisting = it }, "I understand: start a new chat identity here", "ack-existing")
        }
        Text("Your passcode", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        KindChooser(state)
        PasscodeEntry(state)
        StrengthLine(state)
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        WindowChooser(window) { window = it }
        WipeChooser(wipe) { wipe = it }
        WarningCard {
            Text("If you forget this passcode, the messages on this phone are gone.", fontWeight = FontWeight.Bold)
            Text("Hearth cannot recover them: the realm never has your passcode or your messages. A password reset does not bring them back.")
            CheckRow(ack, { ack = it }, "I understand", "ack-forget")
        }
        OutlinedTextField(label, { label = it.take(60) }, label = { Text("Name of this phone (the people you chat with see it as one of your devices)") }, singleLine = true,
            supportingText = { Text("The realm and everyone you chat with see this name. For example: ${session.modelHint.ifBlank { "My phone" }}") },
            modifier = Modifier.fillMaxWidth().testTag("device-label"))
        Button(enabled = !busy, modifier = Modifier.fillMaxWidth().testTag("setup-go"), onClick = {
            error = null
            val p = state.read()
            p.exceptionOrNull()?.let { error = it.message; if (it.message?.startsWith("The second pick") == true || it.message?.contains("are not the same") == true) state.reset(); return@Button }
            if (!ack) { error = "Tick the box to say you understand that a forgotten passcode cannot be recovered."; return@Button }
            if (existing && !ackExisting) { error = "Tick the box about your other chat device first."; return@Button }
            busy = true
            scope.launch {
                try { session.create(p.getOrThrow(), windowOf(window), wipe.toUInt(), label) } catch (e: Throwable) { error = e.chatWords(); busy = false }
            }
        }) {
            if (busy) { CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Setting up (a few seconds)…") }
            else Text("Set the passcode and start chat")
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("setup-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
    }
}

/** The lock: the passcode of the kind set up; wrong ones wait longer and longer; "Forgot your passcode?". */
@Composable
fun LockScreen(session: ChatSession, info: ChatInfo) {
    val scope = rememberCoroutineScope()
    val st = info.status
    val type = st?.kind?.type() ?: PasscodeType.PIN
    val state = remember(type) { PasscodeEntryState(type, confirm = false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var left by remember(info) { mutableLongStateOf(st?.retryInMs?.toLong() ?: 0L) }
    var failed by remember(info) { mutableIntStateOf(st?.failed?.toInt() ?: 0) }
    val wipeAfter = st?.wipeAfter?.toInt() ?: 0
    var forgot by remember { mutableStateOf(false) }
    var confirmErase by remember { mutableStateOf(false) }
    LaunchedEffect(left) { if (left > 0) { delay(1000); left = maxOf(0, left - 1000) } }
    val why = when {
        info.manualLock -> "You locked chat."
        st?.window == UnlockWindow.EVERY_OPEN -> "Chat asks for your passcode every time you open it."
        else -> "Chat asks again after the phone restarts, or when your unlock time is over."
    }
    Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp).testTag("chat-lock"), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(40.dp))
        Text("Chat is locked", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
        Text(why, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
        Text(when (type) { PasscodeType.ANIMALS -> "Pick your animals in order."; PasscodeType.PIN -> "Type your PIN."; else -> "Type your passphrase." })
        PasscodeEntry(state)
        val waitWords = listOfNotNull(
            if (failed > 0) "$failed wrong passcode${if (failed == 1) "" else "s"} in a row." else null,
            if (wipeAfter > 0) "${maxOf(0, wipeAfter - failed)} more and chat on this phone is erased." else null,
            if (left > 0) "Try again in ${Passcodes.duration(left)}." else null,
        ).joinToString(" ")
        if (waitWords.isNotEmpty()) Text(waitWords, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("lock-wait").semantics { liveRegion = LiveRegionMode.Polite })
        Button(enabled = !busy && left <= 0, modifier = Modifier.fillMaxWidth().testTag("unlock"), onClick = {
            error = null
            state.problem()?.let { error = it; return@Button }
            busy = true
            scope.launch {
                try {
                    session.unlock(state.passcode())
                } catch (e: Throwable) {
                    error = e.chatWords()
                    when (e) {
                        is ChatException.WrongPasscode -> { failed = e.failed.toInt(); left = e.retryInMs.toLong() }
                        is ChatException.TooSoon -> left = e.retryInMs.toLong()
                        else -> {}
                    }
                    state.reset()
                }
                busy = false
            }
        }) { if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp) else Text("Unlock") }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("lock-error").semantics { liveRegion = LiveRegionMode.Assertive }) }
        TextButton(onClick = { forgot = !forgot }) { Text("Forgot your passcode?") }
        if (forgot) {
            Text("The passcode is not kept anywhere: not by the realm, not by this phone. Without it the messages stored here cannot be read. You can erase chat on this phone and set it up again: you start with no history here, and the people you chat with see your safety number change.",
                style = MaterialTheme.typography.bodySmall)
            Button(onClick = { confirmErase = true }, colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)) { Text("Erase chat on this phone and start over") }
        }
    }
    if (confirmErase) EraseDialog(onConfirm = { confirmErase = false; scope.launch { session.forget() } }, onDismiss = { confirmErase = false })
}

@Composable
fun EraseDialog(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Erase chat on this phone?") },
        text = { Text("Every message stored here is deleted, at once and for good. This phone is also removed from your chat devices on the realm; if the realm cannot be reached now, the app keeps trying each time it starts or the network comes back, until the realm confirms.") },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("erase-confirm")) { Text("Erase", color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
