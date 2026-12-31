package hearth.android.feature.mail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The icon of a suggestion's source: the address book or recent mail. */
fun RecipientOrigin.icon(): ImageVector = when (this) {
    RecipientOrigin.CONTACT -> Icons.Default.Contacts
    RecipientOrigin.RECENT -> Icons.Default.History
}

/**
 * One of To/Cc/Bcc with its suggestions (0.15.0). The text stays the plain comma-separated list it was (a pasted list
 * works as before); the entry at the cursor is looked up and a suggestion replaces just that entry. Tap a row, or
 * Enter/Tab on the highlighted one (arrows move, Escape closes) from a hardware keyboard; the keyboard's Next key takes
 * the first row while the list is open.
 */
@Composable
fun RecipientInput(
    field: RecipientField,
    value: String,
    onValueChange: (String) -> Unit,
    lookup: RecipientLookup,
    dropdown: RecipientDropdown,
    modifier: Modifier = Modifier,
    trailingIcon: (@Composable () -> Unit)? = null,
) {
    // 0.16.0: what is not an address is said under the field as it is typed (the entry still being typed is left alone)
    val problem = remember(value) { AddressList.problemsWhileTyping(value).firstOrNull() }
    // the field's own text and cursor; replaced when the screen's string changes from outside (a draft, a reply)
    var tfv by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    if (tfv.text != value) tfv = TextFieldValue(value, TextRange(value.length))
    var focused by remember { mutableStateOf(false) }
    val open = dropdown.showsFor(field) && focused

    fun accept(s: RecipientSuggestion) {
        val (text, cursor) = RecipientText.accept(tfv.text, tfv.selection.end, s)
        tfv = TextFieldValue(text, TextRange(cursor))
        lookup.hide()
        onValueChange(text)
    }

    Column(modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = tfv,
            onValueChange = { v ->
                val changed = v.text != tfv.text
                tfv = v
                if (changed) {
                    onValueChange(v.text)
                    lookup.typed(field, RecipientText.tokenAt(v.text, v.selection.end).text)
                }
            },
            label = { Text(field.label) },
            singleLine = true,
            trailingIcon = trailingIcon,
            isError = problem != null,
            supportingText = problem?.let { p -> { Text(p, modifier = Modifier.testTag("recipient-${field.tag}-problem")) } },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next, autoCorrectEnabled = false),
            keyboardActions = KeyboardActions(onNext = {
                val first = lookup.highlighted()
                if (open && first != null) accept(first) else defaultKeyboardAction(ImeAction.Next)
            }),
            modifier = Modifier.fillMaxWidth().testTag("recipient-${field.tag}")
                .onFocusChanged { f -> focused = f.isFocused; if (!f.isFocused && dropdown.field == field) lookup.hide() }
                .onPreviewKeyEvent { e ->
                    if (!open || e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (e.key) {
                        Key.DirectionDown -> { lookup.move(1); true }
                        Key.DirectionUp -> { lookup.move(-1); true }
                        Key.Enter, Key.NumPadEnter -> { lookup.highlighted()?.let { accept(it) }; true }
                        Key.Tab -> if (e.isShiftPressed) false else { lookup.highlighted()?.let { accept(it) }; true }
                        Key.Escape -> { lookup.hide(); true }
                        else -> false
                    }
                },
        )
        if (open) RecipientDropdownList(dropdown, onPick = ::accept)
    }
}

/** The rows under the field, styled like a Material 3 menu (surface container, elevation), with the count for TalkBack. */
@Composable
fun RecipientDropdownList(d: RecipientDropdown, onPick: (RecipientSuggestion) -> Unit) {
    val n = d.items.size
    Surface(
        shape = MaterialTheme.shapes.extraSmall,
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp, shadowElevation = 3.dp,
        modifier = Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp).testTag("recipient-suggestions"),
    ) {
        Column {
            // read out once per answer by TalkBack: "3 suggestions"
            Text(
                (if (n == 1) "1 suggestion" else "$n suggestions") + (if (d.offline) " (offline: from the copy on this phone)" else ""),
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp).testTag("recipient-count")
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            d.items.forEachIndexed { i, s ->
                if (i > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                val hi = i == d.highlighted
                Row(
                    Modifier.fillMaxWidth()
                        .background(if (hi) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer)
                        .clickable { onPick(s) }
                        .padding(horizontal = 12.dp, vertical = 8.dp)
                        .testTag("recipient-suggestion-$i")
                        .semantics(mergeDescendants = true) { contentDescription = s.spoken; role = Role.Button; selected = hi },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(s.origin.icon(), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp).testTag("recipient-origin-${s.origin.name.lowercase()}"))
                    androidx.compose.foundation.layout.Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(s.name.ifBlank { s.address }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
                                color = if (hi) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false))
                            if (s.starred) Icon(Icons.Default.Star, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 4.dp).size(14.dp))
                        }
                        if (s.name.isNotBlank() && !s.name.equals(s.address, true)) Text(s.address, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    s.label?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.padding(start = 8.dp)) }
                }
            }
        }
    }
}
