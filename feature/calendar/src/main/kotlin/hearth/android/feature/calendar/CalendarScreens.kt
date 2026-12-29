package hearth.android.feature.calendar

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.net.Uri
import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Notes
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Today
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import hearth.android.core.ui.CacheAgeLine
import hearth.android.core.ui.ConfirmDialog
import hearth.android.core.ui.EmptyState
import hearth.android.core.ui.ErrorBanner
import hearth.android.core.ui.LoadingBox
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/** "#2F6DB5" as a colour; the skin's steel when there is none. */
fun calendarColor(hex: String?): Color = runCatching { Color(android.graphics.Color.parseColor(hex ?: "")) }.getOrDefault(Color(0xFF4A5D6E))

// ---- the tab -------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(repo: CalendarRepository, onOpen: (EventRow) -> Unit, onNew: (LocalDate) -> Unit, invites: (@Composable () -> Unit)? = null, onInvitations: (() -> Unit)? = null) {
    val vm: CalendarViewModel = viewModel(factory = viewModelFactory { initializer { CalendarViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    var picking by remember { mutableStateOf(false) }
    var modeMenu by remember { mutableStateOf(false) }
    val wide = LocalConfiguration.current.screenWidthDp >= 600
    LaunchedEffect(Unit) { vm.refresh() }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(title(state), maxLines = 1, overflow = TextOverflow.Ellipsis) }, actions = {
                invites?.invoke()
                // the bar keeps its room: the button shows while invitations wait; the view menu always has "Invitations"
                if (onInvitations != null && vm.index.hasInvitations && state.invitationsWaiting > 0) IconButton(onClick = onInvitations, modifier = Modifier.testTag("invitations-button")) {
                    BadgedBox(badge = { if (state.invitationsWaiting > 0) Badge { Text(state.invitationsWaiting.toString()) } }) { Icon(Icons.Default.MailOutline, "Invitations") }
                }
                IconButton(onClick = { vm.today() }) { Icon(Icons.Default.Today, "Today") }
                Box {
                    IconButton(onClick = { modeMenu = true }) { Icon(Icons.Default.CalendarMonth, "View: ${modeWord(state.mode)}") }
                    DropdownMenu(expanded = modeMenu, onDismissRequest = { modeMenu = false }) {
                        CalendarMode.entries.forEach { m -> DropdownMenuItem(text = { Text(modeWord(m)) }, onClick = { modeMenu = false; vm.setMode(m) }, trailingIcon = { if (m == state.mode) Icon(Icons.Default.Check, null) }) }
                        if (onInvitations != null && vm.index.hasInvitations) {
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(if (state.invitationsWaiting > 0) "Invitations (${state.invitationsWaiting})" else "Invitations") }, onClick = { modeMenu = false; onInvitations() },
                                leadingIcon = { Icon(Icons.Default.MailOutline, null) }, modifier = Modifier.testTag("menu-invitations"))
                        }
                    }
                }
                IconButton(onClick = { picking = true }) { Icon(Icons.Default.Tune, "Calendars") }
                IconButton(onClick = { vm.refresh() }) { Icon(Icons.Default.Refresh, "Refresh") }
            })
        },
        floatingActionButton = { FloatingActionButton(onClick = { onNew(if (state.day < LocalDate.now() && state.mode != CalendarMode.DAY) LocalDate.now() else state.day) }) { Icon(Icons.Default.Add, "New event") } },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (wide) {
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
                    CalendarMode.entries.forEachIndexed { i, m -> SegmentedButton(selected = state.mode == m, onClick = { vm.setMode(m) }, shape = SegmentedButtonDefaults.itemShape(i, CalendarMode.entries.size)) { Text(modeWord(m)) } }
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.step(false) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, "Earlier") }
                Text(period(state), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).testTag("calendar-period"), textAlign = TextAlign.Center)
                IconButton(onClick = { vm.step(true) }) { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, "Later") }
            }
            CacheAgeLine(fetchedAt = state.fetchedAt, refreshing = state.refreshing, failed = state.error?.takeIf { state.fetchedAt != null })
            state.error?.takeIf { state.fetchedAt == null }?.let { ErrorBanner(it, onRetry = { vm.refresh() }) }
            EventsPendingBanner(state.pending, onRetry = { op, force -> vm.retry(op, force) }, onDiscard = { vm.discard(it) })
            state.notice?.let { NoticeLine(it, onDismiss = { vm.clearNotice() }) }
            Box(Modifier.fillMaxSize()) {
                when (state.mode) {
                    CalendarMode.MONTH -> if (wide) Row(Modifier.fillMaxSize()) {
                        MonthGrid(state, Modifier.weight(1.4f).fillMaxHeight(), onSelect = { vm.select(it) }, onLong = { vm.open(it, CalendarMode.DAY) })
                        Box(Modifier.weight(1f).fillMaxHeight()) { DayAgenda(state, state.day, onOpen) }
                    } else Column(Modifier.fillMaxSize()) {
                        MonthGrid(state, Modifier.fillMaxWidth().height(330.dp), onSelect = { vm.select(it) }, onLong = { vm.open(it, CalendarMode.DAY) })
                        HorizontalDivider()
                        Box(Modifier.weight(1f)) { DayAgenda(state, state.day, onOpen) }
                    }
                    CalendarMode.WEEK -> TimeGrid(state, state.days, onOpen, onDay = { vm.open(it, CalendarMode.DAY) })
                    CalendarMode.DAY -> TimeGrid(state, state.days, onOpen, onDay = null)
                    CalendarMode.AGENDA -> Agenda(state, onOpen, onMore = { vm.step(true) })
                }
                if (state.loading && state.shown.isEmpty()) LoadingBox(label = "Asking the calendar")
            }
        }
    }
    if (picking) CalendarsDialog(state.calendars, state.hidden, onToggle = { slug, hide -> vm.setHidden(slug, hide) }, onDismiss = { picking = false },
        canChange = vm.index.canChangeCalendars, canRemove = vm.index.canRemoveCalendars, canMake = vm.index.canMakeCalendars,
        busy = state.calendarBusy, error = state.calendarError, onClearError = { vm.clearCalendarError() },
        onChange = { slug, name, color -> vm.changeCalendar(slug, name, color) }, onRemove = { vm.removeCalendar(it) }, onMake = { name, color -> vm.makeCalendar(name, color) })
}

