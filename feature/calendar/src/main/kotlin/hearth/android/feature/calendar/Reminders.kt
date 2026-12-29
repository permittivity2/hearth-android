package hearth.android.feature.calendar

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import hearth.android.core.api.HearthJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** One reminder to raise on the phone: [at] (epoch millis) for the occurrence [calendar]/[file] ([rid]). */
@Serializable
data class Reminder(val key: String, val at: Long, val calendar: String, val file: String, val rid: String? = null, val title: String, val text: String)

/**
 * The phone's reminders, planned from the copy: every `display` alarm of an occurrence (an `email` one is the suite's to
 * send) whose moment falls between now and [Reminders.HORIZON] ahead. Alarms the suite sent as a trigger of their own
 * (`-PT15M` before the end, a fixed time) are honoured too, read as RFC 5545 has them.
 */
object Reminders {
    val HORIZON: Duration = Duration.ofDays(7)
    const val MAX = 60

    fun plan(rows: List<EventRow>, now: Instant, zone: ZoneId, horizon: Duration = HORIZON): List<Reminder> {
        val until = now.plus(horizon)
        val out = LinkedHashMap<String, Reminder>()
        for (r in rows) {
            val alarms = r.alarms ?: continue
            val span = EventTimes.span(r, zone) ?: continue
            val start = if (span.allDay) span.startDate.atStartOfDay(zone).toInstant() else span.start!!.toInstant()
            val end = if (span.allDay) span.endDateExclusive.atStartOfDay(zone).toInstant() else span.end!!.toInstant()
            for (a in alarms) {
                if (a.action != Alarm.DISPLAY) continue
                val at = momentOf(a, start, end) ?: continue
                if (!at.isAfter(now) || at.isAfter(until)) continue
                val key = "${r.key}@${at.epochSecond}"
                out[key] = Reminder(key, at.toEpochMilli(), r.calendar, r.file, EventTimes.occurrenceKey(r).takeIf { r.recurring }, r.title.ifBlank { "(no title)" }, textOf(r, span, a))
            }
        }
        return out.values.sortedBy { it.at }.take(MAX)
    }

