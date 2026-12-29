package hearth.android.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The account's own settings an app's Settings screen shows (hearthd 0.120.0, `docs/api.md`): the blocked addresses
 * (blocked-list with `why`, block-address, unblock-address), the person's identities (mail-identity-list and the four
 * beside it: the From lines with name, organization, reply-to, Bcc and signature, the webmail's own rows) and the AI
 * approvals (ai-consents, ai-consent-agree with the notice's sha, ai-consent-withdraw).
 */

// ---- blocked addresses ----

@Serializable
data class BlockedList(val items: List<BlockedAddress> = emptyList(), val total: Int = 0)

@Serializable
data class BlockedAddress(
    val address: String = "",
    /** domain (at the account's own domain), alias, catch-all ... */
    val kind: String? = null,
    @Serializable(with = LooseBoolean::class) val blocked: Boolean = true,
    @SerialName("blocked_at") val blockedAt: String? = null,
    @SerialName("blocked_via") val blockedVia: String? = null,
    /** The block in words: "blocked 2026-12-10 09:30 from a message's link". */
    val why: String? = null,
)

@Serializable
data class BlockRequest(val address: String)

@Serializable
data class BlockResult(val address: String = "", @Serializable(with = LooseBoolean::class) val blocked: Boolean = false, val how: String? = null)

// ---- identities (the webmail's From lines) ----

@Serializable
data class IdentityList(
    val items: List<IdentityRow> = emptyList(),
    val total: Int = 0,
    val offset: Int = 0,
    val limit: Int = 100,
    /** The next offset, null at the end. */
    val next: Int? = null,
    val default: String? = null,
)

@Serializable
data class IdentityRow(
    val id: Long = 0,
    val email: String = "",
    val name: String? = null,
    val organization: String? = null,
    @SerialName("reply_to") val replyTo: String? = null,
    val bcc: String? = null,
    val signature: String? = null,
    @SerialName("html_signature") @Serializable(with = LooseBoolean::class) val htmlSignature: Boolean = false,
    @Serializable(with = LooseBoolean::class) val default: Boolean = false,
    /** hearth (filled in by the suite) or you. */
    @SerialName("made_by") val madeBy: String? = null,
    val changed: String? = null,
)

/** mail-identity-create's body; mail-identity-update takes the same keys, each optional (a key left out is kept, "" clears). */
@Serializable
data class IdentityWrite(
    val email: String? = null,
    val name: String? = null,
    val organization: String? = null,
    @SerialName("reply_to") val replyTo: String? = null,
    val bcc: String? = null,
    val signature: String? = null,
    val default: Boolean? = null,
)

// ---- AI approvals ----

@Serializable
data class AiConsents(
    val items: List<AiConsent> = emptyList(),
    val total: Int = 0,
    /** Whether the suite has an AI service at all. */
    @Serializable(with = LooseBoolean::class) val ai: Boolean = false,
)

@Serializable
data class AiConsent(
    /** search, calendar, calendar-auto, contacts. */
    val use: String = "",
    val name: String? = null,
    val what: String? = null,
    val where: String? = null,
    /** The full text of what is sent and to whom; [sha] is what an agreement names. */
    val notice: String? = null,
    val sha: String? = null,
    @Serializable(with = LooseBoolean::class) val agreed: Boolean = false,
    /** Agreed to words that changed since: asked again. */
    @Serializable(with = LooseBoolean::class) val stale: Boolean = false,
    @SerialName("agreed_at") val agreedAt: String? = null,
    /** The suite runs an AI service and the feature is set up. */
    @Serializable(with = LooseBoolean::class) val available: Boolean = false,
) {
    /** Agreed to the words as they stand now. */
    val inForce: Boolean get() = agreed && !stale

    companion object {
        const val SEARCH = "search"
    }
}

@Serializable
data class AiAgreeRequest(val sha: String)

/** Whether the suite lists the abilities of each Settings screen. */
val AbilityIndex.hasBlocks: Boolean get() = hasAll(Abilities.Ids.BLOCKED_LIST, Abilities.Ids.BLOCK_ADDRESS, Abilities.Ids.UNBLOCK_ADDRESS)
val AbilityIndex.hasIdentityRows: Boolean get() = hasAll(Abilities.Ids.MAIL_IDENTITY_LIST, Abilities.Ids.MAIL_IDENTITY_UPDATE)
val AbilityIndex.hasAiConsents: Boolean get() = hasAll(Abilities.Ids.AI_CONSENTS, Abilities.Ids.AI_CONSENT_AGREE, Abilities.Ids.AI_CONSENT_WITHDRAW)
/** The search takes `ai` (Ask) when its record lists the parameter (hearthd 0.120.0). */
val AbilityIndex.searchTakesAi: Boolean get() = this[Abilities.Ids.SEARCH]?.takes("ai") == true
