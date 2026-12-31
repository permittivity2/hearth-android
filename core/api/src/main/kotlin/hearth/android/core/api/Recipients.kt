package hearth.android.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * 0.15.0, `mail-recipients` (`GET /api/v1/mail/recipients?q=&limit=`): the suite's address book and the account's recent
 * correspondents matching what the person typed. `{"items":[{name,address,source,last_used,contact_id,label?}],"total","q"}`.
 */
@Serializable
data class RecipientsAnswer(
    val items: List<RecipientRow> = emptyList(),
    val total: Long = 0,
    val q: String? = null,
)

@Serializable
data class RecipientRow(
    val name: String? = null,
    val address: String = "",
    /** `contact` (the address book) or `recent` (mail the account sent or answered). */
    val source: String? = null,
    /** When the account last wrote to it: ISO 8601 or epoch seconds, as the suite sends it; null for a contact never written to. */
    @SerialName("last_used") val lastUsed: JsonElement? = null,
    @SerialName("contact_id") val contactId: JsonElement? = null,
    val label: String? = null,
    @Serializable(with = LooseBoolean::class) val starred: Boolean = false,
    /** hearthd 0.138.0's word for a starred card. */
    @Serializable(with = LooseBoolean::class) val favorite: Boolean = false,
    /** How often the account wrote to it, when the suite counts it. */
    val count: Long? = null,
) {
    /** [lastUsed] as epoch millis, whatever form it came in; null when absent or unreadable. */
    val lastUsedMillis: Long? get() = epochMillisOf(lastUsed)
}

/** contacts-list's answer as the suggestions read it: the summary's name, emails and star, nothing more. */
@Serializable
data class ContactHits(val items: List<ContactHit> = emptyList(), val total: Long = 0)

@Serializable
data class ContactHit(
    val uid: String = "",
    val name: String = "",
    val email: String? = null,
    val emails: List<ContactHitEmail> = emptyList(),
    @Serializable(with = LooseBoolean::class) val starred: Boolean = false,
    val nickname: String? = null,
) {
    /** Every address of the card, the preferred first, without duplicates. */
    val addresses: List<String> get() = (emails.sortedByDescending { it.pref }.map { it.value } + listOfNotNull(email))
        .map { it.trim() }.filter { '@' in it }.distinctBy { it.lowercase() }
}

@Serializable
data class ContactHitEmail(val value: String = "", val type: String? = null, @Serializable(with = LooseBoolean::class) val pref: Boolean = false)

/** An ISO 8601 stamp or epoch seconds/millis as epoch millis; null when it is neither. */
fun epochMillisOf(e: JsonElement?): Long? {
    val p = e as? JsonPrimitive ?: return null
    p.longOrNull?.let { n -> return if (n > 100_000_000_000L) n else n * 1000 }
    val s = p.content.trim().takeIf { it.isNotEmpty() && it != "null" } ?: return null
    return runCatching { java.time.Instant.parse(s).toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDateTime.parse(s.replace(' ', 'T')).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }.getOrNull()
        ?: runCatching { java.time.LocalDate.parse(s).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli() }.getOrNull()
}
