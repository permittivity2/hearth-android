package hearth.android.core.ui

import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Locale

/** 1234 -> "1.2 kB"; null -> "". */
fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes < 0) return ""
    if (bytes < 1000) return "$bytes B"
    val units = arrayOf("kB", "MB", "GB", "TB")
    var v = bytes.toDouble()
    var i = -1
    while (v >= 1000 && i < units.size - 1) { v /= 1000; i++ }
    return if (v >= 100) String.format(Locale.US, "%.0f %s", v, units[i]) else String.format(Locale.US, "%.1f %s", v, units[i])
}

/** The API's ISO 8601 stamps, and the notes app's "2026-12-20 10:00:00+00", as an Instant; null when neither. */
fun parseStamp(s: String?): Instant? {
    if (s.isNullOrBlank()) return null
    runCatching { return Instant.parse(s) }
    runCatching { return OffsetDateTime.parse(s).toInstant() }
    val t = s.trim().replace(' ', 'T')
    runCatching { return OffsetDateTime.parse(if (Regex("[+-]\\d{2}$").containsMatchIn(t)) "$t:00" else t).toInstant() }
    runCatching { return Instant.parse(if (t.endsWith("Z")) t else "${t}Z") }
    return try { ZonedDateTime.parse(t).toInstant() } catch (_: DateTimeParseException) { null }
}

/** Today: the time; this year: "24 Dec"; else "24 Dec 2025". */
fun formatStamp(s: String?, zone: ZoneId = ZoneId.systemDefault(), now: Instant = Instant.now()): String {
    val instant = parseStamp(s) ?: return s ?: ""
    val local = instant.atZone(zone)
    val today = now.atZone(zone).toLocalDate()
    return when {
        local.toLocalDate() == today -> local.format(DateTimeFormatter.ofPattern("HH:mm"))
        local.year == today.year -> local.format(DateTimeFormatter.ofPattern("d MMM"))
        else -> local.format(DateTimeFormatter.ofPattern("d MMM yyyy"))
    }
}

fun formatStampLong(s: String?, zone: ZoneId = ZoneId.systemDefault()): String {
    val instant = parseStamp(s) ?: return s ?: ""
    return instant.atZone(zone).format(DateTimeFormatter.ofPattern("EEE d MMM yyyy, HH:mm"))
}

fun LocalDate.isToday(): Boolean = this == LocalDate.now()
