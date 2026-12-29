package hearth.android.app.home

import android.content.SharedPreferences

/**
 * The order of the home tabs (0.8.0): Gardner's default -- Search, Mail, Chat, Calendar, Drive, Contacts, Notes -- with
 * Settings always last; a long press on a tab moves it left or right, and the order is kept per account on this phone.
 * Mail stays the tab the app opens on, wherever it stands. The keys are the tabs' route roots.
 */
object TabOrder {
    const val SEARCH = "search"
    const val MAIL = "mail"
    const val CHAT = "chat"
    const val CALENDAR = "calendar"
    const val DRIVE = "drive"
    const val CONTACTS = "contacts"
    const val NOTES = "notes"
    const val SETTINGS = "settings"

    val DEFAULT = listOf(SEARCH, MAIL, CHAT, CALENDAR, DRIVE, CONTACTS, NOTES)

    /**
     * The tabs to show, in order: the saved order's keys that are [available] first (a tab the suite no longer offers is
     * skipped, kept in the saved list), then the available ones it does not name in the default order, Settings last.
     */
    fun arrange(available: Collection<String>, saved: List<String>?): List<String> {
        val avail = available.toSet()
        val out = mutableListOf<String>()
        (saved.orEmpty() + DEFAULT + available).forEach { k -> if (k != SETTINGS && k in avail && k !in out) out += k }
        if (SETTINGS in avail) out += SETTINGS
        return out
    }

    /** Whether [key] can move by [delta] in [shown] (Settings never moves, and nothing passes it). */
    fun canMove(shown: List<String>, key: String, delta: Int): Boolean {
        if (key == SETTINGS) return false
        val i = shown.indexOf(key)
        val j = i + delta
        return i >= 0 && j >= 0 && j < shown.size && shown[j] != SETTINGS
    }

    /**
     * [key] moved one place ([delta] -1 left, +1 right) among the [shown] tabs; the answer is the full order to save --
     * the shown ones as now arranged, then whatever of [saved] is not shown (a tab of a feature the suite turned off keeps
     * its memory).
     */
    fun move(shown: List<String>, saved: List<String>?, key: String, delta: Int): List<String> {
        if (!canMove(shown, key, delta)) return save(shown, saved)
        val list = shown.toMutableList()
        val i = list.indexOf(key)
        list.removeAt(i)
        list.add(i + delta, key)
        return save(list, saved)
    }

    private fun save(shown: List<String>, saved: List<String>?): List<String> =
        shown.filter { it != SETTINGS } + saved.orEmpty().filter { it !in shown && it != SETTINGS }

    fun encode(order: List<String>): String = order.joinToString(",")
    fun decode(s: String?): List<String>? = s?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() }
}

/** Where each account's tab order is kept on the phone (plain preferences, nothing secret). */
class TabOrderStore(private val prefs: SharedPreferences) {
    fun load(baseDomain: String): List<String>? = TabOrder.decode(prefs.getString(key(baseDomain), null))
    fun save(baseDomain: String, order: List<String>) { prefs.edit().putString(key(baseDomain), TabOrder.encode(order)).apply() }
    fun reset(baseDomain: String) { prefs.edit().remove(key(baseDomain)).apply() }
    private fun key(bd: String) = "tabs.$bd"
}
