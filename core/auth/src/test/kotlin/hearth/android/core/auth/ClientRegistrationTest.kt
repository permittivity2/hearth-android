package hearth.android.core.auth

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ClientRegistrationTest {
    private lateinit var server: MockWebServer
    @Before fun up() { server = MockWebServer(); server.start() }
    @After fun down() { server.shutdown() }

    private val request = ClientRegistrationRequest(redirectUris = listOf("com.example.hearth:/oauth2redirect"), clientName = "Hearth for Android", softwareVersion = "0.1.0")

    @Test fun `registers as a public client with the private-use redirect`() = runTest {
        server.enqueue(json(201, """{"client_id": "app_nYrxvBE7om835cUOkEiSSSBQ", "client_id_issued_at": 1766700000, "client_name": "Hearth for Android", "redirect_uris": ["com.example.hearth:/oauth2redirect"], "token_endpoint_auth_method": "none", "scope": "read write offline_access"}"""))
        val r = ClientRegistration(http).register(server.metadata(), request)
        assertEquals("app_nYrxvBE7om835cUOkEiSSSBQ", r.clientId)
        val req = server.takeRequest()
        assertEquals("/oauth/register", req.path)
        val body = req.body.readUtf8()
        assertTrue(body, body.contains("\"redirect_uris\":[\"com.example.hearth:/oauth2redirect\"]"))
        assertTrue(body, body.contains("\"token_endpoint_auth_method\":\"none\""))
        assertTrue(body, body.contains("\"software_id\":\"hearth-android\""))
        assertTrue(body, body.contains("\"scope\":\"read write offline_access\""))
    }

    @Test fun `a login older than 0_106 refuses the scheme and the app says which hearthd is needed`() = runTest {
        server.enqueue(json(400, """{"error": "invalid_redirect_uri", "error_description": "a redirect URI is https, or http on localhost / 127.0.0.1 / [::1] for a client on this machine"}"""))
        val e = try { ClientRegistration(http).register(server.metadata(), request); null } catch (e: RegistrationRefused) { e }
        assertEquals("invalid_redirect_uri", e!!.code)
        assertTrue(e.message, e.message!!.contains("hearthd $HEARTHD_WITH_APP_REDIRECTS or newer"))
        assertTrue(e.message, e.message!!.contains("com.example.hearth:/oauth2redirect"))
    }

    @Test fun `registration switched off, and the rate limit`() = runTest {
        server.enqueue(json(403, """{"error": "access_denied", "error_description": "this suite does not take client registrations: ask its administrator to register the app"}"""))
        var e = try { ClientRegistration(http).register(server.metadata(), request); null } catch (e: RegistrationRefused) { e }
        assertTrue(e!!.message!!.contains("ask its administrator"))
        server.enqueue(json(429, """{"error": "rate_limited", "error_description": "too many registrations from this address in the last hour (10 allowed)"}"""))
        e = try { ClientRegistration(http).register(server.metadata(), request); null } catch (e: RegistrationRefused) { e }
        assertTrue(e!!.message!!.contains("try again in an hour"))
        // metadata without a registration endpoint: refused before any call
        e = try { ClientRegistration(http).register(server.metadata(registration = false), request); null } catch (e: RegistrationRefused) { e }
        assertEquals("registration_disabled", e!!.code)
        assertEquals(2, server.requestCount)
    }
}
