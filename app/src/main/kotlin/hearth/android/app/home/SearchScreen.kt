package hearth.android.app.home

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Note
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.api.SearchAnswer
import hearth.android.core.api.SearchHit
import hearth.android.core.api.apiCall
import hearth.android.core.api.hasAiConsents
import hearth.android.core.api.searchTakesAi
import hearth.android.core.api.userMessage
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import hearth.android.core.ui.formatStamp
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Where a hit of the suite's search leads in the app; [Web] is a page of the suite (calendar, contacts). */
sealed interface SearchTarget {
    data class Message(val mailbox: String, val uid: Long) : SearchTarget
    data class Note(val id: Long) : SearchTarget
    /** A note hit with no id and no link (a search node without the notes feature gives none): found by its title. */
    data class NoteByTitle(val title: String, val `when`: String?) : SearchTarget
    data class Folder(val id: Long, val name: String) : SearchTarget
    data class File(val id: Long, val name: String) : SearchTarget
    data class Web(val url: String) : SearchTarget
    /** A calendar hit: the event's file in its calendar (the hit's link ends `/<calendar>/<file>.ics`). */
    data class Event(val calendar: String, val file: String, val url: String? = null) : SearchTarget
    /** A contacts hit: the card (the hit's link ends `/c/<uid>`). */
    data class Contact(val uid: String, val url: String? = null) : SearchTarget

    companion object {
        /** The hit's place in the app, read from its fields and the link the suite gives it; null when it names nothing. */
        fun of(source: String, hit: SearchHit): SearchTarget? {
            val url = hit.url
            return when (source) {
                "mail" -> hit.mailTarget()?.let { (box, uid) -> Message(box, uid) } ?: url?.let { Web(it) }
                "notes" -> (hit.noteId ?: hit.numericId ?: url?.let { Regex("/n/(\\d+)").find(it)?.groupValues?.get(1)?.toLongOrNull() })?.let { Note(it) }
                    ?: hit.title?.takeIf { it.isNotBlank() }?.let { NoteByTitle(it, hit.`when`) }
                    ?: url?.let { Web(it) }
                "files" -> {
                    val id = hit.numericId ?: url?.let { Regex("/[df]/(\\d+)(?:[/?#]|$)").find(it)?.groupValues?.get(1)?.toLongOrNull() }
                    val name = hit.title ?: "file"
                    when {
                        id == null -> url?.let { Web(it) }
                        hit.kind == "folder" -> Folder(id, name)
                        else -> File(id, name)
                    }
                }
                // hearthd 0.120.0 names the event (calendar_id, file); older suites only in the link
                "calendar" -> hit.calendarId?.takeIf { it.isNotBlank() }?.let { c -> hit.file?.takeIf { it.isNotBlank() }?.let { f -> Event(c, f, url) } } ?: url?.let { u -> Regex("/([^/?#]+)/([^/?#]+\\.ics)(?:[?#]|$)").find(u)?.let { m -> Event(java.net.URLDecoder.decode(m.groupValues[1], "UTF-8"), java.net.URLDecoder.decode(m.groupValues[2], "UTF-8"), u) } ?: Web(u) }
                "contacts" -> (hit.uidText ?: hit.textId)?.let { Contact(it, url) } ?: url?.let { u -> Regex("/c/([^/?#]+)").find(u)?.let { m -> Contact(java.net.URLDecoder.decode(m.groupValues[1], "UTF-8"), u) } ?: Web(u) }
                else -> url?.let { Web(it) }
            }
        }

        /** The order the sections show in, and their names. */
        val ORDER = listOf("mail", "notes", "files", "calendar", "contacts")
        fun label(source: String): String = when (source) { "mail" -> "Mail"; "notes" -> "Notes"; "files" -> "Files"; "calendar" -> "Calendar"; "contacts" -> "Contacts"; else -> source.replaceFirstChar { it.uppercase() } }
    }
}

/**
 * The note a search hit names when the hit carries no id: the suite's search titles a note by its title, else its
 * first line (without Markdown's #), else "Untitled", cut at 80 characters; `when` is its last change to the minute.
 */
object NoteMatch {
    fun shownTitle(n: hearth.android.core.api.Note): String =
        n.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: (n.body ?: n.preview)?.lineSequence()?.map { it.trim().trimStart('#').trim() }?.firstOrNull { it.isNotEmpty() }
            ?: "Untitled"

    private fun same(hitTitle: String, shown: String): Boolean {
        val h = hitTitle.trim().removeSuffix("…").removeSuffix("...").trim()
        val t = shown.trim()
        return t == h || (h.length >= 20 && t.startsWith(h))
    }

    private fun minute(s: String?): String? = s?.replace('T', ' ')?.take(16)

    /** The id of the note the hit names, or null when none of [notes] fits. */
    fun pick(notes: List<hearth.android.core.api.Note>, title: String, `when`: String?): Long? {
        val byTitle = notes.filter { same(title, shownTitle(it)) }
        if (byTitle.size == 1) return byTitle[0].noteId
        if (byTitle.size > 1) return (byTitle.firstOrNull { `when` != null && minute(it.updatedAt) == minute(`when`) } ?: byTitle[0]).noteId
        return null
    }
}

