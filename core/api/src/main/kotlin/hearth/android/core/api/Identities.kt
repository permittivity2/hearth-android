package hearth.android.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * The addresses an account may write from (hearthd 0.117.0, `docs/api.md` "mail-identities"): the compose screen's
 * From menu, and the rule a reply's From is chosen by. Read from the suite's accounts, no mail server asked.
 */

/** `GET /api/v1/mail/identities`. */
@Serializable
data class MailIdentities(
    /** The account's own address. */
    val default: String? = null,
    /** `*@<local>.<bd>`: every address at the account's own domain (its masked addresses); null when it has none. */
    @SerialName("own_domain") val ownDomain: String? = null,
    val total: Int = 0,
    /** All of it in a sentence: "you may send from ann@example.com, any address at ann.example.com, ...". */
    val rule: String? = null,
    val items: List<MailIdentity> = emptyList(),
)

@Serializable
data class MailIdentity(
    /** An address, or a pattern `*@domain` for the kinds that stand for a whole domain. */
    val address: String = "",
    /** own, own-domain-pattern, alias, catch-all-domain. */
    val kind: String = "",
    val name: String? = null,
    @Serializable(with = LooseBoolean::class) val default: Boolean = false,
    val note: String? = null,
    /** The one address to put in a menu for the item; null for a pattern with no single address. */
    val identity: String? = null,
) {
    val isPattern: Boolean get() = address.startsWith("*@")
    /** The domain of a pattern (`*@ann.example.com` -> `ann.example.com`); null for a plain address. */
    val patternDomain: String? get() = if (isPattern) address.substring(2).lowercase() else null

    companion object {
        const val OWN = "own"
        const val OWN_DOMAIN = "own-domain-pattern"
        const val ALIAS = "alias"
        const val CATCH_ALL = "catch-all-domain"
    }
}

/** `POST /api/v1/mail/drafts` (mail-draft-save): every field optional; `uid` saves over that draft. */
@Serializable
data class DraftSaveRequest(
    val uid: Long? = null,
    val to: List<String> = emptyList(),
    val cc: List<String> = emptyList(),
    val bcc: List<String> = emptyList(),
    val subject: String = "",
    val text: String = "",
    val from: String? = null,
    @SerialName("in_reply_to") val inReplyTo: String? = null,
    @SerialName("from_chosen") val fromChosen: Boolean? = null,
)

@Serializable
data class DraftSaveResult(
    /** The new draft's uid: the one to save over or send next. */
    val uid: Long = 0,
    val mailbox: String? = null,
    val replaced: Long? = null,
    @SerialName("message_id") val messageId: String? = null,
    val size: Long? = null,
)

/** Whether the suite lists the From menu's ability (hearthd 0.117.0 and later). */
val AbilityIndex.hasMailIdentities: Boolean get() = has(Abilities.Ids.MAIL_IDENTITIES)

/** Whether the suite keeps drafts over the API (hearthd 0.110.0 and later). */
val AbilityIndex.hasDrafts: Boolean get() = hasAll(Abilities.Ids.MAIL_DRAFT_SAVE, Abilities.Ids.MAIL_DRAFT_DELETE)
