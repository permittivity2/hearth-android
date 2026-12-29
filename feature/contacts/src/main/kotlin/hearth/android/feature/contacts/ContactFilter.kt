package hearth.android.feature.contacts

import java.text.Normalizer

/** The list's search, filters and A-Z sections, on the phone's copy: fast, and the same offline. */
object ContactFilter {
    /** "Ann Other", "ann@example.com", "555 0100", "Acme": every word typed must be somewhere in the card. */
    fun matches(c: Contact, query: String): Boolean {
        val words = fold(query).split(Regex("\\s+")).filter { it.isNotBlank() }
        if (words.isEmpty()) return true
        val hay = fold(listOfNotNull(c.name, c.nickname, c.org, c.title, c.email, c.tel).joinToString(" ") + " " +
            c.emails.joinToString(" ") { it.value } + " " + c.tels.joinToString(" ") { it.value } + " " + c.labels.joinToString(" "))
        val digits = (c.tels.map { it.value } + listOfNotNull(c.tel)).joinToString(" ") { it.filter(Char::isDigit) }
        return words.all { w -> hay.contains(w) || (w.length >= 3 && w.all(Char::isDigit) && digits.contains(w)) }
    }

    fun apply(all: List<Contact>, query: String, label: String?, favoritesOnly: Boolean): List<Contact> =
        all.filter { c -> (!favoritesOnly || c.starred) && (label == null || label in c.labels) && matches(c, query) }
            .sortedWith(compareBy({ sortKey(it) }, { it.shownName.lowercase() }))

    /** The labels in use with their counts, as `contacts-labels` gives them (for an offline list). */
    fun labels(all: List<Contact>): List<LabelCount> =
        all.flatMap { it.labels }.filter { it.isNotBlank() && !it.equals("Starred", true) }.groupingBy { it }.eachCount().map { LabelCount(it.key, it.value) }.sortedBy { it.name.lowercase() }

    /** The letter a card is filed under: its name's first letter without accents, "#" for a digit or a sign. */
    fun letterOf(c: Contact): Char {
        val first = fold(c.shownName).firstOrNull { !it.isWhitespace() } ?: return '#'
        return if (first in 'a'..'z') first.uppercaseChar() else if (first.isLetter()) first.uppercaseChar() else '#'
    }

    private fun sortKey(c: Contact): String { val l = letterOf(c); return (if (l == '#') "￿" else "") + fold(c.shownName) }

    /** A list row: a section's letter, or a card. */
    sealed interface Row { data class Header(val title: String) : Row; data class Card(val contact: Contact, val section: String) : Row }

    /**
     * The rows the list shows: Favorites first (when nothing narrows the list), then a header per letter. [letters]
     * maps each letter to its header's index, for the A-Z bar.
     */
    data class Sections(val rows: List<Row>, val letters: Map<Char, Int>)

    fun sections(sorted: List<Contact>, showFavorites: Boolean): Sections {
        val rows = mutableListOf<Row>()
        val letters = linkedMapOf<Char, Int>()
        val favs = if (showFavorites) sorted.filter { it.starred } else emptyList()
        if (favs.isNotEmpty()) { letters['★'] = rows.size; rows += Row.Header("Favorites"); favs.forEach { rows += Row.Card(it, "fav") } }
        var current: Char? = null
        for (c in sorted) {
            val l = letterOf(c)
            if (l != current) { current = l; letters[l] = rows.size; rows += Row.Header(l.toString()) }
            rows += Row.Card(c, l.toString())
        }
        return Sections(rows, letters)
    }

    /** The A-Z bar's letters: A to Z and #, with ★ first when there are favorites. */
    fun bar(hasFavorites: Boolean): List<Char> = (if (hasFavorites) listOf('★') else emptyList()) + ('A'..'Z').toList() + '#'

    /** The header to jump to for [letter]: its own, else the next letter that has cards, else the last. */
    fun jumpIndex(s: Sections, letter: Char, bar: List<Char>): Int? {
        s.letters[letter]?.let { return it }
        val from = bar.indexOf(letter)
        if (from < 0) return null
        for (i in from + 1 until bar.size) s.letters[bar[i]]?.let { return it }
        return s.letters.values.lastOrNull()
    }

    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()

