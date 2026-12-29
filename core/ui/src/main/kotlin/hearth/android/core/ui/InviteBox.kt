package hearth.android.core.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import hearth.android.core.api.InviteSendResult
import hearth.android.core.api.InvitesAnswer
import hearth.android.core.api.userMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// ---- the invite box (hearthd 0.113.0, docs/invites.md) -------------------------------------------------------------------
// The suite's pages carry a box at the top: a text field whose words say "You have 5 invites left" and an Invite
// button; while the account may not invite the box is frozen and says why ("Invites open in 12 days"). The app carries
// the same box: under the INBOX title on the mail list, and folded into an icon to the right of the title on every
// other top-level screen. One [InviteBoxModel] per attached account, so the box always speaks for the active one.

/** Where the box's facts come from: the suite's `invites` and `invite-send` abilities (a fake in tests). */
interface InviteSource {
    suspend fun state(): InvitesAnswer
    suspend fun send(address: String): InviteSendResult
}

/** What the box shows. [known] is false until the suite has answered once. */
data class InviteBoxState(
    val known: Boolean = false,
    val open: Boolean = false,
    val left: Int = 0,
    val reason: String? = null,
    val opensInDays: Int? = null,
    /** An administrator made the account unlimited (the suite's `left` then reads 999). */
    val unlimited: Boolean = false,
    /** None left in the window: whole days until the next one (hearthd 0.117.0; null from older suites). */
    val nextFreeInDays: Int? = null,
    val loadError: String? = null,
    val sending: Boolean = false,
    /** The last send's words: the suite's sentence on a refusal, or what happened on success. */
    val message: String? = null,
    val messageIsError: Boolean = false,
) {
    /** The field's words: the count while open, the reason in a few words while frozen. */
    val words: String get() = when {
        !known && loadError != null -> "Invites: ${loadError}"
        !known -> "Checking invites"
        open && unlimited -> "Invites: unlimited"
        open -> "You have $left invite${if (left == 1) "" else "s"} left"
        else -> frozenWords(reason, opensInDays, left, nextFreeInDays)
    }

    /** The whole sentence, shown under a frozen box when it says more than [words]. */
    val detail: String? get() = if (known && !open) reason?.trim()?.takeIf { it.trimEnd('.') != words } else null

    companion object {
        fun of(a: InvitesAnswer): InviteBoxState = InviteBoxState(
            known = true, open = a.open, left = a.left.coerceAtLeast(0), reason = a.reason,
            opensInDays = a.opensInDays?.let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) },
            unlimited = a.unlimited,
            nextFreeInDays = a.nextFreeInDays?.let { kotlin.math.ceil(it).toInt().coerceAtLeast(1) },
        )

        private fun days(n: Int) = "$n day${if (n == 1) "" else "s"}"

        /** "Invites open in 12 days", "No invites left", "Invites are paused", ... as the suite's own header words them. */
        fun frozenWords(reason: String?, opensInDays: Int?, left: Int, nextFreeInDays: Int? = null): String {
            val r = reason?.lowercase().orEmpty()
            // an older suite says the wait only in its sentence: "You have no invites left. Next invite in 3 days."
            val nextFree = nextFreeInDays ?: Regex("next invite in (\\d+) day").find(r)?.groupValues?.get(1)?.toIntOrNull()
            return when {
                opensInDays != null -> "Invites open ${if (r.contains("again")) "again " else ""}in ${days(opensInDays)}"
                nextFree != null && !(r.contains("limited") || r.contains("banned") || r.contains("off on this suite")) -> "Next invite in ${days(nextFree)}"
                r.contains("no invites left") || (reason == null && left <= 0) -> "No invites left"
                r.contains("limited") || r.contains("banned") -> "Invites are paused"
                r.contains("off on this suite") -> "Invites are off"
                r.contains("not active") -> "Invites are paused"
                !reason.isNullOrBlank() -> reason.trim().trimEnd('.')
                else -> "Invites are closed"
            }
        }
    }
}

/** One account's invite box: asks the suite, sends, and asks again after a send so the count follows. */
class InviteBoxModel(private val source: InviteSource, private val scope: CoroutineScope, private val now: () -> Long = System::currentTimeMillis) {
    private val _state = MutableStateFlow(InviteBoxState())
    val state: StateFlow<InviteBoxState> = _state.asStateFlow()
    private val lock = Mutex()
    private var fetchedAt = 0L

    /** Asks the suite unless it answered within [maxAgeMs]; a screen calls this as it opens. */
    fun refresh(maxAgeMs: Long = 60_000) {
        if (fetchedAt != 0L && now() - fetchedAt < maxAgeMs) return
        scope.launch { load() }
    }

