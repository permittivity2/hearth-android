package hearth.android.feature.mail

import hearth.android.core.api.MailIdentities
import hearth.android.core.api.MailIdentity
import hearth.android.core.api.MailMessage
import hearth.android.core.api.userMessage
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One entry of an address header: `"Smith, Ann" <ann@example.com>` -> raw as written, the bare address. */
data class AddressEntry(val raw: String, val address: String)

/**
 * Which address a reply (or a forward) leaves from: the one the original mail was SENT TO, when it is one of the
 * account's (its own address, any address at its own domain `<local>.<bd>` -- a masked address --, an alias, any
 * address at a domain whose catch-all is the account's); else the account's own address. The rules come from the
 * suite's `mail-identities`; a suite without it (before hearthd 0.117.0) still knows the account's address and its
 * own domain, which is the account's address turned around (`ann@example.com` -> `*@ann.example.com`).
 */
data class FromRules(
    /** The account's own address (the default From), lower case; null when not known. */
    val own: String?,
    /** Domains every address of which is the account's: its own domain and its catch-all domains, lower case. */
    val domains: Set<String> = emptySet(),
    /** Exact addresses: the own address and the aliases, lower case. */
    val exact: Set<String> = emptySet(),
    /** The suite's sentence of what is allowed, for a typed address that is none of these. */
    val rule: String? = null,
    /** True when [domains]/[exact] came from the suite's list, false when guessed from the account's address. */
    val fromSuite: Boolean = false,
) {
    /** Whether [address] (bare, any case) may be written from. */
    fun allows(address: String?): Boolean {
        val a = address?.trim()?.lowercase()?.takeIf { looksLikeAddress(it) } ?: return false
        return a in exact || a.substringAfterLast('@') in domains
    }

    /**
     * Why [address] may not be written from, in words: the suite's own sentence when it is short, else the same said
     * shortly (an account with a thousand aliases has a sentence a thousand addresses long).
     */
    fun refusal(address: String): String {
        val head = "'${address.trim()}' is not one of your addresses: "
        rule?.takeIf { it.length <= 240 }?.let { return head + it }
        val parts = mutableListOf<String>()
        own?.let { parts += it }
        domains.sorted().take(3).forEach { parts += "any address at $it" }
        val others = (exact - setOfNotNull(own)).size + (domains.size - 3).coerceAtLeast(0)
        if (others > 0) parts += "the $others other addresses listed"
        val words = if (parts.size <= 1) parts.firstOrNull().orEmpty() else parts.dropLast(1).joinToString(", ") + " or " + parts.last()
        return head + "you may send from " + words
    }

    /** The reply's From for [m]: the first of the message's recipients that is the account's, else null. */
    fun matchFor(m: MailMessage): String? {
        for (h in listOf(m.to, m.cc, m.deliveredTo, m.originalTo)) for (e in ReplyFrom.parse(h)) if (allows(e.address)) return e.address
        return null
    }

    companion object {
        val NONE = FromRules(null)

        fun of(ids: MailIdentities?, account: String?): FromRules {
            val own = (ids?.default ?: account)?.trim()?.lowercase()?.takeIf { looksLikeAddress(it) }
            if (ids == null || ids.items.isEmpty()) {
                val guessed = own?.let { ownDomainOf(it) }
                return FromRules(own, domains = setOfNotNull(guessed), exact = setOfNotNull(own), rule = ids?.rule, fromSuite = false)
            }
            val domains = mutableSetOf<String>()
            val exact = mutableSetOf<String>()
            own?.let { exact += it }
            ids.ownDomain?.takeIf { it.startsWith("*@") }?.let { domains += it.substring(2).lowercase() }
            for (i in ids.items) {
                val d = i.patternDomain
                when {
                    d != null -> domains += d
                    looksLikeAddress(i.address) -> exact += i.address.trim().lowercase()
                }
            }
            return FromRules(own, domains, exact, ids.rule, fromSuite = true)
        }

        /** `ann@example.com` -> `ann.example.com`: the account's own domain as the suite names it. */
        fun ownDomainOf(address: String): String? {
            val at = address.lastIndexOf('@')
            if (at <= 0 || at == address.length - 1) return null
            return (address.substring(0, at) + "." + address.substring(at + 1)).lowercase()
        }

        fun looksLikeAddress(s: String): Boolean = Regex("^[^@\\s<>,;\"]+@[^@\\s<>,;\"]+\\.[^@\\s<>,;\"]+$").matches(s.trim())
    }
}

object ReplyFrom {
    /**
     * The entries of an address header, commas inside quotes or angle brackets kept: `"Smith, Ann" <ann@x.org>, bob@y.org`
     * -> two entries. An entry without an address is left out.
     */
    fun parse(header: String?): List<AddressEntry> =
        // 0.16.0: the lenient reader -- an unquoted comma in a name (Outlook) no longer cuts the recipient in two
        AddressList.parse(header).mailboxes.map { AddressEntry(it.shown, it.address) }