    /** "AO" for Ann Other, "A" for Ann, "?" for nothing: the avatar's letters. */
    fun initials(c: Contact): String {
        if (c.name.isBlank() && c.emails.isEmpty() && c.email.isNullOrBlank() && c.tels.isEmpty() && c.tel.isNullOrBlank()) return "?"
        val words = c.shownName.split(Regex("[\\s@.]+")).filter { it.isNotBlank() && it.first().isLetterOrDigit() }
        return when { words.isEmpty() -> "?"; words.size == 1 -> words[0].take(1).uppercase(); else -> (words.first().take(1) + words.last().take(1)).uppercase() }
    }
}

/** A phone number, an email or an address with its kind in words. */
object ContactKinds {
    val TEL = listOf("cell" to "Mobile", "home" to "Home", "work" to "Work", "main" to "Main", "fax" to "Fax", "pager" to "Pager", "other" to "Other")
    val EMAIL = listOf("home" to "Home", "work" to "Work", "other" to "Other")
    val ADDRESS = listOf("home" to "Home", "work" to "Work", "other" to "Other")
    fun word(kinds: List<Pair<String, String>>, type: String?): String =
        kinds.firstOrNull { it.first.equals(type?.split(',')?.firstOrNull()?.trim(), ignoreCase = true) }?.second ?: (type?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() } ?: "Other")

    /** A birthday as the card has it (1980-05-06, --05-06) in words: "6 May 1980", "6 May". */
    fun birthday(b: String?): String? {
        if (b.isNullOrBlank()) return null
        val m = Regex("^(\\d{4}|--)-?(\\d{2})-?(\\d{2})$").find(b.trim()) ?: return b
        val (y, mo, d) = m.destructured
        val month = java.time.Month.of(mo.toIntOrNull()?.coerceIn(1, 12) ?: return b).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.getDefault())
        return "${d.toInt()} $month" + if (y != "--") " $y" else ""
    }
}

/**
 * The edit form's fields as plain strings and rows, to and from a card: what the person sees, what the API takes.
 * Empty rows are dropped on the way out; the first phone and email are the preferred ones unless one says otherwise.
 */
data class ContactForm(
    val given: String = "",
    val family: String = "",
    val nickname: String = "",
    val org: String = "",
    val title: String = "",
    val birthday: String = "",
    val note: String = "",
    val tels: List<Pair<String, String>> = listOf("" to "cell"),
    val emails: List<Pair<String, String>> = listOf("" to "home"),
    val addresses: List<AddressWrite> = emptyList(),
    val labels: String = "",
) {
    val isEmpty: Boolean get() = given.isBlank() && family.isBlank() && org.isBlank() && tels.all { it.first.isBlank() } && emails.all { it.first.isBlank() }

    fun toWrite(etag: String? = null): ContactWrite = ContactWrite(
        given = given.trim(), family = family.trim(), nickname = nickname.trim(), org = org.trim(), title = title.trim(),
        birthday = birthday.trim(), note = note.trim(),
        tels = tels.filter { it.first.isNotBlank() }.mapIndexed { i, (v, t) -> TypedWrite(v.trim(), t, i == 0) },
        emails = emails.filter { it.first.isNotBlank() }.mapIndexed { i, (v, t) -> TypedWrite(v.trim(), t, i == 0) },
        addresses = addresses.filter { a -> listOf(a.street, a.city, a.region, a.code, a.country).any { !it.isNullOrBlank() } },
        labels = labels.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
        etag = etag,
    )

    /** Whether [birthday] is one the API takes: empty, YYYY-MM-DD or --MM-DD. */
    val birthdayOk: Boolean get() = birthday.isBlank() || Regex("^(\\d{4}|-)-\\d{2}-\\d{2}$").matches(birthday.trim())

    companion object {
        fun of(c: Contact): ContactForm {
            val n = c.n
            val (given, family) = if (n != null) n.given to n.family else c.name.trim().let { s -> val i = s.lastIndexOf(' '); if (i > 0) s.substring(0, i) to s.substring(i + 1) else s to "" }
            return ContactForm(
                given = given, family = family, nickname = c.nickname ?: "", org = c.org ?: "", title = c.title ?: "", birthday = c.birthday ?: "", note = c.note ?: "",
                tels = c.tels.map { it.value to (it.type?.split(',')?.firstOrNull()?.trim()?.lowercase() ?: "other") }.ifEmpty { listOf("" to "cell") },
                emails = c.emails.map { it.value to (it.type?.split(',')?.firstOrNull()?.trim()?.lowercase() ?: "other") }.ifEmpty { listOf("" to "home") },
                addresses = c.addresses.map { AddressWrite(it.street, it.city, it.region, it.code, it.country, it.type ?: "home") },
                labels = c.labels.filterNot { it.equals("Starred", true) }.joinToString(", "),
            )
        }
    }
}