@Composable
internal fun NoticeLine(text: String, onDismiss: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.secondaryContainer).padding(start = 16.dp, end = 4.dp).testTag("calendar-notice"), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = 6.dp), color = MaterialTheme.colorScheme.onSecondaryContainer)
        IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Dismiss") }
    }
}

private fun modeWord(m: CalendarMode) = when (m) { CalendarMode.MONTH -> "Month"; CalendarMode.WEEK -> "Week"; CalendarMode.DAY -> "Day"; CalendarMode.AGENDA -> "Agenda" }
private fun title(s: CalendarState): String = YearMonth.from(s.day).let { "${it.month.getDisplayName(TextStyle.FULL, Locale.getDefault())} ${it.year}" }
private fun period(s: CalendarState): String {
    val f = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
    return when (s.mode) {
        CalendarMode.MONTH -> s.day.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.getDefault()))
        CalendarMode.WEEK -> "${s.days.first().format(f)} - ${s.days.last().format(f)}"
        CalendarMode.DAY -> s.day.format(DateTimeFormatter.ofPattern("EEEE d MMMM yyyy", Locale.getDefault()))
        CalendarMode.AGENDA -> "${s.days.first().format(f)} - ${s.days.last().format(f)}"
    }
}

@Composable
private fun MonthGrid(state: CalendarState, modifier: Modifier, onSelect: (LocalDate) -> Unit, onLong: (LocalDate) -> Unit) {
    val days = state.days
    val month = YearMonth.from(state.day)
    val today = LocalDate.now()
    Column(modifier.padding(horizontal = 4.dp).testTag("month-grid")) {
        Row(Modifier.fillMaxWidth()) { days.take(7).forEach { d -> Text(d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()), Modifier.weight(1f), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
        days.chunked(7).forEach { week ->
            Row(Modifier.fillMaxWidth().weight(1f)) {
                week.forEach { d ->
                    val evs = state.on(d)
                    val selected = d == state.day
                    Column(Modifier.weight(1f).fillMaxHeight().padding(1.dp).clip(RoundedCornerShape(6.dp))
                        .background(if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                        .clickable { if (selected) onLong(d) else onSelect(d) }.testTag("day-$d"), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.padding(top = 2.dp).size(22.dp).clip(CircleShape).background(if (d == today) MaterialTheme.colorScheme.primary else Color.Transparent), contentAlignment = Alignment.Center) {
                            Text(d.dayOfMonth.toString(), fontSize = 12.sp, color = when { d == today -> MaterialTheme.colorScheme.onPrimary; d.month != month.month -> MaterialTheme.colorScheme.outline; else -> MaterialTheme.colorScheme.onSurface })
                        }
                        evs.take(3).forEach { sh ->
                            Text(sh.row.title.ifBlank { "(no title)" }, fontSize = 9.sp, lineHeight = 10.sp, maxLines = 1, overflow = TextOverflow.Clip, color = Color.White,
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 1.dp, vertical = 0.5.dp).clip(RoundedCornerShape(3.dp)).background(calendarColor(sh.row.color)).padding(horizontal = 2.dp))
                        }
                        if (evs.size > 3) Text("+${evs.size - 3}", fontSize = 9.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

@Composable
private fun DayAgenda(state: CalendarState, day: LocalDate, onOpen: (EventRow) -> Unit) {
    val evs = state.on(day)
    Column(Modifier.fillMaxSize()) {
        Text(day.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        if (evs.isEmpty()) Text("Nothing on this day", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp))
        LazyColumn(Modifier.fillMaxSize()) { items(evs, key = { it.row.key }) { sh -> EventLine(sh, day, onOpen) } }
    }
}

@Composable
private fun EventLine(sh: Shown, day: LocalDate, onOpen: (EventRow) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onOpen(sh.row) }.padding(horizontal = 16.dp, vertical = 8.dp).testTag("event-${sh.row.title}"), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(4.dp).height(36.dp).clip(RoundedCornerShape(2.dp)).background(calendarColor(sh.row.color)))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(sh.row.title.ifBlank { "(no title)" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(EventTimes.describe(sh.span, day), sh.row.location?.takeIf { it.isNotBlank() }, if (sh.row.isLocal) "waiting to be sent" else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (sh.row.recurring) Icon(Icons.Default.EventRepeat, "Repeats", Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Agenda(state: CalendarState, onOpen: (EventRow) -> Unit, onMore: () -> Unit) {
    val days = state.days.filter { state.on(it).isNotEmpty() }
    if (days.isEmpty() && !state.loading) { EmptyState("Nothing in these ${CalendarState.AGENDA_DAYS} days", detail = "The arrows move to the next days.", icon = Icons.Default.CalendarMonth); return }
    LazyColumn(Modifier.fillMaxSize().testTag("agenda")) {
        days.forEach { d ->
            item(key = "d$d") { Text(d.format(DateTimeFormatter.ofPattern("EEEE d MMMM", Locale.getDefault())) + if (d == LocalDate.now()) " (today)" else "", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 2.dp)) }
            items(state.on(d), key = { "$d/${it.row.key}" }) { sh -> EventLine(sh, d, onOpen) }
        }
        item { TextButton(onClick = onMore, modifier = Modifier.padding(16.dp)) { Text("The next ${CalendarState.AGENDA_DAYS} days") } }
    }
}

private val HOUR: Dp = 48.dp

/** Hours down the side, a column per day; whole-day events in a strip on top; overlapping events side by side. */
@Composable
private fun TimeGrid(state: CalendarState, days: List<LocalDate>, onOpen: (EventRow) -> Unit, onDay: ((LocalDate) -> Unit)?) {
    val scroll = rememberScrollState()
    // opens at the first event of the days shown (half an hour before it), else at 7 in the morning
    val firstMin = days.flatMap { d -> state.on(d).mapNotNull { EventTimes.minutesOn(it.span, d)?.first } }.minOrNull()
    val target = with(androidx.compose.ui.platform.LocalDensity.current) { (HOUR * (((firstMin ?: 420) - 30).coerceAtLeast(0) / 60f)).roundToPx() }
    LaunchedEffect(days.first(), scroll.maxValue > 0, firstMin) { scroll.scrollTo(target.coerceAtMost(scroll.maxValue)) }
    val today = LocalDate.now()
    Column(Modifier.fillMaxSize().testTag("time-grid")) {
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(40.dp))
            days.forEach { d ->
                Column(Modifier.weight(1f).let { m -> if (onDay != null) m.clickable { onDay(d) } else m }, horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(d.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.getDefault()), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(d.dayOfMonth.toString(), style = MaterialTheme.typography.titleSmall, color = if (d == today) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface, fontWeight = if (d == today) FontWeight.Bold else null)
                }
            }
        }
        // the whole-day strip
        val allDay = days.associateWith { d -> state.on(d).filter { it.span.allDay } }
        if (allDay.values.any { it.isNotEmpty() }) Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(40.dp))
            days.forEach { d -> Column(Modifier.weight(1f).padding(1.dp)) { allDay[d].orEmpty().forEach { sh -> Chip(sh, onOpen) } } }
        }
        HorizontalDivider()
        BoxWithConstraints(Modifier.fillMaxSize().verticalScroll(scroll)) {
            val colWidth = (maxWidth - 40.dp) / days.size
            Box(Modifier.fillMaxWidth().height(HOUR * 24)) {
                (0 until 24).forEach { h ->
                    Text(LocalTime.of(h, 0).format(DateTimeFormatter.ofPattern(if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h a")), fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.offset(x = 2.dp, y = HOUR * h))
                    HorizontalDivider(Modifier.offset(x = 40.dp, y = HOUR * h), color = MaterialTheme.colorScheme.outlineVariant)
                }
                days.forEachIndexed { i, d ->
                    val timed = state.on(d).filter { !it.span.allDay }.mapNotNull { sh -> EventTimes.minutesOn(sh.span, d)?.let { (a, b) -> Triple(sh, a, b) } }
                    EventTimes.layoutDay(timed).forEach { p ->
                        val w = colWidth / p.cols
                        Column(Modifier.offset(x = 40.dp + colWidth * i + w * p.col, y = HOUR * (p.startMin / 60f)).width(w - 2.dp).height((HOUR * ((p.endMin - p.startMin) / 60f)).coerceAtLeast(18.dp))
                            .clip(RoundedCornerShape(4.dp)).background(calendarColor(p.item.row.color)).clickable { onOpen(p.item.row) }.padding(horizontal = 3.dp, vertical = 1.dp)) {
                            Text(p.item.row.title.ifBlank { "(no title)" }, color = Color.White, fontSize = 11.sp, lineHeight = 12.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            if (p.endMin - p.startMin >= 45) Text(EventTimes.describe(p.item.span, d), color = Color.White.copy(alpha = 0.85f), fontSize = 9.sp, maxLines = 1)
                        }
                    }
                    if (d == today) {
                        val now = java.time.ZonedDateTime.now()
                        val m = now.hour * 60 + now.minute
                        Box(Modifier.offset(x = 40.dp + colWidth * i, y = HOUR * (m / 60f)).width(colWidth).height(2.dp).background(MaterialTheme.colorScheme.error))
                    }
                }
            }
        }
    }
}

@Composable
private fun Chip(sh: Shown, onOpen: (EventRow) -> Unit) {
    Text(sh.row.title.ifBlank { "(no title)" }, color = Color.White, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(RoundedCornerShape(3.dp)).background(calendarColor(sh.row.color)).clickable { onOpen(sh.row) }.padding(horizontal = 3.dp))
}

/** The colours offered for a calendar (the suite takes any #RRGGBB). */
val CALENDAR_COLOURS = listOf("#2F6DB5", "#2E8B57", "#C0392B", "#D35400", "#8E44AD", "#16A085", "#B7950B", "#4A5D6E", "#E91E63", "#795548")

@Composable
private fun CalendarsDialog(calendars: List<CalendarInfo>, hidden: Set<String>, onToggle: (String, Boolean) -> Unit, onDismiss: () -> Unit,
                            canChange: Boolean = false, canRemove: Boolean = false, canMake: Boolean = false, busy: Boolean = false, error: String? = null, onClearError: () -> Unit = {},
                            onChange: (String, String?, String?) -> Unit = { _, _, _ -> }, onRemove: (String) -> Unit = {}, onMake: (String, String?) -> Unit = { _, _ -> }) {
    var editing by remember { mutableStateOf<CalendarInfo?>(null) }
    var making by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Calendars") }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } },
        dismissButton = { if (canMake) TextButton(onClick = { onClearError(); making = true }, modifier = Modifier.testTag("calendar-new")) { Text("New calendar") } }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (calendars.isEmpty()) Text("No calendar yet: the first event you add makes one.")
            calendars.forEach { c ->
                Row(Modifier.fillMaxWidth().clickable { onToggle(c.slug, c.slug !in hidden) }.testTag("calendar-row-${c.slug}"), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = c.slug !in hidden, onCheckedChange = { onToggle(c.slug, !it) })
                    Box(Modifier.size(12.dp).clip(CircleShape).background(calendarColor(c.color)))
                    Spacer(Modifier.width(8.dp))
                    Text(c.name.ifBlank { c.slug }, modifier = Modifier.weight(1f))
                    if (canChange || canRemove) IconButton(onClick = { onClearError(); editing = c }, modifier = Modifier.testTag("calendar-edit-${c.slug}")) { Icon(Icons.Default.Edit, "Edit ${c.name}") }
                }
            }
            if (busy) CircularProgressIndicator(Modifier.padding(8.dp).size(20.dp))
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp).testTag("calendar-error")) }
            Text("Shown or not on this phone only.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
        }
    })
    editing?.let { c ->
        CalendarEditDialog(c, canChange = canChange, canRemove = canRemove, only = calendars.size < 2, onSave = { name, color -> editing = null; onChange(c.slug, name, color) },
            onRemove = { editing = null; onRemove(c.slug) }, onDismiss = { editing = null })
    }
    if (making) CalendarEditDialog(null, canChange = true, canRemove = false, only = false, onSave = { name, color -> making = false; onMake(name ?: "", color) }, onRemove = {}, onDismiss = { making = false })
}

/** A calendar's name and colour ([c] null: a new calendar); Delete asks once more, saying every event goes for good. */
@Composable
private fun CalendarEditDialog(c: CalendarInfo?, canChange: Boolean, canRemove: Boolean, only: Boolean, onSave: (String?, String?) -> Unit, onRemove: () -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(c?.name ?: "") }
    var color by remember { mutableStateOf(c?.color?.uppercase() ?: CALENDAR_COLOURS.first()) }
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (c == null) "New calendar" else "Edit calendar") },
        confirmButton = { if (canChange) TextButton(enabled = name.isNotBlank(), onClick = { onSave(name.trim().takeIf { it != c?.name }, color.takeIf { !it.equals(c?.color, true) }) }, modifier = Modifier.testTag("calendar-save")) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }, text = {
        Column {
            if (canChange) {
                OutlinedTextField(value = name, onValueChange = { name = it.take(100) }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("calendar-name"))
                Spacer(Modifier.height(8.dp))
                Text("Colour", style = MaterialTheme.typography.labelMedium)
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CALENDAR_COLOURS.take(5).forEach { hex -> Swatch(hex, color.equals(hex, true)) { color = hex } }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    CALENDAR_COLOURS.drop(5).forEach { hex -> Swatch(hex, color.equals(hex, true)) { color = hex } }
                }
            }
            if (c != null && canRemove) {
                Spacer(Modifier.height(12.dp))
                if (only) Text("This is your only calendar: make another one before deleting it.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else TextButton(onClick = { confirm = true }, modifier = Modifier.testTag("calendar-delete")) { Text("Delete this calendar", color = MaterialTheme.colorScheme.error) }
            }
        }
    })
    if (confirm && c != null) ConfirmDialog("Delete \u201c${c.name.ifBlank { c.slug }}\u201d?",
        "Every event in it goes too, for good, on every device: the suite keeps no trash of calendars. Guests of your own invitations in it are told the events are cancelled.",
        "Delete", onConfirm = { confirm = false; onRemove() }, onDismiss = { confirm = false }, destructive = true)
}

