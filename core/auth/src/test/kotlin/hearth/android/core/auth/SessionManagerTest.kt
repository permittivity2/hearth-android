package hearth.android.core.auth

import hearth.android.core.api.ApiError
import hearth.android.core.api.HearthClient
import hearth.android.core.api.apiCall
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SessionManagerTest {
    private lateinit var server: MockWebServer
    private var now = 1_000_000L
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private fun manager(store: TokenStore = InMemoryTokenStore()) = SessionManager(store, TokenEndpoint(http)) { now }

    @Test fun `the store round-trips a session and the client id per base domain`() {
        val store = InMemoryTokenStore()
        val m = manager(store)
        assertFalse(m.isSignedIn)
        m.signIn(session(server, TokenSet("at1", "rt1", now + 3600)))
        assertTrue(m.isSignedIn)
        assertEquals("app_1", store.clientId("example.test"))
        assertEquals("at1", manager(store).currentAccessToken())   // a second manager over the same store finds it
        m.forget()
        assertNull(store.session())
        assertEquals("app_1", store.clientId("example.test"))       // the registration outlives the sign-out
    }

    @Test fun `a 401 from the API refreshes through the login and retries`() = runTest {
        val store = InMemoryTokenStore()
        val m = manager(store)
        m.signIn(session(server, TokenSet("at1", "rt1", now + 3600)))
        server.enqueue(json(401, """{"error": "not signed in"}"""))                                              // the API: the token is dead
        server.enqueue(json(200, """{"access_token": "at2", "token_type": "Bearer", "expires_in": 3600, "refresh_token": "rt2"}"""))   // the login: a new pair
        server.enqueue(json(200, """{"account_id": 1, "email": "you@example.com"}"""))                              // the API again
        val client = HearthClient(server.suite(), m, userAgent = "test")
        assertEquals("you@example.com", apiCall { client.api.account() }.email)
        assertEquals("Bearer at1", server.takeRequest().getHeader("Authorization"))
        assertEquals("grant_type=refresh_token&refresh_token=rt1&client_id=app_1", server.takeRequest().body.readUtf8())
        assertEquals("Bearer at2", server.takeRequest().getHeader("Authorization"))
        assertEquals("rt2", store.session()!!.tokens.refreshToken)
        assertEquals(now + 3600, store.session()!!.tokens.expiresAt)
    }

    @Test fun `a refresh the login refuses signs the app out`() = runTest {
        val m = manager()
        m.signIn(session(server, TokenSet("at1", "rt1", now + 3600)))
        server.enqueue(json(401, """{"error": "not signed in"}"""))
        server.enqueue(json(400, """{"error": "invalid_grant", "error_description": "the refresh token is not valid any more"}"""))
        val e = try { apiCall { HearthClient(server.suite(), m, userAgent = "test").api.account() }; null } catch (e: ApiError) { e }
        assertEquals(401, e!!.status)
        assertFalse(m.isSignedIn)
        assertTrue(m.state.value is AuthState.SignedOut)
    }

    @Test fun `a refresh refused because the app's registration is gone signs out instead of crashing`() = runTest {
        val m = manager()
        m.signIn(session(server, TokenSet("at1", "rt1", now + 3600)))
        server.enqueue(json(401, """{"error": "not signed in"}"""))
        server.enqueue(json(401, """{"error": "invalid_client", "error_description": "no such client"}"""))
        val e = try { apiCall { HearthClient(server.suite(), m, userAgent = "test").api.account() }; null } catch (e: ApiError) { e }
        assertEquals(401, e!!.status)
        assertFalse(m.isSignedIn)
    }

    @Test fun `a refresh that fails some other way ends the call in its 401 and keeps the session`() = runTest {
        val m = manager()
        m.signIn(session(server, TokenSet("at1", "rt1", now + 3600)))
        server.enqueue(json(401, """{"error": "not signed in"}"""))
        server.enqueue(json(500, """{"error": "server_error"}"""))
        val e = try { apiCall { HearthClient(server.suite(), m, userAgent = "test").api.account() }; null } catch (e: ApiError) { e }
        assertEquals(401, e!!.status)
        assertTrue(m.isSignedIn)
    }

    @Test fun `a token already replaced is not refreshed again`() = runTest {
        val m = manager()
        m.signIn(session(server, TokenSet("at2", "rt2", now + 3600)))
        assertEquals("at2", m.refresh(failed = "at1"))   // someone else refreshed meanwhile: hand out the current one, no call
        assertEquals(0, server.requestCount)
    }

    @Test fun `an expiring token is refreshed ahead of a call`() = runTest {
        val m = manager()
        m.signIn(session(server, TokenSet("at1", "rt1", now + 10)))
        server.enqueue(json(200, """{"access_token": "at2", "token_type": "Bearer", "expires_in": 3600, "refresh_token": "rt2"}"""))
        assertEquals("at2", m.freshAccessToken())
        now += 100
        assertEquals("at2", m.freshAccessToken())   // still good: no second call
        assertEquals(1, server.requestCount)
    }

    @Test fun `a refresh without a new refresh token keeps the old one`() = runTest {
        val m = manager()
        m.signIn(session(server, TokenSet("at1", "rt1", now + 10)))
        server.enqueue(json(200, """{"access_token": "at2", "token_type": "Bearer", "expires_in": 3600}"""))
        m.freshAccessToken()
        assertEquals("rt1", m.session!!.tokens.refreshToken)
    }

    @Test fun `sign out revokes both tokens at the login and forgets them`() = runTest {
        val store = InMemoryTokenStore()
        val m = manager(store)
        m.signIn(session(server, TokenSet("at1", "rt1", now + 3600)))
        server.enqueue(json(200, "{}")); server.enqueue(json(200, "{}"))
        m.revokeAndSignOut()
        assertFalse(m.isSignedIn)
        assertNull(store.session())
        val bodies = listOf(server.takeRequest().body.readUtf8(), server.takeRequest().body.readUtf8())
        assertTrue(bodies.any { it.startsWith("token=rt1") } && bodies.any { it.startsWith("token=at1") })
    }
}