    /** When the alarm rings: minutes before the start, else its trigger (a duration from the start or end, or a UTC time). */
    fun momentOf(a: Alarm, start: Instant, end: Instant): Instant? {
        a.minutesBefore?.let { return start.minus(Duration.ofMinutes(it.toLong())) }
        val t = a.trigger?.trim() ?: return null
        if (Regex("^\\d{8}T\\d{6}Z$").matches(t)) return runCatching { LocalDateTime.parse(t, DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")).toInstant(ZoneOffset.UTC) }.getOrNull()
        val d = duration(t) ?: return null
        return (if (a.related.equals("end", true)) end else start).plus(d)
    }

    /** An RFC 5545 duration: `-PT15M`, `P1D`, `-P1W`, `-P1DT2H30M`. */
    fun duration(s: String): Duration? {
        val m = Regex("^([+-])?P(?:(\\d+)W)?(?:(\\d+)D)?(?:T(?:(\\d+)H)?(?:(\\d+)M)?(?:(\\d+)S)?)?$").find(s.uppercase()) ?: return null
        val g = m.groupValues
        if (g.drop(2).all { it.isEmpty() }) return null
        fun n(i: Int) = g[i].ifEmpty { "0" }.toLong()
        val d = Duration.ofDays(n(2) * 7 + n(3)).plusHours(n(4)).plusMinutes(n(5)).plusSeconds(n(6))
        return if (g[1] == "-") d.negated() else d
    }

    private fun textOf(r: EventRow, span: EventTimes.Span, a: Alarm): String {
        val day = if (span.allDay) span.startDate else span.start!!.toLocalDate()
        val words = EventTimes.describe(span, if (day == LocalDate.now(span.start?.zone ?: ZoneId.systemDefault())) day else null)
        return listOfNotNull(words, r.location?.takeIf { it.isNotBlank() }).joinToString(" · ")
    }
}

/**
 * Sets the phone's alarms for the reminders of one account (exact when the system grants it without asking -- USE_EXACT_ALARM,
 * a calendar's -- else inexact; allowed while idle either way; no permission is ever asked for), cancels
 * the ones no longer planned, and keeps the plan so a restart of the phone sets them again. A notification channel
 * "Event reminders"; tapping a reminder opens the event (the app's main activity with [ACTION_OPEN_EVENT]).
 */
object ReminderScheduler {
    const val CHANNEL = "event-reminders"
    const val ACTION_OPEN_EVENT = "hearth.android.app.OPEN_EVENT"
    const val EXTRA_ACCOUNT = "hearth.open_account"
    const val EXTRA_CALENDAR = "hearth.open_calendar"
    const val EXTRA_FILE = "hearth.open_file"
    const val EXTRA_RID = "hearth.open_rid"
    private const val EXTRA_REMINDER = "hearth.reminder"
    private const val PREFS = "calendar-reminders"
    private val listSer = ListSerializer(Reminder.serializer())

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    fun planned(context: Context, baseDomain: String): List<Reminder> =
        prefs(context).getString("plan.$baseDomain", null)?.let { runCatching { HearthJson.decodeFromString(listSer, it) }.getOrNull() } ?: emptyList()

    private fun intentOf(context: Context, baseDomain: String, r: Reminder?, key: String): Intent =
        Intent(context, ReminderReceiver::class.java).setData(Uri.parse("hearth-reminder://${Uri.encode(baseDomain)}/${Uri.encode(key)}")).apply {
            putExtra(EXTRA_ACCOUNT, baseDomain)
            r?.let { putExtra(EXTRA_REMINDER, HearthJson.encodeToString(Reminder.serializer(), it)) }
        }

    /** The plan of [baseDomain] becomes [list]: alarms of reminders gone are cancelled, the rest set (again). */
    fun reschedule(context: Context, baseDomain: String, list: List<Reminder>) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        val old = planned(app, baseDomain)
        val keep = list.map { it.key }.toSet()
        old.filter { it.key !in keep }.forEach { cancel(app, am, baseDomain, it.key) }
        list.forEach { r ->
            val pi = PendingIntent.getBroadcast(app, 0, intentOf(app, baseDomain, r, r.key), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val exact = Build.VERSION.SDK_INT < 31 || runCatching { am.canScheduleExactAlarms() }.getOrDefault(false)
            runCatching { if (exact) am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi) else am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi) }
                .onFailure { runCatching { am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.at, pi) } }
        }
        prefs(app).edit().putString("plan.$baseDomain", HearthJson.encodeToString(listSer, list))
            .putStringSet("accounts", (prefs(app).getStringSet("accounts", emptySet()).orEmpty() + baseDomain)).apply()
    }

    /** The account went (detached or signed out): none of its reminders rings. */
    fun cancelAll(context: Context, baseDomain: String) {
        val app = context.applicationContext
        val am = app.getSystemService(AlarmManager::class.java) ?: return
        planned(app, baseDomain).forEach { cancel(app, am, baseDomain, it.key) }
        prefs(app).edit().remove("plan.$baseDomain").putStringSet("accounts", prefs(app).getStringSet("accounts", emptySet()).orEmpty() - baseDomain).apply()
    }

    private fun cancel(context: Context, am: AlarmManager, baseDomain: String, key: String) {
        PendingIntent.getBroadcast(context, 0, intentOf(context, baseDomain, null, key), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_NO_CREATE)?.let { runCatching { am.cancel(it); it.cancel() } }
    }

    /** After a restart: every account's plan set again (alarms do not outlive a reboot). */
    fun restore(context: Context) {
        val now = System.currentTimeMillis()
        prefs(context).getStringSet("accounts", emptySet()).orEmpty().forEach { bd -> reschedule(context, bd, planned(context, bd).filter { it.at > now }) }
    }

    fun channel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Event reminders", NotificationManager.IMPORTANCE_HIGH).apply { description = "The reminders of your calendar's events" },
        )
    }

    fun notificationId(baseDomain: String, key: String): Int = ((baseDomain.hashCode() * 31 + key.hashCode()) and 0x7ffffffe) or 2

    /** The reminder rings: a notification that opens the event (the permission is checked first, on Android 13 and later). */
    @android.annotation.SuppressLint("MissingPermission")
    internal fun show(context: Context, intent: Intent) {
        val bd = intent.getStringExtra(EXTRA_ACCOUNT) ?: return
        val r = intent.getStringExtra(EXTRA_REMINDER)?.let { runCatching { HearthJson.decodeFromString(Reminder.serializer(), it) }.getOrNull() } ?: return
        // a reminder hours late (the phone was off) is no reminder any more
        if (System.currentTimeMillis() - r.at > Duration.ofHours(6).toMillis()) return
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        channel(context)
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            action = ACTION_OPEN_EVENT
            data = Uri.parse("hearth-event://${Uri.encode(bd)}/${Uri.encode(r.key)}")
            putExtra(EXTRA_ACCOUNT, bd); putExtra(EXTRA_CALENDAR, r.calendar); putExtra(EXTRA_FILE, r.file); putExtra(EXTRA_RID, r.rid)
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        } ?: return
        val id = notificationId(bd, r.key)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(r.title)
            .setContentText(r.text)
            .setSubText(bd)
            .setWhen(r.at).setShowWhen(true)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAutoCancel(true)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(id, n) }
    }
}

/** A reminder's alarm rang, or the phone restarted (the alarms are set again). */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> ReminderScheduler.restore(context)
            else -> ReminderScheduler.show(context, intent)
        }
    }
}

/** An event a reminder's notification asked to open, waiting for the screens of account [baseDomain]. */
data class OpenEvent(val baseDomain: String, val calendar: String, val file: String, val rid: String?)

/** Where the main activity leaves an [OpenEvent] for the home screen to follow ([FollowCalendarLinks]). */
object CalendarLinks {
    val pending = kotlinx.coroutines.flow.MutableStateFlow<OpenEvent?>(null)

    /** The intent of a tapped reminder, or null when it is none. */
    fun of(intent: Intent?): OpenEvent? {
        if (intent?.action != ReminderScheduler.ACTION_OPEN_EVENT) return null
        val bd = intent.getStringExtra(ReminderScheduler.EXTRA_ACCOUNT) ?: return null
        val cal = intent.getStringExtra(ReminderScheduler.EXTRA_CALENDAR) ?: return null
        val file = intent.getStringExtra(ReminderScheduler.EXTRA_FILE) ?: return null
        return OpenEvent(bd, cal, file, intent.getStringExtra(ReminderScheduler.EXTRA_RID)?.ifBlank { null })
    }
}
