package hearth.android.feature.mail

import java.nio.charset.Charset

/** One recipient: the display name (may be empty) and the bare address. */
data class Mailbox(val name: String, val address: String) {
    /** For the eyes: `Name <address>`, or the address alone. */
    val shown: String get() = when {
        name.isBlank() -> address
        name.any { it in ",;\"<>()" } -> "\"" + name.replace("\\", "\\\\").replace("\"", "\\\"") + "\" <$address>"
        else -> "$name <$address>"
    }
}

/** An address list read leniently: the recipients found (duplicates dropped) and the pieces that are no address, in the person's words. */
data class ParsedAddresses(val mailboxes: List<Mailbox>, val problems: List<String>) {
    val addresses: List<String> get() = mailboxes.map { it.address }
    val ok: Boolean get() = problems.isEmpty()
}

/**
 * 0.16.0: a To/Cc/Bcc text or a header read the way people paste them -- Outlook (`Gardner, Jeff <jeff@x.com>; Other
 * <o@y.com>`, `;` between, a name with an unquoted comma), Gmail and Apple Mail (`"Gardner, Jeff" <jeff@x.com>, ...`),
 * Thunderbird, `<addr>` alone, bare addresses, `addr (Comment Name)`, RFC 2047 encoded-word names, newlines, duplicates and
 * trailing separators. The algorithm: find each address token -- `<...>` or a bare `local@domain` outside quotes and
 * comments -- and take the text since the previous address (separators and quotes trimmed) as its name when the address
 * was in angle brackets; a bare address takes only the words since the last separator, or a comment right after it.
 * Text that holds no address is a problem ("'bob' is not an address"), never silently dropped.
 */
object AddressList {
    private val SEPARATORS = setOf(',', ';', '\n', '\r')

    fun parse(text: String?): ParsedAddresses {
        val s = text.orEmpty()
        if (s.isBlank()) return ParsedAddresses(emptyList(), emptyList())
        val out = mutableListOf<Mailbox>()
        val problems = mutableListOf<String>()
        val seen = HashSet<String>()
        var segStart = 0       // where the text that may name the next address begins
        var i = 0
        var quoted = false
        var depth = 0          // inside a ( comment )
        fun add(name: String, address: String) {
            val a = address.trim().trim('.', ',', ';').let { if (it.startsWith("mailto:", true)) it.substring(7) else it }
            if (!FromRules.looksLikeAddress(a)) { problems += "'${(name.takeIf { it.isNotBlank() }?.let { "$it <$address>" } ?: address).trim()}' is not an address"; return }
            if (seen.add(a.lowercase())) out += Mailbox(cleanName(name, a), a)
        }
        /** Text between addresses that holds words but no address: each separated piece is a problem. */
        fun leftovers(chunk: String) {
            splitOutside(chunk).map { cleanName(it, "") }.filter { p -> p.any { it.isLetterOrDigit() } }.forEach { problems += "'$it' is not an address" }
        }
        while (i < s.length) {
            val ch = s[i]
            when {
                quoted -> { if (ch == '\\') i++ else if (ch == '"') quoted = false }
                depth > 0 -> { if (ch == '\\') i++ else if (ch == '(') depth++ else if (ch == ')') depth-- }
                ch == '"' -> quoted = true
                ch == '(' -> depth = 1
                ch == '<' -> {
                    val end = s.indexOf('>', i + 1).let { if (it < 0) s.length else it }
                    val inner = s.substring(i + 1, end)
                    val whole = s.substring(segStart, i)
                    val name = nameBefore(whole)
                    leftovers(whole.substring(0, whole.length - name.length))
                    if ('@' !in inner) {
                        // `<bob>`: not an address; whatever named it goes with it
                        problems += "'${(cleanName(name, "") + " <" + inner + ">").trim()}' is not an address"
                    } else add(name, inner)
                    i = end + 1
                    // a comment right after (rare with brackets) is ignored as a name; skip to the next separator
                    segStart = i
                    continue
                }
                ch == '@' -> {
                    // a bare address: back to its start, forward to its end
                    var a = i; while (a > segStart && !isBreak(s[a - 1])) a--
                    var b = i + 1; while (b < s.length && !isBreak(s[b])) b++
                    val address = s.substring(a, b)
                    val before = s.substring(segStart, a)
                    var name = lastPiece(before)
                    // leftovers before the last separator are pieces of their own
                    leftovers(before.substring(0, before.length - rawLastPiece(before).length))
                    var j = b
                    while (j < s.length && s[j] == ' ') j++
                    if (j < s.length && s[j] == '(') {
                        val close = matchParen(s, j)
                        if (name.isBlank()) name = s.substring(j + 1, close)
                        j = close + 1
                    }
                    add(name, address)
                    i = j; segStart = j
                    continue
                }
            }
            i++
        }
        leftovers(s.substring(segStart.coerceAtMost(s.length)))
        return ParsedAddresses(out, problems)
    }

    /**
     * The problems of what is typed in a field, leaving out the entry still being typed (after the last separator, when
     * the text does not end with one): shown under the field as the person types, before Send.
     */
    fun problemsWhileTyping(text: String): List<String> {
        // a comma may still be inside an Outlook name being typed (`Gardner, Je`): only what ends in `;`, a newline or `>` is judged
        val t = text.trimEnd(' ', '\t')
        if (t.isEmpty()) return emptyList()
        if (t.last() == ';' || t.last() == '\n' || t.last() == '\r' || t.endsWith(">")) return parse(t).problems
        val cut = t.lastIndexOfAny(charArrayOf(';', '\n', '\r', '>'))
        return if (cut < 0) emptyList() else parse(t.substring(0, cut + 1)).problems
    }