    /** The reader before 0.16.0 (kept for comparison in tests). */
    internal fun parseStrict(header: String?): List<AddressEntry> {
        if (header.isNullOrBlank()) return emptyList()
        val out = mutableListOf<AddressEntry>()
        val cur = StringBuilder()
        var quoted = false
        var angle = false
        fun flush() {
            val raw = cur.toString().trim()
            cur.clear()
            if (raw.isEmpty()) return
            val bare = (Regex("<([^>]*)>").find(raw)?.groupValues?.get(1) ?: raw).trim().trim('"', '\'').trim()
            if (FromRules.looksLikeAddress(bare)) out += AddressEntry(raw, bare)
        }
        var escaped = false
        for (ch in header) {
            when {
                escaped -> { cur.append(ch); escaped = false }
                ch == '\\' && quoted -> { cur.append(ch); escaped = true }
                ch == '"' -> { quoted = !quoted; cur.append(ch) }
                ch == '<' && !quoted -> { angle = true; cur.append(ch) }
                ch == '>' && !quoted -> { angle = false; cur.append(ch) }
                (ch == ',' || ch == ';') && !quoted && !angle -> flush()
                else -> cur.append(ch)
            }
        }
        flush()
        return out
    }

    /**
     * The From a reply or forward of [m] starts with: the suite's own `reply_from` when it names one (the masked address the
     * reply identity would answer from), else the address it came to when that is the account's, else the default.
     */
    fun replyFrom(m: MailMessage, rules: FromRules): String? =
        m.replyFrom?.trim()?.takeIf { FromRules.looksLikeAddress(it) } ?: rules.matchFor(m) ?: rules.own

    /**
     * The Cc of a reply-all: everyone the message went to and was copied to, but the account's own addresses (the one
     * it came to included) and whoever the reply already goes [to].
     */
    fun replyAllCc(m: MailMessage, to: String, rules: FromRules): String {
        val skip = parse(to).map { it.address.lowercase() }.toMutableSet()
        val seen = mutableSetOf<String>()
        return (parse(m.to) + parse(m.cc)).filter { e ->
            val a = e.address.lowercase()
            a !in skip && !rules.allows(a) && seen.add(a)
        }.joinToString(", ") { it.raw }
    }
}

/**
 * One account's From menu: the suite's `mail-identities` asked once and kept (a long list: Gardner's has about 1,600
 * aliases), asked again when [get] is told to. A suite without the ability answers null; the rules then fall back.
 */
class IdentityBook(private val fetch: suspend () -> MailIdentities?) {
    private val lock = Mutex()
    @Volatile var current: MailIdentities? = null
        private set
    @Volatile var error: String? = null
        private set

    suspend fun get(refresh: Boolean = false): MailIdentities? = lock.withLock {
        if (current != null && !refresh) return current
        runCatching { fetch() }
            .onSuccess { current = it ?: current; error = null }
            .onFailure { e -> error = e.userMessage() }
        current
    }
}

/** A row of the From menu: what is shown and what a tap does. */
data class FromChoice(
    /** The address a tap puts in the From row; null for a pattern row (a tap starts a typed address at its domain). */
    val address: String?,
    val label: String,
    val note: String?,
    /** For a pattern row: the domain the typed address is started at (`@ann.example.com`). */
    val domain: String? = null,
    val default: Boolean = false,
) {
    fun matches(q: String): Boolean {
        val t = q.trim().lowercase()
        return t.isEmpty() || label.lowercase().contains(t) || (note?.lowercase()?.contains(t) == true) || (address?.lowercase()?.contains(t) == true)
    }

    companion object {
        /** The menu's rows from the suite's list: the default first, the patterns next, then every address as listed. */
        fun of(ids: MailIdentities?, account: String?, current: String?): List<FromChoice> {
            val rows = mutableListOf<FromChoice>()
            val seen = mutableSetOf<String>()
            fun add(c: FromChoice) { val k = (c.address ?: ("*@" + c.domain)).lowercase(); if (seen.add(k)) rows += c }
            val own = ids?.default ?: account
            current?.takeIf { it.isNotBlank() && !it.equals(own, ignoreCase = true) }?.let { add(FromChoice(it, it, "this message's address")) }
            own?.let { add(FromChoice(it, it, "your address", default = true)) }
            val items = ids?.items.orEmpty()
            items.filter { it.kind == MailIdentity.OWN_DOMAIN || (it.isPattern && it.kind != MailIdentity.CATCH_ALL) }.forEach { i ->
                i.patternDomain?.let { d -> add(FromChoice(null, "Any address at $d", i.note ?: "your masked addresses", domain = d)) }
            }
            if (ids == null) own?.let { FromRules.ownDomainOf(it) }?.let { d -> add(FromChoice(null, "Any address at $d", "your masked addresses", domain = d)) }
            items.filter { it.kind == MailIdentity.CATCH_ALL }.forEach { i ->
                i.identity?.let { add(FromChoice(it, it, i.note)) }
                i.patternDomain?.let { d -> add(FromChoice(null, "Any address at $d", i.note, domain = d)) }
            }
            items.filter { !it.isPattern && it.kind != MailIdentity.OWN }.forEach { i -> (i.identity ?: i.address).takeIf { it.isNotBlank() }?.let { add(FromChoice(it, it, i.note)) } }
            return rows
        }
    }
}
