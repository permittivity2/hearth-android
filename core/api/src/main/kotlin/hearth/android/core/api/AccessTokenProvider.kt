package hearth.android.core.api

/**
 * Where the API client gets its bearer token. core/auth implements it over the OAuth tokens; tests hand a fixed one.
 */
interface AccessTokenProvider {
    /** The access token to send now, or null when nobody is signed in. */
    fun currentAccessToken(): String?

    /**
     * The API answered 401 to [failed]: refresh (single flight -- a second caller waits for the first's answer) and
     * return the token to retry with, or null when the refresh says the person signed the app out. Blocking: called
     * from OkHttp's authenticator on its own thread.
     */
    fun refreshAfter401(failed: String?): String?
}

/** A token that never changes: tests, and a personal token pasted by hand. */
class FixedToken(private val token: String?) : AccessTokenProvider {
    override fun currentAccessToken(): String? = token
    override fun refreshAfter401(failed: String?): String? = null
}
