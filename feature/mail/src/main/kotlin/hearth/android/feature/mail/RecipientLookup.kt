package hearth.android.feature.mail

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** The compose screen's three address fields. */
enum class RecipientField(val label: String, val tag: String) { TO("To", "to"), CC("Cc", "cc"), BCC("Bcc", "bcc") }

/** The dropdown under one field: what was typed, the rows, which row the arrow keys are on. */
data class RecipientDropdown(
    val field: RecipientField? = null,
    val query: String = "",
    val items: List<RecipientSuggestion> = emptyList(),
    val offline: Boolean = false,
    val highlighted: Int = 0,
) {
    val visible: Boolean get() = this.field != null && items.isNotEmpty()
    fun showsFor(f: RecipientField) = visible && field == f
    companion object { val HIDDEN = RecipientDropdown() }
}

/**
 * Typing in To/Cc/Bcc -> suggestions: waits [debounceMs] after the last key, needs one character, and a newer text
 * cancels the older one's lookup (its answer is never shown). The answer lands in [state].
 */
@OptIn(FlowPreview::class, ExperimentalCoroutinesApi::class)
class RecipientLookup(
    private val scope: CoroutineScope,
    private val suggester: RecipientSuggester?,
    private val debounceMs: Long = 150,
    private val limit: Int = 6,
) {
    private data class Ask(val field: RecipientField, val text: String, val seq: Long)
    private val asks = MutableStateFlow<Ask?>(null)
    private var seq = 0L
    private val _state = MutableStateFlow(RecipientDropdown.HIDDEN)
    val state: StateFlow<RecipientDropdown> = _state.asStateFlow()

    init {
        if (suggester != null) scope.launch {
            asks.debounce { if (it == null) 0 else debounceMs }.distinctUntilChanged().collectLatest { ask ->
                if (ask == null || ask.text.isEmpty()) { _state.value = RecipientDropdown.HIDDEN; return@collectLatest }
                val answer = suggester.suggest(ask.text, limit)
                // a whole address typed that is the one suggestion: nothing left to offer
                val items = answer.items.takeUnless { it.size == 1 && RecipientText.alreadyWhole(ask.text, it[0]) } ?: emptyList()
                _state.value = RecipientDropdown(ask.field, ask.text, items, answer.offline)
            }
        }
    }

    /** The person typed in [field]; [token] is the entry being typed (see [RecipientText.tokenAt]). */
    fun typed(field: RecipientField, token: String) {
        val t = token.trim()
        if (t.isEmpty()) { hide(); return }
        if (_state.value.field != null && _state.value.field != field) _state.value = RecipientDropdown.HIDDEN
        asks.value = Ask(field, t, ++seq)
    }

    fun hide() { asks.value = null; _state.value = RecipientDropdown.HIDDEN }

    /** The arrow keys: [delta] rows down (negative up), wrapping. */
    fun move(delta: Int) {
        val s = _state.value
        if (!s.visible) return
        _state.value = s.copy(highlighted = Math.floorMod(s.highlighted + delta, s.items.size))
    }

    /** The highlighted row (Enter/Tab), or null when the dropdown is closed. */
    fun highlighted(): RecipientSuggestion? = _state.value.takeIf { it.visible }?.let { it.items.getOrNull(it.highlighted) }
}
