package hearth.android.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountLabelTest {
    private val address = "someone@example-suite.org"   // 25 characters

    @Test fun `the full address when it fits`() {
        assertEquals(address, AccountLabel.fitChars(address, 25))
        assertEquals(address, AccountLabel.fitChars(address, 40))
    }

    @Test fun `shortened to the room there is`() {
        // name: three characters and "..", domain: its start, "..", its last three
        assertEquals("som..@example..org", AccountLabel.fitChars(address, 18))
        assertEquals("som..@exampl..org", AccountLabel.fitChars(address, 17))
        assertEquals("som..@e..org", AccountLabel.fitChars(address, 12))
        // the name alone shortened when the whole domain still fits
        assertEquals("som..@example-suite.org", AccountLabel.fitChars(address, 24))
    }

    @Test fun `very narrow gives the shortest form and the row clips the rest`() {
        assertEquals("som..@..org", AccountLabel.fitChars(address, 11))
        assertEquals("som..@..org", AccountLabel.fitChars(address, 3))
        assertEquals("som..@..org", AccountLabel.fit(address) { false })
    }

    @Test fun `a short name is kept whole`() {
        assertEquals("ann@exam..net", AccountLabel.fitChars("ann@example.net", 13))
        assertEquals("ann@..net", AccountLabel.shortened("ann@example.net", 0))
        assertEquals("a@example.net", AccountLabel.shortened("a@example.net", 20))
    }

    @Test fun `the shortened form by its parts`() {
        assertEquals("som..@exa..org", AccountLabel.shortened(address, 3))
        assertEquals("som..@example-suite.org", AccountLabel.shortened(address, 100))
        assertEquals("example.net", AccountLabel.fitChars("example.net", 5))   // no @: as it is
    }

    @Test fun `the fit follows a measure, not only characters`() {
        // a measure where every character is 10 px and the room is 170 px
        assertEquals("som..@exampl..org".length, AccountLabel.fit(address) { it.length * 10 <= 170 }.length)
    }
}

class UnreadSummaryTest {
    private val rows = UnreadSummary.rows(
        listOf("example.net" to "me@example.net", "example.org" to "you@example.org", "example.com" to "them@example.com"),
        mapOf("example.net" to 4L, "example.org" to 7L, "example.com" to null),
        active = "example.net",
    )

    @Test fun `the others' unread is the red number, the active one's is not in it`() {
        assertEquals(7L, UnreadSummary.othersTotal(rows))
        assertEquals(listOf(true, false, false), rows.map { it.active })
        assertEquals(listOf(4L, 7L, 0L), rows.map { it.unread })   // a folder not on the phone yet counts 0
    }

    @Test fun `no other unread hides the number`() {
        val one = UnreadSummary.rows(listOf("example.net" to "me@example.net"), mapOf("example.net" to 12L), "example.net")
        assertEquals(0L, UnreadSummary.othersTotal(one))
        assertNull(UnreadSummary.badge(UnreadSummary.othersTotal(one)))
    }

    @Test fun `switching moves the count`() {
        val switched = UnreadSummary.rows(rows.map { it.baseDomain to it.address }, rows.associate { it.baseDomain to it.unread }, active = "example.org")
        assertEquals(4L, UnreadSummary.othersTotal(switched))
        assertEquals("example.org", switched.single { it.active }.baseDomain)
    }

    @Test fun `badges`() {
        assertNull(UnreadSummary.badge(0)); assertNull(UnreadSummary.badge(-3))
        assertEquals("5", UnreadSummary.badge(5)); assertEquals("999+", UnreadSummary.badge(1200))
    }
}
