package hearth.android.core.api

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Invites (hearthd 0.113.0, `docs/invites.md`): every account may invite a few people from outside the suite. The
 * suite's pages carry an invite box at the top; the app carries the same box (core/ui `InviteBox`). Three abilities:
 * `invites` (GET /invites: may the account invite now, how many are left, why not), `invite-send` (POST /invites
 * {address}: 201, or 403/400/409 with the suite's sentence) and `invite-revoke` (DELETE /invites/{id}).
 */

/** `GET /api/v1/invites`: what the invite box shows. `reason` says why not when `open` is false. */
@Serializable
data class InvitesAnswer(
    @Serializable(with = LooseBoolean::class) val open: Boolean = false,
    val left: Int = 0,
    val quota: Int = 0,
    val used: Int = 0,
    /** Whole days to wait when the wait is a matter of time (a new account, or after a limit was lifted). */
    @SerialName("opens_in_days") val opensInDays: Double? = null,
    val reason: String? = null,
    val items: List<InviteItem> = emptyList(),
    val total: Int = 0,
    /** An administrator made the account unlimited: `left` then reads 999 for older clients; show "unlimited". */
    @Serializable(with = LooseBoolean::class) val unlimited: Boolean = false,
    /** Since identity 018 (hearthd 0.117.0): at most [limit] invites in any [windowDays] days (null when unlimited). */
    val limit: Int? = null,
    @SerialName("window_days") val windowDays: Int? = null,
    /** When none is left: the days until the oldest invite of the window leaves it, and the moment (ISO 8601). */
    @SerialName("next_free_in_days") val nextFreeInDays: Double? = null,
    @SerialName("next_free_at") val nextFreeAt: String? = null,
)

@Serializable
data class InviteItem(
    @SerialName("invite_id") val inviteId: Long = 0,
    val address: String = "",
    /** sent, accepted, expired or revoked. */
    val status: String = "",
    @SerialName("created_at") val createdAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("accepted_at") val acceptedAt: String? = null,
    /** The account the invite became, once accepted. */
    val account: String? = null,
)

@Serializable
data class InviteSendRequest(val address: String)

/** `POST /api/v1/invites` answers 201 with this; `mail_error` + `link` when the mail could not go out. */
@Serializable
data class InviteSendResult(
    // a string: a Perl daemon may hand the id over as a number or as digits in quotes
    @SerialName("invite_id") val inviteId: String? = null,
    val address: String = "",
    @Serializable(with = LooseBoolean::class) val mailed: Boolean = false,
    val left: Int = 0,
    @Serializable(with = LooseBoolean::class) val unlimited: Boolean = false,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("mail_error") val mailError: String? = null,
    val link: String? = null,
)

@Serializable
data class InviteRevokeResult(
    @SerialName("invite_id") val inviteId: Long = 0,
    @Serializable(with = LooseBoolean::class) val withdrawn: Boolean = false,
)

/** Whether the suite has the invite box's abilities (hearthd 0.113.0 and later). */
val AbilityIndex.hasInvites: Boolean get() = hasAll(Abilities.Ids.INVITES, Abilities.Ids.INVITE_SEND)
