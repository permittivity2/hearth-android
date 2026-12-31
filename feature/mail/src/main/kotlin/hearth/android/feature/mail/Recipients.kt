package hearth.android.feature.mail

import hearth.android.core.api.AbilityIndex
import hearth.android.core.api.HearthClient
import hearth.android.core.api.apiCall
import hearth.android.core.api.hasMailRecipients
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import java.text.Normalizer
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException

/**
 * Recipient suggestions on the compose screen's To/Cc/Bcc (0.15.0). Where a suggestion came from decides its icon: the
 * Hearth address book or the account's recent correspondents. 0.16.0 (Gardner): the server is the only source -- the
 * phone's own contacts are uploaded into the Hearth address book instead of being suggested from the phone.
 */
enum class RecipientOrigin(val words: String) {
    CONTACT("from your address book"),
    RECENT("recently written to"),
}

/** One address a source knows. [lastUsed] epoch millis; [timesUsed] how often the account wrote to it (0 = unknown). */
data class RecipientCandidate(
    val address: String,
    val name: String = "",
    val origin: RecipientOrigin,
    val starred: Boolean = false,
    val timesUsed: Int = 0,
    val lastUsed: Long? = null,
    val label: String? = null,
    /** True when the source already matched it against the typed text (the suite or the phone's provider may match on more than name and address). */
    val matchedBySource: Boolean = false,
)

/** What the dropdown shows: one row per address. */
data class RecipientSuggestion(
    val address: String,
    val name: String,
    val origin: RecipientOrigin,
    val starred: Boolean = false,
    val label: String? = null,
) {
    /** What goes into the field: `Name <address>`, the name stripped of what would split the list; the bare address without a name. */
    val inserted: String get() {
        val n = name.replace(Regex("[,;\"<>\\\\]"), " ").replace(Regex("\\s+"), " ").trim()
        return if (n.isEmpty() || n.equals(address, ignoreCase = true)) address else "$n <$address>"
    }
    /** TalkBack's words for the row. */
    val spoken: String get() = listOfNotNull(name.takeIf { it.isNotBlank() && !it.equals(address, true) }, address, origin.words, if (starred) "starred" else null).joinToString(", ")
}

/** A source on the phone: what it has for [query], matched on the phone. Never called with anything but the typed text. */
fun interface DeviceRecipientSource {
    suspend fun find(query: String, limit: Int): List<RecipientCandidate>
}

/** The suite's side: `mail-recipients`, or the fallback. Throws when there is no connection. */
fun interface ServerRecipientSource {
    suspend fun find(query: String, limit: Int): List<RecipientCandidate>
}

/** The suggestions for one typed text, and whether the suite could be asked. */
data class RecipientSuggestions(val query: String, val items: List<RecipientSuggestion>, val offline: Boolean = false) {
    companion object { val NONE = RecipientSuggestions("", emptyList()) }
}

/**
 * The one place recipient suggestions are made: asks the suite (only with what the person typed, answers kept for the
 * session), drops the account's own masked addresses and aliases, merges by address and ranks deterministically
 * ([RecipientRanking]). [local] -- the app's copy of Sent, server data kept on the phone -- is asked beside the suite
 * while [localWhen] says so (a suite without mail-recipients) and whenever the suite cannot be asked; [offline] -- the
 * app's copy of the address book -- only then.
 */
class RecipientSuggester(
    private val server: ServerRecipientSource?,
    private val local: List<DeviceRecipientSource> = emptyList(),
    private val localWhen: () -> Boolean = { true },
    private val offline: List<DeviceRecipientSource> = emptyList(),
    /** Whether an address is one of the account's own that is not to be suggested (its masked addresses, aliases, catch-all domains). */
    private val isOwn: suspend () -> (String) -> Boolean = { { false } },
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val cache = ConcurrentHashMap<String, List<RecipientCandidate>>()

    /** Forgets the suite's answers (a new compose session may want fresh ones; the account's own cache lives with it). */
    fun clearCache() = cache.clear()

    suspend fun suggest(typed: String, limit: Int = 6): RecipientSuggestions {
        val q = typed.trim()
        if (q.isEmpty()) return RecipientSuggestions.NONE
        val key = RecipientRanking.fold(q)
        return coroutineScope {
            val remote = async {
                if (server == null) return@async Result.success(emptyList<RecipientCandidate>())
                cache[key]?.let { return@async Result.success(it) }
                try {
                    Result.success(server.find(q, FETCH).also { cache[key] = it })
                } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
            }
            suspend fun ask(list: List<DeviceRecipientSource>) = list.map { s -> async { try { s.find(q, FETCH) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() } } }.flatMap { it.await() }
            val alongside = if (localWhen()) async { ask(local) } else null
            val r = remote.await()
            val beside = alongside?.await() ?: if (r.isFailure) ask(local) else emptyList()
            val all = r.getOrDefault(emptyList()) + beside + (if (r.isFailure) ask(offline) else emptyList())
            val own = runCatching { isOwn() }.getOrDefault { _: String -> false }
            RecipientSuggestions(q, RecipientRanking.rank(q, all.filterNot { own(it.address) }, now(), limit), offline = r.isFailure)
        }
    }

    companion object { const val FETCH = 20 }
}

