package hearth.android.feature.chat

import hearth.android.core.api.ApiError
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * The relay's refusals of hearthd 0.144.0 in the person's words: the 429s that now carry `Retry-After`/`retry_after`
 * (claims, sends, identity replacement, the undelivered-bytes quota), the 413 past 256 KiB, the second-factor code a
 * new identity key needs. Pure Kotlin (JVM-tested).
 */
object RelayWords {
    /** Seconds to wait: the `Retry-After` header, else the body's `retry_after`. */
    fun retryAfter(header: String?, e: ApiError): Long? =
        header?.trim()?.toLongOrNull() ?: (e.details?.get("retry_after") as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()?.toLong()

    fun wait(seconds: Long?): String = when {
        seconds == null || seconds <= 0 -> "Try again in a little while."
        seconds < 60 -> "Try again in $seconds seconds."
        seconds < 3600 -> "Try again in ${(seconds + 59) / 60} minute${if ((seconds + 59) / 60 == 1L) "" else "s"}."
        else -> "Try again in ${(seconds + 3599) / 3600} hour${if ((seconds + 3599) / 3600 == 1L) "" else "s"}."
    }

    /** A 429 or 413 of the relay, said plainly (the relay's own sentence kept, the wait added). */
    fun refine(e: ApiError, retryAfterHeader: String?): ApiError = when (e.status) {
        429 -> ApiError(429, (e.message?.trimEnd('.', ' ')?.let { "$it. " } ?: "") + wait(retryAfter(retryAfterHeader, e)), e.details)
        413 -> ApiError(413, "Too large for chat: a message may be 256 KiB at most. Send a long text in parts.", e.details)
        else -> e
    }

    /** The relay allows a new chat identity once an hour on an account without a second factor. */
    fun identityTooSoon(e: ApiError): String =
        "Chat was set up again on this account less than an hour ago, and the realm allows a new chat identity once an hour. " +
            (Regex("Try again in [^.]*\\.").find(e.message ?: "")?.value ?: wait(null))

    fun codeWords(reason: String): String = when (reason) {
        "wrong" -> "That code was not right. Type the code your authenticator app shows now, a code mailed to you, or a recovery code."
        "reused" -> "That code was used already. Wait for the next one, or use another code."
        "expired" -> "That code has expired. Type a new one."
        else -> "This account has a second factor: to set chat up again on this phone, type a code from your authenticator app, a code mailed to you, or one of your recovery codes."
    }
}
