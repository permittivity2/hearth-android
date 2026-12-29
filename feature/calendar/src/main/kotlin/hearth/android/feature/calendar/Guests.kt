package hearth.android.feature.calendar

/** The guests of an event and the reminders, in words; the account's own place on a guest list. */
object Guests {
    private val ADDRESS = Regex("^[^\\s@<>\"]+@[^\\s@<>\"]+\\.[^\\s@<>\"]+$")

    /** "ann@example.org", "Ann Lee <ann@example.org>" or "\"Ann\" <ann@example.org>" -> the guest; null when it is no address. */
    fun parse(text: String): AttendeeWrite? {
        val t = text.trim().trimEnd(',', ';')
        if (t.isEmpty()) return null
        val m = Regex("^\"?([^\"<]*?)\"?\\s*<([^<>]+)>$").find(t)
        val (name, email) = if (m != null) m.groupValues[1].trim() to m.groupValues[2].trim() else "" to t
        if (!ADDRESS.matches(email)) return null
        return AttendeeWrite(email.lowercase(), name.ifBlank { null })
    }

    /** The list as written, each guest's answer kept from [had] by address (as the suite keeps it). */
    fun merge(list: List<AttendeeWrite>?, had: List<Attendee>): List<Attendee> =
        list.orEmpty().map { g -> val old = had.firstOrNull { it.email.equals(g.email, true) }; Attendee(g.email, g.name ?: old?.name, g.role, old?.rsvpStatus ?: Attendee.NEEDS_ACTION) }

    fun writes(list: List<Attendee>): List<AttendeeWrite> = list.map { AttendeeWrite(it.email, it.name, it.role) }

    fun answerWords(status: String?): String = when (status?.lowercase()) {
        Attendee.ACCEPTED -> "Going"
        Attendee.DECLINED -> "Not going"
        Attendee.TENTATIVE -> "Maybe"
        else -> "No answer yet"
    }

    fun label(p: Person?): String? = p?.let { if (!it.name.isNullOrBlank()) "${it.name} <${it.email}>" else it.email }
    fun label(a: Attendee): String = if (!a.name.isNullOrBlank()) "${a.name} (${a.email})" else a.email

    /**
     * The account's own line on [row]'s guest list: its address, else one at its own alias domain
     * (`<local>.<domain>`, where every masked address of the account lives).
     */
    fun myAttendee(row: EventRow, me: String?): Attendee? {
        val mine = me?.trim()?.lowercase()?.takeIf { it.contains('@') } ?: return null
        row.attendees.firstOrNull { it.email.equals(mine, true) }?.let { return it }
        val alias = mine.substringBefore('@') + "." + mine.substringAfter('@')
        return row.attendees.firstOrNull { it.email.lowercase().endsWith("@$alias") }
    }

    /** The organizer is someone else and the account is on the list: it answers Yes, Maybe or No. */
    fun isGuest(row: EventRow, me: String?): Boolean = !row.isOrganizer && row.organizer != null && myAttendee(row, me) != null

    private fun people(l: List<String>): String = if (l.size <= 2) l.joinToString(" and ") else "${l.size} guests"

    /** "Invitation sent to ann@example.org. Update sent to 2 guests." -- null when nothing was mailed. */
    fun words(n: Invitations): String? {
        val parts = buildList {
            if (n.sent.isNotEmpty()) add("Invitation sent to ${people(n.sent)}.")
            if (n.updated.isNotEmpty()) add("Update sent to ${people(n.updated)}.")
            if (n.cancelled.isNotEmpty()) add("Cancellation sent to ${people(n.cancelled)}.")
            n.error?.takeIf { it.isNotBlank() }?.let { add("Not all was mailed: $it") }
        }
        return parts.joinToString(" ").ifBlank { null }
    }

    /** "15 minutes before", "At the start", "1 day before", "1 hour after", with " (email)" for a mailed one. */
    fun alarmWords(a: Alarm): String {
        val m = a.minutesBefore
        val w = when {
            m == null -> "Set elsewhere (${a.trigger ?: "a time of its own"}), kept"
            m == 0 -> "At the start"
            else -> {
                val n = kotlin.math.abs(m)
                val amount = when {
                    n % 10080 == 0 -> plural(n / 10080, "week")
                    n % 1440 == 0 -> plural(n / 1440, "day")
                    n % 60 == 0 -> plural(n / 60, "hour")
                    else -> plural(n, "minute")
                }
                amount + if (m > 0) " before" else " after"
            }
        }
        return if (a.action == Alarm.EMAIL) "$w (email)" else w
    }
    private fun plural(n: Int, w: String) = "$n $w${if (n == 1) "" else "s"}"

    /** The choices of the form's "Add a reminder", in minutes before the start. */
    val ALARM_CHOICES: List<Int> = listOf(0, 5, 10, 15, 30, 60, 120, 1440, 2880, 10080)
}