    /** A header (or a list answer) for the eyes: each recipient as `Name <address>`, a name's comma kept inside it. */
    fun display(raw: String?): String = parse(raw).mailboxes.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.shown } ?: raw.orEmpty()

    /** The suite's own reading of a header when it sends one (`to_list` ...), else the app's. */
    fun display(list: List<hearth.android.core.api.NameAddress>?, raw: String?): String =
        list?.filter { it.address.isNotBlank() }?.takeIf { it.isNotEmpty() }?.joinToString(", ") { Mailbox(it.name.orEmpty().trim(), it.address.trim()).shown } ?: display(raw)

    /** The addresses alone, for an API that takes plain addresses (mail-send's to/cc/bcc). */
    fun addresses(text: String?): List<String> = parse(text).addresses

    /** The entries of a list kept as separate strings (an outbox row) read as one text, so a name split at its comma joins again. */
    fun parse(list: List<String>): ParsedAddresses = parse(list.joinToString(", "))

    private fun isBreak(c: Char) = c.isWhitespace() || c in SEPARATORS || c == '<' || c == '>' || c == '"' || c == '(' || c == ')'

    /** The name before `<addr>`: the text since the previous address, but an Outlook list's earlier pieces are not part of it when they end in `;` or a newline. */
    private fun nameBefore(raw: String): String {
        val cut = raw.indexOfLastOutside { it == ';' || it == '\n' || it == '\r' }
        return if (cut >= 0) raw.substring(cut + 1) else raw
    }

    private fun rawLastPiece(before: String): String {
        val cut = before.indexOfLastOutside { it in SEPARATORS }
        return if (cut >= 0) before.substring(cut + 1) else before
    }
    private fun lastPiece(before: String): String = rawLastPiece(before)

    private fun String.indexOfLastOutside(sep: (Char) -> Boolean): Int {
        var q = false; var d = 0; var last = -1
        var k = 0
        while (k < length) {
            val c = this[k]
            when {
                q -> { if (c == '\\') k++ else if (c == '"') q = false }
                d > 0 -> { if (c == '(') d++ else if (c == ')') d-- }
                c == '"' -> q = true
                c == '(' -> d = 1
                sep(c) -> last = k
            }
            k++
        }
        return last
    }

    private fun splitOutside(chunk: String): List<String> {
        val out = mutableListOf<String>(); val cur = StringBuilder()
        var q = false; var d = 0
        for (c in chunk) {
            when {
                q -> { cur.append(c); if (c == '"') q = false }
                d > 0 -> { cur.append(c); if (c == '(') d++ else if (c == ')') d-- }
                c == '"' -> { q = true; cur.append(c) }
                c == '(' -> { d = 1; cur.append(c) }
                c in SEPARATORS -> { out += cur.toString(); cur.clear() }
                else -> cur.append(c)
            }
        }
        out += cur.toString()
        return out
    }

    private fun matchParen(s: String, open: Int): Int {
        var d = 0; var k = open
        while (k < s.length) { if (s[k] == '(') d++ else if (s[k] == ')') { d--; if (d == 0) return k }; k++ }
        return s.length - 1
    }

    /** A display name as people read it: separators, quotes, comments and escapes taken off, encoded words decoded. */
    fun cleanName(raw: String, address: String): String {
        var n = raw.trim().trim(',', ';', ' ', '\t', '\n', '\r')
        // a comment that is the whole name: its words; a comment beside a name: dropped
        val withoutComments = n.replace(Regex("\\([^()]*\\)"), " ").trim()
        n = if (withoutComments.isBlank() && n.startsWith("(")) n.trim('(', ')') else withoutComments
        if (n.length >= 2 && n.startsWith("\"") && n.endsWith("\"")) n = n.substring(1, n.length - 1)
        n = n.replace("\\\"", "\u0000").replace("\\\\", "\\").replace("\"", "").replace('\u0000', '"')
        n = decodeWords(n).replace(Regex("\\s+"), " ").trim().trim('\'', ' ')
        return if (n.equals(address, ignoreCase = true)) "" else n
    }

    /** RFC 2047 encoded words (`=?utf-8?B?...?=`, `=?iso-8859-1?Q?...?=`), whitespace between two of them dropped. */
    fun decodeWords(s: String): String {
        val re = Regex("=\\?([^?]+)\\?([BbQq])\\?([^?]*)\\?=")
        if (!re.containsMatchIn(s)) return s
        val joined = s.replace(Regex("(\\?=)\\s+(=\\?)"), "$1$2")
        return re.replace(joined) { m ->
            runCatching {
                val cs = Charset.forName(m.groupValues[1].substringBefore('*'))
                val bytes = if (m.groupValues[2].equals("B", true)) java.util.Base64.getDecoder().decode(m.groupValues[3])
                else {
                    val q = m.groupValues[3].replace('_', ' ')
                    val out = java.io.ByteArrayOutputStream(); var k = 0
                    while (k < q.length) {
                        if (q[k] == '=' && k + 2 < q.length + 0 && k + 2 <= q.length - 1) { out.write(q.substring(k + 1, k + 3).toInt(16)); k += 3 }
                        else { out.write(q[k].code); k++ }
                    }
                    out.toByteArray()
                }
                String(bytes, cs)
            }.getOrElse { m.value }
        }
    }
}
