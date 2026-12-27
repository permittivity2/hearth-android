package hearth.android.core.auth

import hearth.android.core.api.AccessTokenProvider
import hearth.android.core.api.Suite
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** One account's sign-in state: nobody, or its session. */
sealed interface AuthState {
    data object SignedOut : AuthState
    data class SignedIn(val session: StoredSession) : AuthState {
        val suite: Suite get() = Suite.of(session.baseDomain)
    }
}

/**
 * Holds one account's session, hands the API client its bearer token and refreshes it: ahead of expiry when asked, and
 * after a 401 through the OkHttp authenticator (single flight -- a second caller waits and gets the first's answer; a
 * token already replaced is not refreshed again). A refresh the login refuses (`invalid_grant`) signs that account
 * out: the person disconnected the app on the account page, or the refresh token aged out; [onSignedOut] tells the app.
 *
 * One manager per attached account ([baseDomain]); without one it takes the store's active account, or the first
 * session it is given.
 */
class SessionManager(
    private val store: TokenStore,
    private val tokenEndpoint: TokenEndpoint,
    baseDomain: String? = null,
    private val onSignedOut: (String) -> Unit = {},
    private val clock: () -> Long = { System.currentTimeMillis() / 1000 },
) : AccessTokenProvider {
    private var domain: String? = baseDomain ?: store.session()?.baseDomain
    private val _state = MutableStateFlow<AuthState>(domain?.let { store.session(it) }?.let { AuthState.SignedIn(it) } ?: AuthState.SignedOut)
    val state: StateFlow<AuthState> = _state.asStateFlow()
    private val refreshLock = Mutex()

    val session: StoredSession? get() = (_state.value as? AuthState.SignedIn)?.session
    val isSignedIn: Boolean get() = _state.value is AuthState.SignedIn
    val baseDomain: String? get() = domain

    fun signIn(session: StoredSession) {
        domain = session.baseDomain
        store.saveSession(session)
        store.saveClientId(session.baseDomain, session.clientId)
        _state.value = AuthState.SignedIn(session)
    }

    /** A change to the stored session that is not a sign-in (the address learnt from the suite). */
    fun update(change: (StoredSession) -> StoredSession) {
        val s = session ?: return
        val updated = change(s)
        store.saveSession(updated)
        _state.value = AuthState.SignedIn(updated)
    }

    /** Forgets the session here; [revokeAndSignOut] also tells the suite. */
    fun forget() {
        val d = domain
        if (d != null) store.removeSession(d)
        _state.value = AuthState.SignedOut
        if (d != null) onSignedOut(d)
    }

    /** Revokes the app's tokens at the suite's login (RFC 7009, best effort) and forgets them. */
    suspend fun revokeAndSignOut() {
        val s = session
        if (s != null) {
            s.tokens.refreshToken?.let { runCatching { tokenEndpoint.revoke(s.oauth, s.clientId, it, "refresh_token") } }
            runCatching { tokenEndpoint.revoke(s.oauth, s.clientId, s.tokens.accessToken, "access_token") }
        }
        forget()
    }

    override fun currentAccessToken(): String? = session?.tokens?.accessToken

    /** A token good for at least a little while: refreshed first when it is about to expire. */
    suspend fun freshAccessToken(): String? {
        val s = session ?: return null
        if (!s.tokens.isExpired(clock())) return s.tokens.accessToken
        return refresh(s.tokens.accessToken)
    }

    /**
     * OkHttp's authenticator runs on its own thread: anything but an IOException thrown there ends the process, so a
     * refresh that fails for any other reason (the login unreachable, an answer it cannot read) answers null and the
     * call ends in its 401.
     */
    override fun refreshAfter401(failed: String?): String? = runBlocking { runCatching { refresh(failed) }.getOrNull() }

    /**
     * Refreshes unless the session's token already differs from [failed] (another caller refreshed meanwhile).
     * Returns the token to use, or null when signed out.
     */
    suspend fun refresh(failed: String?): String? = refreshLock.withLock {
        val s = session ?: return null
        if (failed != null && s.tokens.accessToken != failed) return s.tokens.accessToken
        val refreshToken = s.tokens.refreshToken ?: run { forget(); return null }
        val answer = try {
            tokenEndpoint.refresh(s.oauth, s.clientId, refreshToken)
        } catch (e: SignedOutByServer) {
            forget()
            return null
        }
        val tokens = TokenSet(
            accessToken = answer.accessToken,
            // the login rotates the refresh token; one that stays (no new one) is kept
            refreshToken = answer.refreshToken ?: refreshToken,
            expiresAt = clock() + answer.expiresIn,
            scope = answer.scope ?: s.tokens.scope,
        )
        val updated = s.copy(tokens = tokens)
        // detached while the refresh was out: the new tokens are not kept
        if (store.session(s.baseDomain) == null) return null
        store.saveSession(updated)
        _state.value = AuthState.SignedIn(updated)
        tokens.accessToken
    }

    companion object {
        fun tokensOf(answer: TokenResponse, now: Long = System.currentTimeMillis() / 1000): TokenSet =
            TokenSet(answer.accessToken, answer.refreshToken, now + answer.expiresIn, answer.scope)
    }
}