@Composable
private fun Swatch(hex: String, selected: Boolean, onPick: () -> Unit) {
    Box(Modifier.size(30.dp).clip(CircleShape).background(calendarColor(hex)).clickable(onClick = onPick).testTag("swatch-$hex"), contentAlignment = Alignment.Center) {
        if (selected) Icon(Icons.Default.Check, "Chosen", tint = Color.White, modifier = Modifier.size(18.dp))
    }
}

@Composable
private fun EventsPendingBanner(pending: List<EventOp>, onRetry: (EventOp, Boolean) -> Unit, onDiscard: (EventOp) -> Unit) {
    if (pending.isEmpty()) return
    val failed = pending.filter { it.failed }
    val waiting = pending.size - failed.size
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant).padding(horizontal = 16.dp, vertical = 6.dp).testTag("events-pending")) {
        if (waiting > 0) Text(if (waiting == 1) "1 change waiting to be sent" else "$waiting changes waiting to be sent", style = MaterialTheme.typography.labelMedium)
        failed.forEach { op ->
            Text("Not saved (${when (op.kind) { EventOp.CREATE -> "new event"; EventOp.UPDATE -> "edit"; else -> "delete" }}): ${op.error ?: "refused"}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
            Row {
                if (op.conflict) TextButton(onClick = { onRetry(op, true) }) { Text("Keep mine") } else TextButton(onClick = { onRetry(op, false) }) { Text("Retry") }
                TextButton(onClick = { onDiscard(op) }) { Text("Discard") }
            }
        }
    }
}

