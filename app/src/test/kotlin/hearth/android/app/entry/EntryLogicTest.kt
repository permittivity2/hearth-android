package hearth.android.app.entry

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryLogicTest {
    // ---- hashing -----------------------------------------------------------------------------------------------------
    @Test fun `a hash checks the right secret and refuses another, and two hashes of one secret differ by salt`() {
        val h = EntryHashing.create("text:open sesame", iterations = 1000)
        assertTrue(h.matches("text:open sesame"))
        assertFalse(h.matches("text:open sesamE"))
        val h2 = EntryHashing.create("text:open sesame", iterations = 1000)
        assertFalse(h.salt.contentEquals(h2.salt))
        assertFalse(h.hash.contentEquals(h2.hash))
    }

    @Test fun `the hash never holds the code`() {
        val h = EntryHashing.create("text:hunter22", iterations = 1000)
        assertFalse(String(h.hash, Charsets.ISO_8859_1).contains("hunter22"))
        assertEquals(32, h.hash.size)
    }

    @Test fun `a typed code and a picked code never collide`() {
        assertFalse(EntryRules.secret(EntryKind.TEXT, "tiger,lion,frog,owl", emptyList()) == EntryRules.secret(EntryKind.ANIMALS, "", listOf("tiger", "lion", "frog", "owl")))
        assertFalse(EntryRules.secret(EntryKind.ANIMALS, "", listOf("a", "b", "c", "d")) == EntryRules.secret(EntryKind.CARS, "", listOf("a", "b", "c", "d")))
    }

    @Test fun `typed text is compared after Unicode normalisation`() {
        assertEquals(EntryRules.secret(EntryKind.TEXT, "caf\u00e9", emptyList()), EntryRules.secret(EntryKind.TEXT, "cafe\u0301", emptyList()))
    }

    // ---- the rules of a code ---------------------------------------------------------------------------------------------
    private val animals = EntryPictures.names(EntryKind.ANIMALS).toSet()

    @Test fun `text is 4 to 32 characters`() {
        assertNotNull(EntryRules.problem(EntryKind.TEXT, "abc", emptyList(), emptySet()))
        assertNull(EntryRules.problem(EntryKind.TEXT, "abcd", emptyList(), emptySet()))
        assertNull(EntryRules.problem(EntryKind.TEXT, "a".repeat(32), emptyList(), emptySet()))
        assertNotNull(EntryRules.problem(EntryKind.TEXT, "a".repeat(33), emptyList(), emptySet()))
    }

    @Test fun `pictures are 4 to 10 from the grid`() {
        val p = animals.toList()
        assertNotNull(EntryRules.problem(EntryKind.ANIMALS, "", p.take(3), animals))
        assertNull(EntryRules.problem(EntryKind.ANIMALS, "", p.take(4), animals))
        assertNull(EntryRules.problem(EntryKind.ANIMALS, "", p.take(10), animals))
        assertNotNull(EntryRules.problem(EntryKind.ANIMALS, "", p.take(11), animals))
        assertNotNull(EntryRules.problem(EntryKind.ANIMALS, "", listOf("dog", "cat", "frog", "unicorn"), animals))
    }

    @Test fun `each grid has 24 distinct names, stable and plain`() {
        for (k in listOf(EntryKind.ANIMALS, EntryKind.CARS, EntryKind.FOODS)) {
            val n = EntryPictures.names(k)
            assertEquals(k.key, 24, n.size)
            assertEquals(k.key, 24, n.toSet().size)
            assertTrue(n.all { it.matches(Regex("[a-z]+(-[a-z]+)*")) })
        }
        assertTrue("fire-truck" in EntryPictures.names(EntryKind.CARS)); assertTrue("pizza" in EntryPictures.names(EntryKind.FOODS))
        // the glyphs are drawn by the phone; what is stored is the name
        assertEquals("\uD83C\uDF55", EntryPictures.glyph(EntryKind.FOODS, "pizza"))
        assertEquals("Fire truck", EntryPictures.label("fire-truck"))
        // no glyph is used twice inside a grid
        assertEquals(24, EntryPictures.CARS.map { it.second }.toSet().size); assertEquals(24, EntryPictures.FOODS.map { it.second }.toSet().size)
    }

    // ---- the wait --------------------------------------------------------------------------------------------------------
    private val min = 60_000L; private val hour = 60 * min; private val day = 24 * hour

    @Test fun `two wrong tries are free, the third waits 10 minutes, then it escalates`() {
        assertEquals(0, WrongCodeWait.after(0)); assertEquals(0, WrongCodeWait.after(1)); assertEquals(0, WrongCodeWait.after(2))
        assertEquals(10 * min, WrongCodeWait.after(3))
        assertEquals(hour, WrongCodeWait.after(4))
        assertEquals(12 * hour, WrongCodeWait.after(5))
        assertEquals(day, WrongCodeWait.after(6))
        assertEquals(7 * day, WrongCodeWait.after(7))
        assertEquals(30 * day, WrongCodeWait.after(8))
        assertEquals(365 * day, WrongCodeWait.after(9))
        assertEquals(3650 * day, WrongCodeWait.after(10))
        assertEquals(36500 * day, WrongCodeWait.after(11))
        assertEquals(36500 * day, WrongCodeWait.after(500))
    }

    @Test fun `the wait runs down by the wall clock`() {
        assertEquals(10 * min - 30_000, WrongCodeWait.remaining(10 * min, startWall = 1_000, startElapsed = 5_000, sameBoot = true, nowWall = 31_000, nowElapsed = 35_000))
        assertEquals(0, WrongCodeWait.remaining(10 * min, 1_000, 5_000, true, 1_000 + 10 * min, 5_000 + 10 * min))
        assertEquals(0, WrongCodeWait.remaining(0, 1_000, 5_000, true, 0, 0))
    }

    @Test fun `a wall clock set back does not shorten the wait`() {
        // 5 minutes really passed (elapsed realtime), but the wall clock was set back a day: still 5 minutes to go
        val left = WrongCodeWait.remaining(10 * min, startWall = 100 * day, startElapsed = 1_000, sameBoot = true, nowWall = 99 * day, nowElapsed = 1_000 + 5 * min)
        assertEquals(5 * min, left)
    }

    @Test fun `after a restart only the wall clock counts, and it never counts below zero`() {
        assertEquals(7 * min, WrongCodeWait.remaining(10 * min, startWall = 0, startElapsed = 999_999_999, sameBoot = false, nowWall = 3 * min, nowElapsed = 1_000))
        assertEquals(10 * min, WrongCodeWait.remaining(10 * min, startWall = 50 * day, startElapsed = 0, sameBoot = false, nowWall = 49 * day, nowElapsed = 0))
    }

    @Test fun `the countdown is said in plain words`() {
        assertEquals("9 min 40 s", WrongCodeWait.say(9 * min + 40_000))
        assertEquals("10 min", WrongCodeWait.say(10 * min))
        assertEquals("45 s", WrongCodeWait.say(45_000))
        assertEquals("1 h", WrongCodeWait.say(hour))
        assertEquals("11 h 58 min", WrongCodeWait.say(12 * hour - 61_000))
        assertEquals("1 day", WrongCodeWait.say(day))
        assertEquals("1 year", WrongCodeWait.say(365 * day))
        assertEquals("10 years", WrongCodeWait.say(3650 * day))
        assertEquals("100 years", WrongCodeWait.say(36500 * day))
    }

    // ---- the entry timeout -----------------------------------------------------------------------------------------------
    private fun ok(s: String, max: Long = EntryTimeout.MAX_MINUTES): Long = (EntryTimeout.parse(s, max) as EntryTimeout.Parsed.Ok).minutes
    private fun bad(s: String, max: Long = EntryTimeout.MAX_MINUTES): String = (EntryTimeout.parse(s, max) as EntryTimeout.Parsed.Bad).why

    @Test fun `plain minutes`() { assertEquals(90, ok("90")); assertEquals(1, ok("1")); assertEquals(15, ok(" 15 ")) }

    @Test fun `units combine in any case`() {
        assertEquals(2 * 1440 + 4 * 60 + 5, ok("2d4h5m"))
        assertEquals(10_080, ok("1w"))
        assertEquals(10_080, ok("1W"))
        assertEquals(90, ok("1h30m"))
        assertEquals(1440, ok("1D"))
        assertEquals(2 * 1440 + 4 * 60 + 5, ok("2D 4H 5M"))
        assertEquals(40_320, ok("4w"))
        assertEquals(40_320, ok("28d"))
        assertEquals(40_320, ok("40320"))
    }

    @Test fun `errors are plain sentences`() {
        assertTrue(bad("").startsWith("Type how long"))
        assertTrue(bad("abc").startsWith("Use minutes"))
        assertTrue(bad("2x").startsWith("Use minutes"))
        assertTrue(bad("d2").startsWith("Use minutes"))
        assertTrue(bad("2d2d").startsWith("Each unit only once"))
        assertTrue(bad("0").startsWith("At least 1"))
        assertTrue(bad("0m").startsWith("At least 1"))
        assertTrue(bad("-5").startsWith("Use minutes"))
    }

    @Test fun `above the maximum is refused with the maximum said`() {
        assertEquals("That is too long. The most is 4 weeks.", bad("40321"))
        assertTrue(bad("5w").contains("4 weeks"))
        assertTrue(bad("29d").contains("4 weeks"))
        assertTrue(bad("99999999999999999999").contains("too long"))
        assertTrue(bad("2d", max = 1440).contains("1 day"))
        assertEquals(1440, ok("1d", max = 1440))
    }

    @Test fun `the quick buttons are 1 minute, 15 minutes, 1 hour, 1 day, 1 week`() {
        assertEquals(listOf(1L, 15L, 60L, 1440L, 10_080L), EntryTimeout.PRESETS.map { it.second })
        assertEquals("2 weeks", EntryTimeout.say(20_160)); assertEquals("1 h 30 min", EntryTimeout.say(90)); assertEquals("4 weeks", EntryTimeout.say(40_320))
    }

    @Test fun `the window is secure whenever a code is set and the app is locked or not in front`() {
        assertFalse(EntryGuard.secureWindow(codeSet = false, locked = true, inFront = false))
        assertFalse(EntryGuard.secureWindow(codeSet = true, locked = false, inFront = true))
        assertTrue(EntryGuard.secureWindow(codeSet = true, locked = true, inFront = true))
        assertTrue(EntryGuard.secureWindow(codeSet = true, locked = false, inFront = false))
    }
}
