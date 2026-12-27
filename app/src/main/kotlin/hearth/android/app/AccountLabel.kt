package hearth.android.app

/**
 * The active account in the mail list's header: `username@basedomain` in full when it fits, else shortened as
 * `use..@exampl..org` -- the first three characters of the name, "..", "@", as much of the domain's start as fits, "..",
 * the domain's last three characters. Pure: the screen measures, this decides.
 */
object AccountLabel {
    /** The shortened form with [domainChars] characters of the domain's start; a name of three or fewer is kept whole. */
    fun shortened(address: String, domainChars: Int): String {
        val at = address.lastIndexOf('@')
        if (at < 0) return address
        val user = address.substring(0, at)
        val domain = address.substring(at + 1)
        val head = if (user.length <= 3) user else user.take(3) + ".."
        val tail = domain.takeLast(3)
        // nothing left to cut out of the domain: it is whole
        if (domainChars + 3 >= domain.length) return "$head@$domain"
        return "$head@${domain.take(domainChars.coerceAtLeast(0))}..$tail"
    }

    /**
     * The longest label that [fits]: the full address, then the shortened forms from the most of the domain to none of
     * it. When even the shortest does not fit, the shortest (the row clips it).
     */
    fun fit(address: String, fits: (String) -> Boolean): String {
        if (fits(address)) return address
        val domain = address.substringAfterLast('@', "")
        for (n in (domain.length - 1) downTo 0) {
            val s = shortened(address, n)
            if (s != address && fits(s)) return s
        }
        return shortened(address, 0)
    }

    /** By character count (tests, and a first guess before the screen measures). */
    fun fitChars(address: String, maxChars: Int): String = fit(address) { it.length <= maxChars }
}

/** One attached account as the switcher lists it. */
data class AccountRow(val baseDomain: String, val address: String, val unread: Long, val active: Boolean)

/** The numbers the switcher shows. */
object UnreadSummary {
    /** The unread of every account but the active one: the red number beside the drop-down (0 hides it). */
    fun othersTotal(rows: List<AccountRow>): Long = rows.filterNot { it.active }.sumOf { it.unread.coerceAtLeast(0) }

    /** The rows in the order they were attached, the active one marked. */
    fun rows(accounts: List<Pair<String, String>>, unread: Map<String, Long?>, active: String?): List<AccountRow> =
        accounts.map { (bd, address) -> AccountRow(bd, address, unread[bd] ?: 0L, bd == active) }

    /** What a row's count says: nothing for 0, the number, 999+ beyond. */
    fun badge(n: Long): String? = when { n <= 0 -> null; n > 999 -> "999+"; else -> n.toString() }
}