/** Ranking and matching, pure: the JVM tests pin them. */
object RecipientRanking {
    /** Lower case, accents taken off (`Jürgen` -> `jurgen`, `Zoë` -> `zoe`), for matching only. */
    fun fold(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").lowercase()
        .replace('ß', 's').replace('ø', 'o').replace('æ', 'a').replace('ł', 'l').replace('đ', 'd')

    /** 0: the address, the name or a word of the name begins with [q]; 1: either holds it; null: no match. */
    fun matchTier(q: String, c: RecipientCandidate): Int? {
        val fq = fold(q.trim())
        if (fq.isEmpty()) return null
        val addr = fold(c.address)
        val name = fold(c.name)
        val words = name.split(Regex("[\\s.,'\"()-]+")).filter { it.isNotEmpty() } + addr.substringBefore('@').split('.', '_', '-', '+')
        return when {
            addr.startsWith(fq) || name.startsWith(fq) || words.any { it.startsWith(fq) } -> 0
            fq in addr || fq in name -> 1
            else -> null
        }
    }

    /** How often x how recently: each use counts, halved every 30 days of age. 0 for an address never written to. */
    fun usage(times: Int, lastUsed: Long?, now: Long): Double {
        if (lastUsed == null && times <= 0) return 0.0
        val n = times.coerceAtLeast(1).toDouble()
        val ageDays = ((now - (lastUsed ?: 0L)).coerceAtLeast(0L)) / 86_400_000.0
        val recency = if (lastUsed == null) 0.1 else Math.pow(0.5, ageDays / 30.0)
        return n * recency
    }

    private data class Merged(
        val address: String, val name: String, val origins: Set<RecipientOrigin>, val starred: Boolean, val times: Int, val last: Long?,
        val label: String?, val tier: Int,
    ) {
        /** The icon: the address book over recent over the phone. */
        val origin get() = if (RecipientOrigin.CONTACT in origins) RecipientOrigin.CONTACT else RecipientOrigin.RECENT
    }

    /**
     * Merges by address (case-insensitive) and orders: the match (a prefix before a substring), starred first, the usage
     * score, then the name and the address alphabetically -- the same input always gives the same list.
     * A candidate that does not match [q] on the phone is kept only when its source matched it ([RecipientCandidate.matchedBySource]).
     */
    fun rank(q: String, candidates: List<RecipientCandidate>, now: Long, limit: Int = 6): List<RecipientSuggestion> {
        val byAddress = LinkedHashMap<String, MutableList<Pair<RecipientCandidate, Int>>>()
        for (c in candidates) {
            val a = c.address.trim()
            if (!FromRules.looksLikeAddress(a)) continue
            val tier = matchTier(q, c) ?: if (c.matchedBySource) 2 else continue
            byAddress.getOrPut(a.lowercase()) { mutableListOf() } += c.copy(address = a) to tier
        }
        val merged = byAddress.values.map { list ->
            val cs = list.map { it.first }
            // the name: the address book's, else a recent one's, else the phone's; the longest of the best source
            val name = listOf(RecipientOrigin.CONTACT, RecipientOrigin.RECENT).firstNotNullOfOrNull { o ->
                cs.filter { it.origin == o && it.name.isNotBlank() && !it.name.equals(it.address, true) }.map { it.name.trim() }.sortedWith(compareByDescending<String> { it.length }.thenBy { it }).firstOrNull()
            } ?: ""
            Merged(
                address = cs.firstOrNull { it.origin == RecipientOrigin.CONTACT }?.address ?: cs.first().address,
                name = name, origins = cs.map { it.origin }.toSet(), starred = cs.any { it.starred },
                times = cs.maxOf { it.timesUsed }, last = cs.mapNotNull { it.lastUsed }.maxOrNull(),
                label = cs.firstNotNullOfOrNull { it.label?.takeIf { l -> l.isNotBlank() } }, tier = list.minOf { it.second },
            )
        }
        return merged.sortedWith(
            compareBy<Merged> { it.tier }
                .thenByDescending { it.starred }
                .thenByDescending { usage(it.times, it.last, now) }
                .thenBy { fold(it.name.ifBlank { it.address }) }
                .thenBy { it.address.lowercase() },
        ).take(limit).map { RecipientSuggestion(it.address, it.name, it.origin, it.starred, it.label) }
    }
}

/** The part of a To/Cc/Bcc text being typed, and how a suggestion replaces it. The field keeps its plain-text model. */
object RecipientText {
    private val SEPARATORS = charArrayOf(',', ';', '\n')

    /** The entry around [cursor]: from after the previous separator to the next one (or the end), and its text trimmed. */
    data class Token(val start: Int, val end: Int, val text: String)

