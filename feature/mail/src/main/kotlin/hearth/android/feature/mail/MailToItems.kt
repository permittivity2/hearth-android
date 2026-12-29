package hearth.android.feature.mail

import hearth.android.core.api.CalendarSuggestion
import hearth.android.core.api.MailHeader
import hearth.android.core.api.MailMessage
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.TemporalAdjusters

/** A new event's form as a message fills it (0.9.0): nothing is saved until the person presses Save. */
data class EventPrefill(
    val title: String,
    val notes: String? = null,
    /** Null: today, at the next whole hour. */
    val date: LocalDate? = null,
    val time: LocalTime? = null,
    val allDay: Boolean = false,
    val location: String? = null,
    /** The suggestion it came from, when the suite's calendar AI proposed it. */
    val suggestion: String? = null,
)

/** A message as a note (0.9.0): the title is the subject, the body who sent it, when, and the text; the message named by its id in words. */
object MailToNote {
    fun title(m: MailMessage): String = m.subject?.trim()?.takeIf { it.isNotEmpty() }?.take(250) ?: "(no subject)"

    fun body(m: MailMessage, max: Int = 60_000): String = buildString {
        m.from?.let { append("**From:** ").append(it).append("  \n") }
        m.to?.takeIf { it.isNotBlank() }?.let { append("**To:** ").append(it).append("  \n") }
        m.cc?.takeIf { it.isNotBlank() }?.let { append("**Cc:** ").append(it).append("  \n") }
        m.date?.let { append("**Date:** ").append(it).append("  \n") }
        append("**Subject:** ").append(title(m)).append("\n\n")
        val text = m.text.orEmpty().replace("\r\n", "\n").trim()
        append(if (text.length > max) text.take(max).trimEnd() + "\n\n(cut here: the message goes on)" else text.ifEmpty { "(the message has no text)" })
        if (m.attachments.isNotEmpty()) append("\n\nAttachments: ").append(m.attachments.joinToString(", ") { it.name ?: "attachment ${it.index}" })
        append("\n\n---\n")
        append("From mail: ").append(m.mailbox).append(", message ").append(m.uid)
        m.messageId?.let { append(", Message-ID ").append(it) }
        append("\n")
    }
}

/**
 * The calendar entry of a message: the suite's AI proposal when there is one for it (matched by subject and sender,
 * the only handles `calendar-suggestions` gives), else a form filled by plain rules (DateGuess), no AI.
 */
object MailToEvent {
    fun normSubject(s: String?): String = MailLink.eventTitle(s).lowercase().replace(Regex("\\s+"), " ").trim()

    /**
     * The suggestion for this message: the one naming it (hearthd 0.122.0: its mailbox and uid, else its Message-ID),
     * else -- an older suite -- the same subject (Re:/Fwd: aside) and, when both say one, the same sender address.
     */
    fun match(h: MailHeader, items: List<CalendarSuggestion>, messageId: String? = null, mailbox: String = "INBOX"): CalendarSuggestion? {
        items.firstOrNull { s -> s.uid != null && s.uid == h.uid && s.mailbox.equals(mailbox, ignoreCase = true) }?.let { return it }
        val mid = messageId?.trim('<', '>', ' ')?.lowercase()
        if (mid != null) items.firstOrNull { s -> s.messageId?.trim('<', '>', ' ')?.lowercase() == mid }?.let { return it }
        // an item that names another message is never this one's
        val subj = normSubject(h.subject)
        val from = MailRepository.addressOf(h.from)?.lowercase()
        return items.firstOrNull { s ->
            s.uid == null && normSubject(s.subject) == subj && subj.isNotEmpty() &&
                (from == null || s.sender.isNullOrBlank() || MailRepository.addressOf(s.sender)?.lowercase() == from)
        }
    }