    suspend fun load() = lock.withLock {
        runCatching { source.state() }
            .onSuccess { a -> fetchedAt = now(); _state.update { InviteBoxState.of(a).copy(message = it.message, messageIsError = it.messageIsError) } }
            .onFailure { e -> _state.update { if (it.known) it else it.copy(loadError = e.userMessage()) } }
    }

    /** Sends one invite; true when the suite took it. The suite's refusal comes back in its own words. */
    suspend fun send(address: String): Boolean {
        val a = address.trim()
        if (a.isEmpty()) { _state.update { it.copy(message = "Type the person's email address.", messageIsError = true) }; return false }
        if (_state.value.sending) return false
        _state.update { it.copy(sending = true, message = null) }
        val ok = runCatching { source.send(a) }.fold(
            onSuccess = { r ->
                val left = r.left.coerceAtLeast(0)
                val unlimited = r.unlimited || _state.value.unlimited
                val words = if (r.mailError != null) "Invite made for ${r.address.ifBlank { a }}, but the mail did not go out (${r.mailError}). Give them this link yourself: ${r.link ?: "(none)"}"
                            else if (unlimited) "Invite sent to ${r.address.ifBlank { a }}."
                            else "Invite sent to ${r.address.ifBlank { a }}. You have $left invite${if (left == 1) "" else "s"} left."
                _state.update { it.copy(sending = false, left = left, open = it.open && (unlimited || left > 0), message = words, messageIsError = r.mailError != null) }
                true
            },
            onFailure = { e -> _state.update { it.copy(sending = false, message = e.userMessage(), messageIsError = true) }; false },
        )
        // the count and the reason as the suite sees them now (a refusal may mean the box should freeze)
        fetchedAt = 0L
        load()
        return ok
    }

    fun clearMessage() = _state.update { it.copy(message = null) }
}

/** The box at full width: the field and the Invite button on one row, the words under it. Under the INBOX title. */
@Composable
fun InviteBox(model: InviteBoxModel, modifier: Modifier = Modifier) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.refresh() }
    InviteBoxContent(state, onSend = { model.send(it) }, onTyping = { model.clearMessage() }, modifier = modifier)
}

/** The box folded into an icon right of a screen's title; a tap unfolds the field and the button under it. */
@Composable
fun InviteAction(model: InviteBoxModel, modifier: Modifier = Modifier) {
    val state by model.state.collectAsStateWithLifecycle()
    LaunchedEffect(model) { model.refresh() }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val usable = state.known && state.open
    Box(modifier) {
        IconButton(onClick = { expanded = true; model.refresh() }, modifier = Modifier.testTag("invite-compact").semantics { contentDescription = "Invite: ${state.words}" }) {
            BadgedBox(badge = { if (usable && state.unlimited) Badge { Text("\u221E") } else if (usable && state.left > 0) Badge { Text(state.left.toString()) } }) {
                Icon(Icons.Default.PersonAdd, contentDescription = null,
                    tint = if (usable) LocalContentColor.current else LocalContentColor.current.copy(alpha = 0.38f))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false; model.clearMessage() }) {
            InviteBoxContent(state, onSend = { model.send(it) }, onTyping = { model.clearMessage() }, modifier = Modifier.width(320.dp).padding(horizontal = 12.dp, vertical = 4.dp))
        }
    }
}

/** The box itself, stateless but for the typed address: what the UI tests drive. */
@Composable
fun InviteBoxContent(state: InviteBoxState, onSend: suspend (String) -> Boolean, modifier: Modifier = Modifier, onTyping: () -> Unit = {}) {
    var address by rememberSaveable { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    val usable = state.known && state.open && !state.sending
    val go: () -> Unit = { if (usable && address.isNotBlank()) { scope.launch { if (onSend(address)) address = "" } } }
    Column(modifier.testTag("invite-box")) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = address, onValueChange = { address = it; if (state.message != null) onTyping() },
                enabled = usable, singleLine = true,
                placeholder = { Text(state.words, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium) },
                textStyle = MaterialTheme.typography.bodyMedium,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { go() }),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("invite-field"),
            )
            Button(onClick = { go() }, enabled = usable && address.isNotBlank(), modifier = Modifier.testTag("invite-button")) {
                if (state.sending) CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Invite")
            }
        }
        val line = state.message ?: state.detail
        if (line != null) Text(
            line, style = MaterialTheme.typography.labelSmall,
            color = if (state.message != null && state.messageIsError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth().padding(top = 2.dp, start = 4.dp).testTag("invite-message"),
        )
    }
}
