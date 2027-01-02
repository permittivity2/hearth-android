package hearth.android.core.api

import kotlinx.serialization.decodeFromString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The account answer's new, additive fields (the Vault model's contract): realm_name and app.entry_code. */
class EntryCodeRulesTest {
    @Test fun `the suite's realm name and entry code numbers are read`() {
        val a = HearthJson.decodeFromString<Account>("""{"account_id":1,"email":"a@b.org","realm_name":"MailMasker",
            "app":{"package":"com.x","entry_code":{"default_timeout_minutes":30,"max_timeout_minutes":1440}},
            "vault":{"available":false,"available_until":null,"enrolled":false}}""")
        assertEquals("MailMasker", a.realmName)
        assertEquals(30, a.entryCodeRules.defaultTimeoutMinutes)
        assertEquals(1440, a.entryCodeRules.maxTimeoutMinutes)
    }

    @Test fun `a suite that sends none gets 15 minutes and 28 days`() {
        val a = HearthJson.decodeFromString<Account>("""{"account_id":1,"email":"a@b.org"}""")
        assertNull(a.realmName)
        assertEquals(15, a.entryCodeRules.defaultTimeoutMinutes)
        assertEquals(40_320, a.entryCodeRules.maxTimeoutMinutes)
        val b = HearthJson.decodeFromString<Account>("""{"account_id":1,"email":"a@b.org","app":{"package":"com.x"}}""")
        assertEquals(40_320, b.entryCodeRules.maxTimeoutMinutes)
    }
}
