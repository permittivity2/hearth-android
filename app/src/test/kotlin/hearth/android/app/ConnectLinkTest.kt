package hearth.android.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectLinkTest {
    @Test fun `the https link of the account page and the welcome mail`() {
        assertEquals(ConnectTarget("example.com", "you@example.com"), ConnectLink.parse("https://account.example.com/app/connect?u=you%40example.com"))
        assertEquals(ConnectTarget("example.com", "you@example.com"), ConnectLink.parse("HTTPS://Account.Example.com/app/connect/?u=you@example.com"))
        assertEquals(ConnectTarget("example.com", null), ConnectLink.parse("https://account.example.com/app/connect"))
        assertEquals(ConnectTarget("example.com", null), ConnectLink.parse("https://account.example.com/app/connect?u=not-an-address"))
    }

    @Test fun `the scheme link of the QR code`() {
        assertEquals(ConnectTarget("example.com", "you@example.com"), ConnectLink.parse("hearth://connect?bd=example.com&u=you%40example.com"))
        assertEquals(ConnectTarget("example.com", null), ConnectLink.parse("hearth://connect?bd=example.com"))
    }

    @Test fun `what is not a connect link`() {
        assertNull(ConnectLink.parse(null))
        assertNull(ConnectLink.parse(""))
        assertNull(ConnectLink.parse("https://example.com/app/connect"))          // no account. host
        assertNull(ConnectLink.parse("https://account.example.com/other"))
        assertNull(ConnectLink.parse("hearth://other?bd=example.com"))
        assertNull(ConnectLink.parse("hearth://connect?bd=nodomain"))
        assertNull(ConnectLink.parse("mailto:you@example.com"))
        assertNull(ConnectLink.parse("just words"))
    }

    @Test fun `the links the app would show`() {
        assertEquals("https://account.example.com/app/connect?u=you%40example.com", ConnectLink.https("example.com", "you@example.com"))
        assertEquals("hearth://connect?bd=example.com&u=you%40example.com", ConnectLink.scheme("example.com", "you@example.com"))
        assertEquals("https://account.example.com/app/connect", ConnectLink.https("example.com", null))
        assertEquals(ConnectTarget("example.com", "a b@example.com"), ConnectLink.parse(ConnectLink.https("example.com", "a b@example.com")))
    }
}