// ---- one event ------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventScreen(repo: CalendarRepository, calendar: String, file: String, recurrenceId: String?, onBack: () -> Unit, onEdit: (EventRow, Scope) -> Unit) {
    val vm: EventViewModel = viewModel(key = "event/$calendar/$file/$recurrenceId", factory = viewModelFactory { initializer { EventViewModel(repo, calendar, file, recurrenceId) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var askEdit by remember { mutableStateOf(false) }
    var askDelete by remember { mutableStateOf(false) }
    LaunchedEffect(state.deleted) { if (state.deleted) onBack() }
    Scaffold(topBar = {
        TopAppBar(title = { Text(state.row?.title?.ifBlank { "(no title)" } ?: "Event", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = {
                state.row?.let { r ->
                    IconButton(onClick = { if (r.recurring) askEdit = true else onEdit(r, Scope.ALL) }) { Icon(Icons.Default.Edit, "Edit") }
                    IconButton(onClick = { askDelete = true }) { Icon(Icons.Default.Delete, "Delete") }
                }
            })
    }) { padding ->
        val r = state.row
        Column(Modifier.padding(padding).fillMaxSize()) {
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            when {
                r == null && state.loading -> LoadingBox()
                r == null -> EmptyState("Event not found")
                else -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).widthIn(max = 720.dp).padding(16.dp).testTag("event-detail")) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(14.dp).clip(CircleShape).background(calendarColor(r.color)))
                        Spacer(Modifier.width(8.dp))
                        Text(r.calendarName ?: r.calendar, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(r.title.ifBlank { "(no title)" }, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(12.dp))
                    val span = EventTimes.span(r, ZoneId.systemDefault())
                    if (span != null) DetailLine(Icons.Default.Schedule, EventTimes.describe(span), EventTimes.inSuiteZone(r, state.suiteZone, ZoneId.systemDefault()))
                    if (r.recurring) DetailLine(Icons.Default.EventRepeat, repeatWords(r.repeat, r.rrule), if (r.changed) "This occurrence was changed on its own" else null)
                    r.location?.takeIf { it.isNotBlank() }?.let { loc -> DetailLine(Icons.Default.Place, loc, null, onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(loc))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }) }
                    r.description?.takeIf { it.isNotBlank() }?.let { DetailLine(Icons.AutoMirrored.Filled.Notes, it, null) }
                    r.alarms?.takeIf { it.isNotEmpty() }?.let { al -> DetailLine(Icons.Default.Alarm, al.joinToString(", ") { Guests.alarmWords(it) }, if (al.any { it.action == Alarm.DISPLAY }) "A notification on this phone" else null) }
                    if (vm.index.hasEventGuests) GuestsBlock(r, vm.me, state.busy, onAnswer = { vm.answer(it) }, onInviteAgain = { vm.inviteAgain() })
                    state.message?.let { NoticeLine(it, onDismiss = { vm.clearMessage() }) }
                    if (r.isLocal) Text("Waiting to be sent to the suite.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    val r = state.row
    if (askEdit && r != null) ScopeDialog("Change which events?", onOne = { askEdit = false; onEdit(r, Scope.ONE) }, onAll = { askEdit = false; onEdit(r, Scope.ALL) }, onDismiss = { askEdit = false })
    if (askDelete && r != null) {
        if (r.recurring) ScopeDialog("Delete which events?", oneLabel = "This event only", allLabel = "All events in the series", onOne = { askDelete = false; vm.delete(Scope.ONE) }, onAll = { askDelete = false; vm.delete(Scope.ALL) }, onDismiss = { askDelete = false }, destructive = true)
        else ConfirmDialog("Delete the event?", "“${r.title}” goes from the calendar, on every device.", "Delete", onConfirm = { askDelete = false; vm.delete(Scope.ALL) }, onDismiss = { askDelete = false }, destructive = true)
    }
}

/** The organizer and the guests with their answers; the account's own answer when it is a guest; "Send the invitation again" for the organizer. */
@Composable
private fun GuestsBlock(r: EventRow, me: String?, busy: Boolean, onAnswer: (String) -> Unit, onInviteAgain: () -> Unit) {
    if (r.attendees.isEmpty() && r.organizer == null) return
    val guest = Guests.isGuest(r, me)
    if (r.organizer != null && (!r.isOrganizer || r.attendees.isNotEmpty())) DetailLine(Icons.Default.Person, Guests.label(r.organizer) ?: "", if (r.isOrganizer) "Organizer (you)" else "Organizer")
    if (r.attendees.isNotEmpty()) {
        val going = r.attendees.count { it.rsvpStatus == Attendee.ACCEPTED }
        DetailLine(Icons.Default.Group, "${r.attendees.size} guest${if (r.attendees.size == 1) "" else "s"}", "$going going")
        Column(Modifier.padding(start = 40.dp).testTag("guest-list")) {
            r.attendees.forEach { a ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(Guests.label(a), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Guests.answerWords(a.rsvpStatus) + if (a.role == Attendee.OPTIONAL) " · optional" else "", style = MaterialTheme.typography.bodySmall,
                        color = when (a.rsvpStatus) { Attendee.ACCEPTED -> MaterialTheme.colorScheme.primary; Attendee.DECLINED -> MaterialTheme.colorScheme.error; else -> MaterialTheme.colorScheme.onSurfaceVariant })
                }
            }
        }
    }
    if (r.isLocal) return
    if (guest) {
        val mine = Guests.myAttendee(r, me)
        Text("Going? (as ${mine?.email})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("guest-answer")) {
            listOf(Attendee.ACCEPTED to "Yes", Attendee.TENTATIVE to "Maybe", Attendee.DECLINED to "No").forEach { (st, w) ->
                FilterChip(selected = mine?.rsvpStatus == st, onClick = { if (!busy) onAnswer(st) }, label = { Text(w) }, modifier = Modifier.testTag("answer-$st"))
            }
            if (busy) CircularProgressIndicator(Modifier.size(20.dp))
        }
        if (r.recurring) Text("The answer is for every event of the series.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    } else if (r.isOrganizer && r.attendees.isNotEmpty()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
            OutlinedButton(onClick = onInviteAgain, enabled = !busy, modifier = Modifier.testTag("invite-again")) { Icon(Icons.Default.MailOutline, null); Spacer(Modifier.width(8.dp)); Text("Send the invitation again") }
            if (busy) { Spacer(Modifier.width(8.dp)); CircularProgressIndicator(Modifier.size(20.dp)) }
        }
    }
}

private fun repeatWords(repeat: String?, rrule: String?): String = when (repeat) {
    "daily" -> "Every day"; "weekly" -> "Every week"; "monthly" -> "Every month"; "yearly" -> "Every year"
    "custom" -> "Repeats (${rrule ?: "a rule of its own"})"
    else -> "Repeats"
}

@Composable
private fun DetailLine(icon: ImageVector, text: String, sub: String?, onClick: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.padding(vertical = 8.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column { Text(text, style = MaterialTheme.typography.bodyLarge); sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
    }
}

@Composable
private fun ScopeDialog(title: String, oneLabel: String = "This event only", allLabel: String = "All events in the series", onOne: () -> Unit, onAll: () -> Unit, onDismiss: () -> Unit, destructive: Boolean = false) {
    val c = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
    AlertDialog(onDismissRequest = onDismiss, title = { Text(title) }, text = {
        Column {
            TextButton(onClick = onOne, modifier = Modifier.fillMaxWidth().testTag("scope-one")) { Text(oneLabel, color = c) }
            TextButton(onClick = onAll, modifier = Modifier.fillMaxWidth().testTag("scope-all")) { Text(allLabel, color = c) }
        }
    }, confirmButton = {}, dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

// ---- the form -------------------------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EventEditScreen(repo: CalendarRepository, calendar: String?, file: String?, recurrenceId: String?, scope: Scope, day: LocalDate?, onDone: () -> Unit, title: String? = null, notes: String? = null,
                    time: java.time.LocalTime? = null, allDay: Boolean = false, location: String? = null, suggestion: String? = null) {
    val vm: EventEditViewModel = viewModel(key = "event-edit/$calendar/$file/$recurrenceId/$scope/$day/${title.hashCode()}/$time/$allDay/$suggestion", factory = viewModelFactory { initializer { EventEditViewModel(repo, calendar, file, recurrenceId, scope, day, title = title, notes = notes, time = time, allDay = allDay, location = location, suggestion = suggestion) } })
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(state.saved) { if (state.saved) onDone() }
    Scaffold(topBar = {
        TopAppBar(title = { Text(when { vm.isNew -> "New event"; scope == Scope.ONE -> "This event only"; state.row?.recurring == true -> "All events in the series"; else -> "Edit event" }) },
            navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.Default.Close, "Cancel") } },
            actions = { IconButton(onClick = { vm.save() }, enabled = !state.loading) { Icon(Icons.Default.Check, "Save") } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().imePadding()) {
            state.error?.let { ErrorBanner(it) }
            if (state.loading) { LoadingBox(); return@Column }
            val f = state.form
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).widthIn(max = 720.dp).testTag("event-form")) {
                OutlinedTextField(value = f.title, onValueChange = { v -> vm.edit { it.copy(title = v) } }, label = { Text("Title") }, singleLine = true, modifier = Modifier.fillMaxWidth().testTag("field-title"))
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("All day", modifier = Modifier.weight(1f))
                    Switch(checked = f.allDay, onCheckedChange = { v -> vm.edit { it.copy(allDay = v) } }, modifier = Modifier.testTag("field-allday"))
                }
                WhenRow("Starts", f.startDate, f.startTime, f.allDay, "start",
                    onDate = { pickDate(context, f.startDate) { d -> vm.edit { it.copy(startDate = d) } } },
                    onTime = { pickTime(context, f.startTime) { t -> vm.edit { it.copy(startTime = t) } } })
                WhenRow("Ends", f.endDate, f.endTime, f.allDay, "end",
                    onDate = { pickDate(context, f.endDate) { d -> vm.edit { it.copy(endDate = d) } } },
                    onTime = { pickTime(context, f.endTime) { t -> vm.edit { it.copy(endTime = t) } } })
                Text("Times are this phone's (${ZoneId.systemDefault().id}).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
                if (vm.showsRepeat) Picker("Repeats", f.repeat, listOf("none" to "Never", "daily" to "Every day", "weekly" to "Every week", "monthly" to "Every month", "yearly" to "Every year") + if (f.repeat == "custom") listOf("custom" to "A rule of its own (kept)") else emptyList(), "repeat") { v -> vm.edit { it.copy(repeat = v) } }
                if (vm.movesCalendar && state.calendars.size > 1) Picker("Calendar", f.calendar ?: "", state.calendars.map { it.slug to it.name.ifBlank { it.slug } }, "calendar") { v -> vm.edit { it.copy(calendar = v) } }
                if (!vm.isNew && scope == Scope.ONE && state.row?.recurring == true && state.calendars.size > 1 && repo.index.canChangeCalendars)
                    Text("One occurrence cannot move to another calendar: edit All events in the series to move it.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = f.location, onValueChange = { v -> vm.edit { it.copy(location = v) } }, label = { Text("Where") }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("field-location"))
                OutlinedTextField(value = f.description, onValueChange = { v -> vm.edit { it.copy(description = v) } }, label = { Text("Notes") }, modifier = Modifier.fillMaxWidth().height(140.dp).testTag("field-description"))
                if (vm.showsAlarms) AlarmsEditor(f.alarms, onAdd = { vm.addAlarm(it) }, onRemove = { vm.removeAlarm(it) }, onAction = { i, a -> vm.setAlarmAction(i, a) })
                if (vm.showsGuests) GuestsEditor(f.guests, vm.editsGuests, state.guestError, organizer = state.row?.organizer, onAdd = { vm.addGuest(it) }, onRemove = { vm.removeGuest(it) }, onRole = { vm.toggleRole(it) })
                else if (!vm.isNew && scope == Scope.ONE && repo.index.hasEventGuests && f.guests.isNotEmpty())
                    Text("The guests are the series': change them under All events in the series.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                if (!vm.isNew && scope == Scope.ALL && state.row?.recurring == true) Text("A new start or repeat for the whole series puts every occurrence back where the rule says (occurrences changed or deleted one by one are lost).",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(80.dp))
            }
        }
    }
}

@Composable
private fun AlarmsEditor(alarms: List<Alarm>, onAdd: (Int) -> Unit, onRemove: (Int) -> Unit, onAction: (Int, String) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("alarms")) {
        Text("Reminders", style = MaterialTheme.typography.titleSmall)
        if (alarms.isEmpty()) Text("None", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        alarms.forEachIndexed { i, a ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.Alarm, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(8.dp))
                Text(Guests.alarmWords(a.copy(action = Alarm.DISPLAY)), modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                if (a.isPlain) {
                    FilterChip(selected = a.action == Alarm.DISPLAY, onClick = { onAction(i, Alarm.DISPLAY) }, label = { Text("Notify") }, modifier = Modifier.testTag("alarm-$i-display"))
                    Spacer(Modifier.width(4.dp))
                    FilterChip(selected = a.action == Alarm.EMAIL, onClick = { onAction(i, Alarm.EMAIL) }, label = { Text("Email") }, modifier = Modifier.testTag("alarm-$i-email"))
                }
                IconButton(onClick = { onRemove(i) }, modifier = Modifier.testTag("alarm-$i-remove")) { Icon(Icons.Default.Close, "Remove the reminder") }
            }
        }
        Box {
            TextButton(onClick = { adding = true }, modifier = Modifier.testTag("alarm-add")) { Icon(Icons.Default.Add, null); Spacer(Modifier.width(4.dp)); Text("Add a reminder") }
            DropdownMenu(expanded = adding, onDismissRequest = { adding = false }) {
                Guests.ALARM_CHOICES.forEach { m -> DropdownMenuItem(text = { Text(Guests.alarmWords(Alarm(m))) }, onClick = { adding = false; onAdd(m) }, modifier = Modifier.testTag("alarm-choice-$m")) }
            }
        }
    }
}

@Composable
private fun GuestsEditor(guests: List<Attendee>, editable: Boolean, error: String?, organizer: Person?, onAdd: (String) -> Boolean, onRemove: (String) -> Unit, onRole: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().padding(top = 12.dp).testTag("guests")) {
        Text("Guests", style = MaterialTheme.typography.titleSmall)
        if (!editable) Text("Only the organizer${Guests.label(organizer)?.let { " ($it)" } ?: ""} changes the guests.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        guests.forEach { g ->
            Row(Modifier.fillMaxWidth().testTag("guest-${g.email}"), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(Guests.label(g), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(Guests.answerWords(g.rsvpStatus), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (editable) {
                    FilterChip(selected = g.role == Attendee.OPTIONAL, onClick = { onRole(g.email) }, label = { Text("Optional") }, modifier = Modifier.testTag("guest-role-${g.email}"))
                    IconButton(onClick = { onRemove(g.email) }) { Icon(Icons.Default.Close, "Remove ${g.email}") }
                } else if (g.role == Attendee.OPTIONAL) Text("optional", style = MaterialTheme.typography.bodySmall)
            }
        }
        if (editable) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text("Add a guest's email") }, singleLine = true, isError = error != null,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Email, imeAction = androidx.compose.ui.text.input.ImeAction.Done),
                    keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (onAdd(text)) text = "" }),
                    modifier = Modifier.weight(1f).testTag("guest-field"))
                IconButton(onClick = { if (onAdd(text)) text = "" }, modifier = Modifier.testTag("guest-add")) { Icon(Icons.Default.Add, "Add the guest") }
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (guests.isNotEmpty()) Text("Saving mails the invitation (or what changed) from your address to every guest; anyone with an email address can be a guest.",
                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun WhenRow(label: String, date: LocalDate, time: LocalTime, allDay: Boolean, tag: String, onDate: () -> Unit, onTime: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(64.dp))
        OutlinedButton(onClick = onDate, modifier = Modifier.weight(1f).testTag("field-$tag-date")) { Text(date.format(DateTimeFormatter.ofPattern("EEE d MMM yyyy", Locale.getDefault()))) }
        if (!allDay) { Spacer(Modifier.width(8.dp)); OutlinedButton(onClick = onTime, modifier = Modifier.testTag("field-$tag-time")) { Text(time.format(DateTimeFormatter.ofPattern("HH:mm"))) } }
    }
}

