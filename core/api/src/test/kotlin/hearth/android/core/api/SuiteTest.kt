package hearth.android.core.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SuiteTest {
    @Test fun `derives the three addresses from the base domain`() {
        val s = Suite.of("Example.COM")
        assertEquals("example.com", s.baseDomain)
        assertEquals("https://api.example.com/", s.apiBase.toString())
        assertEquals("https://login.example.com/", s.loginBase.toString())
        assertEquals("https://account.example.com/", s.accountBase.toString())
        assertEquals("https://api.example.com/api/v1/drive/list", s.api("/api/v1/drive/list").toString())
    }

    @Test fun `normalizes what a person types`() {
        assertEquals("example.com", Suite.normalizeBaseDomain("https://example.com/"))
        assertEquals("example.com", Suite.normalizeBaseDomain("account.example.com"))
        assertEquals("example.com", Suite.normalizeBaseDomain("  login.example.com/login?next=/ "))
        assertEquals("mail.co.uk", Suite.normalizeBaseDomain("mail.co.uk"))          // only the suite's own hosts are stripped
        assertEquals("mail.co.uk", Suite.normalizeBaseDomain("login.mail.co.uk"))
        assertEquals("hearth.example.com", Suite.normalizeBaseDomain("https://api.hearth.example.com/api/v1"))
        assertThrows(IllegalArgumentException::class.java) { Suite.normalizeBaseDomain("not a domain") }
        assertThrows(IllegalArgumentException::class.java) { Suite.normalizeBaseDomain("localhost") }
    }

    @Test fun `knows a domain name from noise`() {
        assertTrue(Suite.looksLikeDomain("example.com"))
        assertTrue(Suite.looksLikeDomain("a-b.example.org"))
        assertFalse(Suite.looksLikeDomain("example"))
        assertFalse(Suite.looksLikeDomain("-x.example.com"))
        assertFalse(Suite.looksLikeDomain("ex ample.com"))
    }
}
