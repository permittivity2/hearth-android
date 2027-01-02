package hearth.android.app.entry

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.withTimeoutOrNull
import hearth.android.feature.chat.AnimalPicture

/** What is being typed or picked: one code in the making. */
class EntryDraft(kind: EntryKind = EntryKind.TEXT) {
    var kind by mutableStateOf(kind)
    var text by mutableStateOf("")
    val picks: SnapshotStateList<String> = mutableStateListOf()
    var show by mutableStateOf(false)

    fun clear() { text = ""; picks.clear(); show = false }
    fun problem(): String? = EntryRules.problem(kind, text, picks.toList(), EntryPictures.names(kind).toSet())
    /** What is in the draft is the same as [other]'s. */
    fun sameAs(o: EntryDraft): Boolean = kind == o.kind && if (kind.pictures) picks.toList() == o.picks.toList() else EntryRules.normalise(text) == EntryRules.normalise(o.text)
}

/**
 * The picture grid: 24 tiles, 6 across by 4 down (4 across by 6 down on a narrow screen), each at least 48 dp, each with
 * its spoken name. A pick shows nowhere on the grid (a neighbour could read it): only the dots above count them.
 */
@Composable
fun PicturePad(kind: EntryKind, picks: SnapshotStateList<String>, modifier: Modifier = Modifier, max: Int = EntryRules.MAX_PICTURES) {
    val names = EntryPictures.names(kind)
    BoxWithConstraints(modifier.fillMaxWidth().testTag("picture-grid")) {
        val gap = 6.dp
        val cols = if ((maxWidth - gap * 5) / 6 >= 48.dp) 6 else 4
        val tile = ((maxWidth - gap * (cols - 1)) / cols).coerceIn(48.dp, 72.dp)
        Column(verticalArrangement = Arrangement.spacedBy(gap), horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            names.chunked(cols).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { name ->
                        Box(
                            Modifier.size(tile)
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                                .clickable(role = Role.Button) { if (picks.size < max) picks.add(name) }
                                .testTag("pic-$name")
                                .semantics(mergeDescendants = true) { contentDescription = EntryPictures.label(name) },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (kind == EntryKind.ANIMALS) AnimalPicture(name, size = tile - 8.dp)
                            else Text(EntryPictures.glyph(kind, name) ?: "?", fontSize = (tile.value * 0.6f).sp, modifier = Modifier.clearAndSetSemantics {})
                        }
                    }
                }
            }
        }
    }
}

/** The picks as filled dots, never the pictures; "Show my picks" names them in order. */
@Composable
fun PickDots(picks: List<String>, show: Boolean, onShow: (Boolean) -> Unit, max: Int = EntryRules.MAX_PICTURES) {
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(if (picks.isEmpty()) "No pictures picked yet" else "●".repeat(picks.size), fontSize = 22.sp, letterSpacing = 4.sp, textAlign = TextAlign.Center,
            modifier = Modifier.testTag("pick-dots").semantics { contentDescription = "${picks.size} of ${EntryRules.MIN} to $max pictures picked" })
        if (show && picks.isNotEmpty()) Text(picks.mapIndexed { i, n -> "${i + 1}. ${EntryPictures.label(n)}" }.joinToString("   "), style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("pick-names"))
        Row(Modifier.clickable { onShow(!show) }.testTag("show-picks"), verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = show, onCheckedChange = { onShow(it) }); Text("Show my picks")
        }
    }
}

/** The entry of a code of the draft's kind: the grid with its dots, or the masked text field. */
@Composable
fun DraftEntry(draft: EntryDraft, modifier: Modifier = Modifier, tag: String = "entry", onDone: () -> Unit = {}) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (draft.kind.pictures) {
            PickDots(draft.picks, draft.show, { draft.show = it })
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = { if (draft.picks.isNotEmpty()) draft.picks.removeAt(draft.picks.lastIndex) }, enabled = draft.picks.isNotEmpty(), modifier = Modifier.testTag("pick-undo")) { Text("Undo last") }
                TextButton(onClick = { draft.picks.clear() }, enabled = draft.picks.isNotEmpty(), modifier = Modifier.testTag("pick-clear")) { Text("Clear") }
            }
            PicturePad(draft.kind, draft.picks)
        } else {
            OutlinedTextField(
                value = draft.text, onValueChange = { draft.text = it.take(EntryRules.MAX_TEXT * 2) }, singleLine = true, label = { Text("Entry Code") },
                visualTransformation = if (draft.show) VisualTransformation.None else PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { onDone() }),
                modifier = Modifier.fillMaxWidth().testTag("$tag-text"),
            )
            Row(Modifier.clickable { draft.show = !draft.show }.testTag("show-text"), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = draft.show, onCheckedChange = { draft.show = it }); Text("Show what I type")
            }
        }
    }
}

/** The hidden lock: how long a press must last. */
object HiddenLock {
    const val HOLD_MS = 800L
}

/**
 * The hidden lock: holding a finger still for [HiddenLock.HOLD_MS] inside [zone] (where the name of the screen sits in the
 * top bar) calls [onLock]. Never labelled on screen. It only watches: the press goes on to whatever is underneath, so a
 * back button or a menu in the bar works as it always did.
 */
fun Modifier.hiddenLock(zone: () -> androidx.compose.ui.geometry.Rect?, onLock: () -> Unit): Modifier = this.pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        val z = zone() ?: return@awaitEachGesture
        if (!z.contains(down.position)) return@awaitEachGesture
        val slop = viewConfiguration.touchSlop * 2
        val stayed = withTimeoutOrNull(HiddenLock.HOLD_MS) {
            while (true) {
                val ev = awaitPointerEvent(PointerEventPass.Initial)
                val c = ev.changes.firstOrNull { it.id == down.id } ?: return@withTimeoutOrNull false
                if (!c.pressed || ev.changes.size > 1) return@withTimeoutOrNull false
                if ((c.position - down.position).getDistance() > slop) return@withTimeoutOrNull false
            }
            @Suppress("UNREACHABLE_CODE") true
        }
        if (stayed == null) onLock()
    }
}

/** When the window must be secure (blank in the recents list, no screenshots): with a code set, whenever locked or not in front. */
object EntryGuard {
    fun secureWindow(codeSet: Boolean, locked: Boolean, inFront: Boolean): Boolean = codeSet && (locked || !inFront)
}