@Composable
private fun Picker(label: String, value: String, options: List<Pair<String, String>>, tag: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, modifier = Modifier.width(80.dp))
        Box(Modifier.weight(1f)) {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("field-$tag")) { Text(options.firstOrNull { it.first == value }?.second ?: value) }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) { options.forEach { (k, w) -> DropdownMenuItem(text = { Text(w) }, onClick = { open = false; onPick(k) }) } }
        }
    }
}

private fun pickDate(context: android.content.Context, d: LocalDate, onPick: (LocalDate) -> Unit) {
    DatePickerDialog(context, { _, y, m, day -> onPick(LocalDate.of(y, m + 1, day)) }, d.year, d.monthValue - 1, d.dayOfMonth).show()
}

private fun pickTime(context: android.content.Context, t: LocalTime, onPick: (LocalTime) -> Unit) {
    TimePickerDialog(context, { _, h, m -> onPick(LocalTime.of(h, m)) }, t.hour, t.minute, DateFormat.is24HourFormat(context)).show()
}

// ---- invitations received -----------------------------------------------------------------------------------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InvitationsScreen(repo: CalendarRepository, onBack: () -> Unit, onOpen: (String, String) -> Unit) {
    val vm: InvitationsViewModel = viewModel(key = "calendar-invitations", factory = viewModelFactory { initializer { InvitationsViewModel(repo) } })
    val state by vm.state.collectAsStateWithLifecycle()
    Scaffold(topBar = {
        TopAppBar(title = { Text("Invitations") }, navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } },
            actions = { IconButton(onClick = { vm.load() }) { Icon(Icons.Default.Refresh, "Refresh") } })
    }) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !state.all, onClick = { vm.load(false) }, label = { Text("Waiting") }, modifier = Modifier.testTag("invitations-new"))
                FilterChip(selected = state.all, onClick = { vm.load(true) }, label = { Text("All") }, modifier = Modifier.testTag("invitations-all"))
            }
            state.message?.let { NoticeLine(it, onDismiss = { vm.clearMessage() }) }
            state.error?.let { ErrorBanner(it, onRetry = { vm.load() }) }
            when {
                state.loading && state.items.isEmpty() -> LoadingBox()
                state.items.isEmpty() -> EmptyState(if (state.all) "No invitations" else "No invitations waiting", detail = "Invitations from people of your suite show here.", icon = Icons.Default.MailOutline)
                else -> LazyColumn(Modifier.fillMaxSize().testTag("invitations-list")) {
                    items(state.items, key = { it.id }) { inv -> InvitationCard(inv, state.calendars, state.busy == inv.id, onAnswer = { a, cal -> vm.answer(inv, a, cal) }, onOpen = onOpen) }
                }
            }
        }
    }
}