/** A snippet with the suite's `<b>` marks as bold and every other tag dropped. */
fun snippetText(snippet: String, html: Boolean): AnnotatedString {
    if (!html) return AnnotatedString(snippet)
    val unescape = { s: String -> s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&amp;", "&") }
    return buildAnnotatedString {
        var rest = snippet
        while (rest.isNotEmpty()) {
            val open = rest.indexOf("<b>")
            if (open < 0) { append(unescape(rest.replace(Regex("<[^>]+>"), ""))); break }
            append(unescape(rest.substring(0, open).replace(Regex("<[^>]+>"), "")))
            val close = rest.indexOf("</b>", open + 3).let { if (it < 0) rest.length else it }
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(unescape(rest.substring(open + 3, close).replace(Regex("<[^>]+>"), ""))) }
            rest = if (close + 4 <= rest.length) rest.substring(close + 4) else ""
        }
    }
}

/**
 * Whether Ask (the search's AI, `ai=1`) may be offered: [READY] when the account agreed to the search's notice and the
 * suite runs it; [NEEDS_AGREEMENT] when it could but the account has not agreed (a pointer to Settings > AI approvals);
 * [NONE] when the suite has no Ask at all (nothing is shown).
 */
enum class AskAvailability { NONE, NEEDS_AGREEMENT, READY;
    companion object {
        fun of(consents: hearth.android.core.api.AiConsents?, searchTakesAi: Boolean): AskAvailability {
            if (!searchTakesAi || consents == null || !consents.ai) return NONE
            val c = consents.items.firstOrNull { it.use == hearth.android.core.api.AiConsent.SEARCH } ?: return NONE
            return when { !c.available -> NONE; c.inForce -> READY; else -> NEEDS_AGREEMENT }
        }
    }
}

data class SearchState(
    val query: String = "", val loading: Boolean = false, val answer: SearchAnswer? = null, val error: String? = null,
    val ask: AskAvailability = AskAvailability.NONE,
    /** The "Use AI" box (shown only when [ask] is READY). */
    val useAi: Boolean = false,
    /** Whether the answer on the screen was an Ask. */
    val asked: Boolean = false,
)