    fun tokenAt(value: String, cursor: Int = value.length): Token {
        val c = cursor.coerceIn(0, value.length)
        val start = value.lastIndexOfAny(SEPARATORS, (c - 1).coerceAtLeast(0)).let { if (it < 0 || c == 0) 0 else it + 1 }
        val endSep = value.indexOfAny(SEPARATORS, c)
        val end = if (endSep < 0) value.length else endSep
        return Token(start, end, value.substring(start, end).trim())
    }

    /** [value] with the entry at [cursor] replaced by [s] and ", " after it; the new cursor sits after that. */
    fun accept(value: String, cursor: Int, s: RecipientSuggestion): Pair<String, Int> {
        val t = tokenAt(value, cursor)
        val before = value.substring(0, t.start).let { if (it.isEmpty() || it.endsWith(" ")) it else "$it " }
        val after = value.substring(t.end).trimStart(',', ';', ' ')
        val inserted = s.inserted + ", "
        val out = before + inserted + after
        return out to (before.length + inserted.length)
    }

    /** Whether the entry being typed is already a whole address equal to [only]'s (nothing left to suggest). */
    fun alreadyWhole(token: String, only: RecipientSuggestion): Boolean =
        (MailRepository.addressOf(token) ?: token).trim().equals(only.address, ignoreCase = true)
}

/**
 * The suite's side of the suggestions. `mail-recipients` when the index lists it; on an older suite, contacts-list
 * searched by the typed text (the account's recent correspondents then come from the phone's copy of Sent, see
 * [SentCopyRecipients]). Null when the suite offers neither.
 */
class ApiRecipientSource(private val client: HearthClient, private val index: () -> AbilityIndex) : ServerRecipientSource {
    override suspend fun find(query: String, limit: Int): List<RecipientCandidate> {
        val idx = index()
        return when {
            idx.hasMailRecipients -> apiCall { client.api.mailRecipients(query, limit) }.items.map { r ->
                RecipientCandidate(
                    address = r.address, name = r.name.orEmpty(),
                    origin = if (r.source.equals("recent", true)) RecipientOrigin.RECENT else RecipientOrigin.CONTACT,
                    starred = r.starred || r.favorite, timesUsed = (r.count ?: if (r.lastUsedMillis != null) 1 else 0).toInt(), lastUsed = r.lastUsedMillis,
                    label = r.label, matchedBySource = true,
                )
            }
            idx.has(hearth.android.core.api.Abilities.Ids.CONTACTS_LIST) -> apiCall { client.api.contactsFind(query, limit) }.items.flatMap { c ->
                c.addresses.map { a -> RecipientCandidate(address = a, name = c.name, origin = RecipientOrigin.CONTACT, starred = c.starred, matchedBySource = true) }
            }
            else -> emptyList()
        }
    }
}

/**
 * Recent correspondents from what is on the phone already: the copy of the Sent folder and the outbox's sent messages,
 * counted afresh each time (a few hundred headers at most).
 */
class SentCopyRecipients(private val cache: MailCache) : DeviceRecipientSource {
    override suspend fun find(query: String, limit: Int): List<RecipientCandidate> =
        all().filter { RecipientRanking.matchTier(query, it) != null }

    suspend fun all(): List<RecipientCandidate> {
        val counts = LinkedHashMap<String, Triple<String, Int, Long?>>()
        fun add(entry: AddressEntry, at: Long?) {
            val k = entry.address.lowercase()
            val name = MailRepository.nameOf(entry.raw).takeIf { it.isNotBlank() && !it.equals(entry.address, true) } ?: ""
            val (n0, c0, l0) = counts[k] ?: Triple("", 0, null)
            counts[k] = Triple(n0.ifBlank { name }, c0 + 1, listOfNotNull(l0, at).maxOrNull())
        }
        val folders = runCatching { cache.mailboxes()?.items.orEmpty() }.getOrDefault(emptyList())
        val sentNames = folders.filter { isSentFolder(it.name, it.role) }.map { it.name }.ifEmpty { listOf("Sent") }
        for (f in sentNames) for (h in runCatching { cache.headers(f)?.items.orEmpty() }.getOrDefault(emptyList())) {
            val at = stamp(h.date)
            (ReplyFrom.parse(h.to) + ReplyFrom.parse(h.cc)).forEach { add(it, at) }
        }
        val outbox = runCatching { cache.outboxAll() }.getOrDefault(emptyList()).filter { it.isSent }
        for (o in outbox) (o.to + o.cc + o.bcc).flatMap { ReplyFrom.parse(it) }.forEach { add(it, o.lastTriedAt ?: o.createdAt) }
        return counts.map { (a, v) -> RecipientCandidate(address = a, name = v.first, origin = RecipientOrigin.RECENT, timesUsed = v.second, lastUsed = v.third) }
    }

    companion object {
        fun isSentFolder(name: String, role: String?): Boolean =
            role?.trim('\\')?.equals("sent", true) == true || name.substringAfterLast('/').lowercase() in setOf("sent", "sent items", "sent messages", "sent mail")

        private fun stamp(d: String?): Long? = d?.let { s ->
            runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
                ?: runCatching { java.time.ZonedDateTime.parse(s, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
        }
    }
}