@Composable
private fun InvitationCard(inv: Invitation, calendars: List<CalendarInfo>, busy: Boolean, onAnswer: (String, String?) -> Unit, onOpen: (String, String) -> Unit) {
    var target by remember(inv.id) { mutableStateOf(inv.calendar) }
    val row = EventRow(title = inv.title, start = inv.start ?: "", end = inv.end, allDay = inv.allDay)
    val span = EventTimes.span(row, ZoneId.systemDefault())
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp).testTag("invitation-${inv.id}")) {
        Text(inv.title.ifBlank { "(no title)" }, style = MaterialTheme.typography.titleMedium)
        span?.let { Text(EventTimes.describe(it) + if (inv.recurring) " · repeats" else "", style = MaterialTheme.typography.bodyMedium) }
        inv.location?.takeIf { it.isNotBlank() }?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Text("From ${Guests.label(inv.organizer) ?: "someone"}" + (inv.address?.let { " to $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(when (inv.state) { "new" -> "Not answered yet"; "accepted" -> "You said yes"; "tentative" -> "You said maybe"; "declined" -> "You said no"; "cancelled" -> "Cancelled by the organizer"; else -> inv.state },
            style = MaterialTheme.typography.labelMedium, color = if (inv.state == "cancelled") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
        if (inv.state != "cancelled") {
            if (calendars.size > 1) Picker("Put it in", target ?: calendars.first().slug, calendars.map { it.slug to it.name.ifBlank { it.slug } }, "invitation-${inv.id}-calendar") { target = it }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                listOf(Attendee.ACCEPTED to "Yes", Attendee.TENTATIVE to "Maybe", Attendee.DECLINED to "No").forEach { (st, w) ->
                    FilterChip(selected = inv.state == st, onClick = { if (!busy) onAnswer(st, target?.takeIf { calendars.size > 1 }) }, label = { Text(w) }, modifier = Modifier.testTag("invitation-${inv.id}-$st"))
                }
                if (busy) CircularProgressIndicator(Modifier.size(20.dp))
            }
        }
        if (inv.calendar != null && inv.file != null && inv.state != "declined") TextButton(onClick = { onOpen(inv.calendar, inv.file) }) { Text("Open in the calendar") }
    }
    HorizontalDivider()
}
