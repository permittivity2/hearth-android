package hearth.android.feature.chat.vault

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
import kotlinx.coroutines.launch
import hearth.android.feature.chat.findActivity
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation

// UNWIRED since 0.20.0: the four words and the recovery sheet belong to the Vault's enrolment (step V2b), not to chat.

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
            actions.print(a, VaultWords.sheet(setup.words, address, SheetContent.date()))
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


/** A masked field for the typed words: no autocorrect, no suggestions. */
@Composable
fun SecretField(value: String, onChange: (String) -> Unit, label: String, pin: Boolean, show: Boolean, tag: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = { v -> onChange(if (pin) v.filter { it.isDigit() } else v) }, label = { Text(label) }, singleLine = true,
        visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = if (pin) KeyboardType.NumberPassword else KeyboardType.Password, autoCorrectEnabled = false),
        modifier = modifier.fillMaxWidth().testTag(tag),
    )
}