/** The suite's one search (`search`), asked when the person presses Search; with "Use AI" ticked, Ask (`ai=1`). */
class SearchViewModel(
    private val ask: suspend (String, Boolean) -> SearchAnswer,
    private val consents: (suspend () -> hearth.android.core.api.AiConsents?)? = null,
    private val searchTakesAi: Boolean = false,
) : ViewModel() {
    private val _state = MutableStateFlow(SearchState())
    val state: StateFlow<SearchState> = _state.asStateFlow()
    private var job: Job? = null

    init { refreshAsk() }

    /** Asks the suite whether Ask is agreed to (the screen comes back from Settings: asked again). */
    fun refreshAsk() {
        val c = consents ?: return
        viewModelScope.launch {
            val a = AskAvailability.of(runCatching { c() }.getOrNull(), searchTakesAi)
            _state.update { it.copy(ask = a, useAi = it.useAi && a == AskAvailability.READY) }
        }
    }

    fun setUseAi(on: Boolean) { _state.update { it.copy(useAi = on && it.ask == AskAvailability.READY) } }

    fun search(q: String) {
        val query = q.trim()
        job?.cancel()
        if (query.isEmpty()) { _state.update { SearchState(ask = it.ask, useAi = it.useAi) }; return }
        val ai = _state.value.useAi && _state.value.ask == AskAvailability.READY
        _state.update { it.copy(query = query, loading = true, error = null) }
        job = viewModelScope.launch {
            runCatching { ask(query, ai) }
                .onSuccess { a -> _state.update { it.copy(loading = false, answer = a, asked = ai) } }
                .onFailure { e ->
                    // agreement withdrawn elsewhere: the box goes and the pointer shows
                    val consent = (e as? hearth.android.core.api.ApiError)?.let { it.isConflict && it.details?.get("consent_required") != null } == true
                    _state.update { it.copy(loading = false, error = e.userMessage(), ask = if (consent) AskAvailability.NEEDS_AGREEMENT else it.ask, useAi = if (consent) false else it.useAi) }
                }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(graph: hearth.android.app.HearthGraph, onOpen: (SearchTarget) -> Unit, invites: hearth.android.core.ui.InviteBoxModel? = null, onAiSettings: (() -> Unit)? = null) {
    val index = graph.current().index.value
    val vm: SearchViewModel = viewModel(factory = viewModelFactory { initializer {
        SearchViewModel(
            ask = { q, ai -> apiCall { graph.client().api.search(q = q, ai = if (ai) 1 else null) } },
            consents = if (index.hasAiConsents) ({ apiCall { graph.client().api.aiConsents() } }) else null,
            searchTakesAi = index.searchTakesAi,
        )
    } })
    val state by vm.state.collectAsStateWithLifecycle()
    // back from Settings > AI approvals: asked again
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) { vm.refreshAsk(); onPauseOrDispose { } }
    var query by rememberSaveable { mutableStateOf("") }

    Scaffold(topBar = { TopAppBar(title = { Text("Search") }, actions = { invites?.let { hearth.android.core.ui.InviteAction(it) } }) }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Mail, notes, files, calendar, contacts") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = ""; vm.search("") }) { Icon(Icons.Default.Close, "Clear") } },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { vm.search(query) }),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp).testTag("search-box"),
            )
            when (state.ask) {
                AskAvailability.READY -> Row(Modifier.fillMaxWidth().clickable { vm.setUseAi(!state.useAi) }.padding(horizontal = 8.dp).testTag("use-ai"), verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.Checkbox(checked = state.useAi, onCheckedChange = { vm.setUseAi(it) })
                    Text("Use AI", style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.width(8.dp))
                    Text("the AI answers from what the search finds", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                AskAvailability.NEEDS_AGREEMENT -> Text(
                    "To ask the AI, agree to its notice in Settings > AI approvals.",
                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.fillMaxWidth().clickable(enabled = onAiSettings != null) { onAiSettings?.invoke() }.padding(horizontal = 16.dp, vertical = 6.dp).testTag("ai-pointer"),
                )
                AskAvailability.NONE -> {}
            }
            state.error?.let { ErrorBanner(it, onRetry = { vm.search(query) }) }
            val answer = state.answer
            when {
                state.loading -> LoadingBox(label = "Asking the suite")
                answer == null -> EmptyState("Search everything", detail = "One search over your mail, notes, files, calendar and contacts -- whatever the suite runs.", icon = Icons.Default.Search)
                else -> {
                    val sources = (SearchTarget.ORDER.filter { it in answer.results } + answer.results.keys.filter { it !in SearchTarget.ORDER })
                    val ai = answer.answer
                    if (sources.all { answer.results[it]?.hits.isNullOrEmpty() } && ai == null) EmptyState("Nothing found for \"${state.query}\"", icon = Icons.Default.Search)
                    else LazyColumn(Modifier.fillMaxSize().testTag("search-results")) {
                        if (ai != null) item(key = "ai-answer") { AskAnswer(ai, onOpen) }
                        sources.forEach { source ->
                            val r = answer.results[source] ?: return@forEach
                            if (r.hits.isEmpty() && r.error == null) return@forEach
                            item(key = "h-$source") {
                                Text(SearchTarget.label(source) + if (r.total > r.hits.size) " (${r.hits.size} of ${r.total})" else " (${r.hits.size})",
                                    style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp))
                            }
                            r.error?.let { item(key = "e-$source") { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) } }
                            items(r.hits.withIndex().toList(), key = { "$source-${it.index}" }) { (_, hit) ->
                                val target = SearchTarget.of(source, hit)
                                HitRow(hit, iconFor(source, hit), enabled = target != null) { target?.let(onOpen) }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun iconFor(source: String, hit: SearchHit): ImageVector = when (source) {
    "mail" -> Icons.Default.Email
    "notes" -> Icons.AutoMirrored.Filled.Note
    "files" -> if (hit.kind == "folder") Icons.Default.Folder else Icons.Default.Description
    "calendar" -> Icons.Default.CalendarMonth
    "contacts" -> Icons.Default.Contacts
    else -> Icons.Default.Search
}

@Composable
private fun HitRow(hit: SearchHit, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick)) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(hit.title?.takeIf { it.isNotBlank() } ?: "(untitled)", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                hit.snippet?.takeIf { it.isNotBlank() }?.let { Text(snippetText(it, hit.snippetHtml), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
            Spacer(Modifier.width(8.dp))
            Text(hit.`when`?.let { formatStamp(it) } ?: "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}


/** Ask's answer above the results: the words, then the sources it cited, each opening in the app like a hit. */
@Composable
private fun AskAnswer(ai: hearth.android.core.api.SearchAsk, onOpen: (SearchTarget) -> Unit) {
    androidx.compose.material3.Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).testTag("ai-answer")) {
        Column(Modifier.padding(14.dp)) {
            Text("AI answer", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.size(6.dp))
            val words = ai.answer?.takeIf { it.isNotBlank() } ?: ai.stateWords ?: "No answer."
            androidx.compose.foundation.text.selection.SelectionContainer { Text(words, style = MaterialTheme.typography.bodyLarge) }
            if (ai.cited.isNotEmpty()) {
                Spacer(Modifier.size(10.dp))
                Text("Sources", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                ai.cited.forEach { hit ->
                    val source = hit.source ?: hit.kind ?: ""
                    val target = SearchTarget.of(source, hit)
                    Row(Modifier.fillMaxWidth().clickable(enabled = target != null) { target?.let(onOpen) }.padding(vertical = 6.dp).testTag("ai-cited"), verticalAlignment = Alignment.CenterVertically) {
                        Text(hit.n?.let { "[$it]" } ?: "-", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(32.dp))
                        Icon(iconFor(source, hit), null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Column(Modifier.weight(1f)) {
                            Text(hit.title?.takeIf { it.isNotBlank() } ?: "(untitled)", style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(SearchTarget.label(source), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            Text("Written by the AI from your own things; check what matters.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    }
}