    fun fromSuggestion(s: CalendarSuggestion, m: MailMessage? = null): EventPrefill {
        val w = s.whenText.orEmpty().trim()
        val date = runCatching { LocalDate.parse(w.take(10)) }.getOrNull()
        val time = if (w.length > 10) runCatching { LocalTime.parse(w.substring(11).trim().take(5)) }.getOrNull() else null
        return EventPrefill(title = s.title?.takeIf { it.isNotBlank() } ?: MailLink.eventTitle(s.subject), notes = m?.let { MailLink.eventNotes(it, max = 400) },
            date = date, time = time, allDay = date != null && time == null, location = s.where?.takeIf { it.isNotBlank() }, suggestion = s.token)
    }

    /** Without AI: the subject, then the text, for a date and a time (DateGuess); nothing found: today at the next hour. */
    fun byRules(m: MailMessage, now: LocalDateTime = LocalDateTime.now()): EventPrefill {
        val inSubject = DateGuess.find(m.subject.orEmpty(), now)
        val inText = DateGuess.find(DateGuess.ownText(m.text.orEmpty()), now)
        // the subject's date first; its time from the text when the text says the same day with a time ("review 31 Dec" + "31 Dec, 9:30 am")
        val found = when {
            inSubject == null -> inText
            inSubject.time == null && inText?.date == inSubject.date && inText.time != null -> inText
            else -> inSubject
        }
        return EventPrefill(title = MailLink.eventTitle(m.subject), notes = MailLink.eventNotes(m, max = 400),
            date = found?.date, time = found?.time, allDay = found != null && found.time == null)
    }
}

/**
 * A date and a time in plain words, found by rules (no AI): "tomorrow 3pm", "today at 10:30", "tonight", a weekday
 * ("Friday 2 pm", "next Tuesday"), "12/31" (month first) or "12/31/2026", "31 Dec 2026", "Dec 31", "December 31, 2026",
 * "2026-12-31", with a time near it ("3pm", "3:30 p.m.", "15:00", "noon"). The first date in the text wins; a time alone
 * is today's (tomorrow's once past).
 */
object DateGuess {
    data class Found(val date: LocalDate, val time: LocalTime?)

    private val months = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MON = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sep(?:t(?:ember)?)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)\\.?"
    private val days = listOf("monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday")

    private val iso = Regex("\\b(\\d{4})-(\\d{2})-(\\d{2})\\b")
    private val numeric = Regex("(?<![\\d/])(\\d{1,2})/(\\d{1,2})(?:/(\\d{4}|\\d{2}))?(?![\\d/])")
    private val dayMonth = Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MON(?:,?\\s+(\\d{4}))?\\b")
    private val monthDay = Regex("(?i)\\b$MON\\s+(\\d{1,2})(?:st|nd|rd|th)?\\b(?:,?\\s+(\\d{4})\\b)?")
    private val relative = Regex("(?i)\\b(today|tonight|tomorrow)\\b")
    private val weekday = Regex("(?i)\\b(?:(next|this|on)\\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)s?\\b")
    private val ampm = Regex("(?i)\\b(\\d{1,2})(?:[:.](\\d{2}))?\\s*([ap])\\.?\\s?m\\b\\.?")
    private val clock24 = Regex("(?<![\\d:/.-])([01]?\\d|2[0-3]):([0-5]\\d)(?![\\d:])")
    private val noon = Regex("(?i)\\b(noon|midday)\\b")

    private data class Hit(val start: Int, val end: Int, val date: LocalDate, val defaultTime: LocalTime? = null)

    /** The text of the message itself: quoted lines (">") and the "On ... wrote:" line of a reply left out. */
    fun ownText(text: String, max: Int = 4000): String = text.lines()
        .takeWhile { l -> !Regex("^\\s*On .+ wrote:\\s*$").matches(l) && !l.trim().startsWith("---------- Forwarded message") }
        .filterNot { it.trimStart().startsWith(">") }.joinToString("\n").take(max)

    fun find(text: String, now: LocalDateTime = LocalDateTime.now()): Found? {
        if (text.isBlank()) return null
        val today = now.toLocalDate()
        val hits = mutableListOf<Hit>()
        iso.findAll(text).forEach { m -> date(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())?.let { hits += Hit(m.range.first, m.range.last, it) } }
        numeric.findAll(text).forEach { m ->
            val mo = m.groupValues[1].toInt(); val d = m.groupValues[2].toInt()
            val y = m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt()?.let { if (it < 100) 2000 + it else it }
            withYear(mo, d, y, today)?.let { hits += Hit(m.range.first, m.range.last, it) }
        }
        dayMonth.findAll(text).forEach { m -> monthOf(m.groupValues[2])?.let { mo -> withYear(mo, m.groupValues[1].toInt(), m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt(), today)?.let { hits += Hit(m.range.first, m.range.last, it) } } }
        monthDay.findAll(text).forEach { m -> monthOf(m.groupValues[1])?.let { mo -> withYear(mo, m.groupValues[2].toInt(), m.groupValues[3].takeIf { it.isNotEmpty() }?.toInt(), today)?.let { hits += Hit(m.range.first, m.range.last, it) } } }
        relative.findAll(text).forEach { m ->
            when (m.groupValues[1].lowercase()) {
                "today" -> hits += Hit(m.range.first, m.range.last, today)
                "tonight" -> hits += Hit(m.range.first, m.range.last, today, LocalTime.of(19, 0))
                "tomorrow" -> hits += Hit(m.range.first, m.range.last, today.plusDays(1))
            }
        }
        weekday.findAll(text).forEach { m ->
            val dow = DayOfWeek.of(days.indexOf(m.groupValues[2].lowercase()) + 1)
            val next = m.groupValues[1].equals("next", ignoreCase = true)
            val d = if (next) today.with(TemporalAdjusters.next(dow)) else today.with(TemporalAdjusters.nextOrSame(dow))
            hits += Hit(m.range.first, m.range.last, d)
        }
        val times = times(text)
        val first = hits.minByOrNull { it.start }
        if (first == null) {
            // a time alone: today's, tomorrow's once it has passed
            val t = times.minByOrNull { it.first }?.third ?: return null
            return Found(if (t.isAfter(now.toLocalTime())) today else today.plusDays(1), t)
        }
        // a time near the date (just after it, or a little before: "3pm on Friday"); hits of the same date stretch the window
        val near = times.filter { (s, e, _) -> s >= first.end - 1 && s - first.end <= 40 || e <= first.start && first.start - e <= 25 }.minByOrNull { (s, _, _) -> kotlin.math.abs(s - first.end) }
        return Found(first.date, near?.third ?: first.defaultTime)
    }

    private fun times(text: String): List<Triple<Int, Int, LocalTime>> {
        val out = mutableListOf<Triple<Int, Int, LocalTime>>()
        ampm.findAll(text).forEach { m ->
            var h = m.groupValues[1].toInt(); val min = m.groupValues[2].takeIf { it.isNotEmpty() }?.toInt() ?: 0
            if (h !in 1..12 || min > 59) return@forEach
            val pm = m.groupValues[3].equals("p", ignoreCase = true)
            if (pm && h != 12) h += 12; if (!pm && h == 12) h = 0
            out += Triple(m.range.first, m.range.last, LocalTime.of(h, min))
        }
        clock24.findAll(text).forEach { m -> if (out.none { it.first <= m.range.first && m.range.first <= it.second }) out += Triple(m.range.first, m.range.last, LocalTime.of(m.groupValues[1].toInt(), m.groupValues[2].toInt())) }
        noon.findAll(text).forEach { m -> out += Triple(m.range.first, m.range.last, LocalTime.NOON) }
        return out
    }

    private fun monthOf(word: String): Int? = months.indexOf(word.lowercase().take(3)).takeIf { it >= 0 }?.plus(1)
    private fun date(y: Int, m: Int, d: Int): LocalDate? = runCatching { LocalDate.of(y, m, d) }.getOrNull()

    /** A date without a year is this year's, or next year's once it is more than two months gone. */
    private fun withYear(month: Int, day: Int, year: Int?, today: LocalDate): LocalDate? {
        if (month !in 1..12 || day !in 1..31) return null
        if (year != null) return date(year, month, day)
        val d = date(today.year, month, day) ?: return null
        return if (d.isBefore(today.minusMonths(2))) date(today.year + 1, month, day) else d
    }
}
