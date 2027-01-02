package hearth.android.app.entry

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A clock the test moves by hand. */
class FakeClock(var wall: Long = 1_000_000_000_000L, var elapsed: Long = 50_000L, var boot: Int = 7) : EntryClock {
    override fun wall() = wall
    override fun elapsed() = elapsed
    override fun boot() = boot
    fun pass(ms: Long) { wall += ms; elapsed += ms }
}

/** SharedPreferences in a map. */
class MapPrefs : SharedPreferences {
    val map = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String, defValue: String?) = map[key] as String? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String, defValue: Int) = map[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = map[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = map[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = map[key] as Boolean? ?: defValue
    override fun contains(key: String) = map[key] != null
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        var cleared = false
        override fun putString(key: String, value: String?): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor { pending[key] = values; return this }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending[key] = value; return this }
        override fun remove(key: String): SharedPreferences.Editor { pending[key] = null; return this }
        override fun clear(): SharedPreferences.Editor { cleared = true; return this }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { if (cleared) map.clear(); pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v } }
    }
}

class EntryVaultTest {
    private val clock = FakeClock()
    private val prefs = MapPrefs()
    private fun vault() = EntryVault(prefs, clock)
    private val min = 60_000L

    @Test fun `a code of characters opens, a wrong one does not`() {
        val v = vault()
        assertFalse(v.hasCode())
        v.set(EntryKind.TEXT, "blue42", emptyList())
        assertTrue(v.hasCode()); assertTrue(v.enabled.value)
        assertEquals(EntryResult.Opened, v.check(EntryKind.TEXT, "blue42", emptyList()))
        assertTrue(v.check(EntryKind.TEXT, "blue43", emptyList()) is EntryResult.Wrong)
    }

    @Test fun `a code of each picture kind opens with its picks in order and only in order`() {
        for ((kind, picks) in listOf(EntryKind.ANIMALS to listOf("dog", "cat", "frog", "owl"), EntryKind.CARS to listOf("car", "bus", "rocket", "canoe", "train"), EntryKind.FOODS to listOf("pizza", "apple", "cake", "corn"))) {
            val v = EntryVault(MapPrefs(), clock)
            v.set(kind, "", picks)
            assertEquals(kind, v.kind())
            assertTrue(v.check(kind, "", picks.reversed()) is EntryResult.Wrong)
            assertEquals(EntryResult.Opened, v.check(kind, "", picks))
        }
    }

    @Test fun `the same characters as another kind are wrong`() {
        val v = vault(); v.set(EntryKind.ANIMALS, "", listOf("dog", "cat", "frog", "owl"))
        assertTrue(v.check(EntryKind.TEXT, "dog,cat,frog,owl", emptyList()) is EntryResult.Wrong)
    }

    @Test fun `nothing of the code is in the stored values`() {
        val v = vault(); v.set(EntryKind.TEXT, "correct-horse", emptyList())
        assertTrue(prefs.map.values.none { it.toString().contains("correct-horse") })
        v.set(EntryKind.CARS, "", listOf("car", "bus", "train", "ship"))
        assertTrue(prefs.map.values.none { it.toString().contains("train") })
    }

    @Test fun `three wrong tries wait 10 minutes, the count is kept across a restart of the app`() {
        var v = vault(); v.set(EntryKind.TEXT, "blue42", emptyList())
        assertEquals(EntryResult.Wrong(1, 0), v.check(EntryKind.TEXT, "x1x1", emptyList()))
        assertEquals(EntryResult.Wrong(0, 0), v.check(EntryKind.TEXT, "x2x2", emptyList()))
        assertEquals(EntryResult.Wrong(0, 10 * min), v.check(EntryKind.TEXT, "x3x3", emptyList()))
        // the process is killed: a new vault over the same storage still waits
        v = vault()
        clock.pass(9 * min + 40_000)
        assertEquals(20_000, v.remainingMillis())
        assertEquals(EntryResult.Waiting(20_000), v.check(EntryKind.TEXT, "blue42", emptyList()))   // even the right code waits
        clock.pass(20_000)
        assertEquals(0, v.remainingMillis())
        assertEquals(EntryResult.Opened, v.check(EntryKind.TEXT, "blue42", emptyList()))
        assertEquals(0, v.failures())
    }

    @Test fun `each further wrong try waits longer and a right code starts over`() {
        val v = vault(); v.set(EntryKind.TEXT, "blue42", emptyList())
        val expected = listOf(0L, 0L, 10 * min, 60 * min, 12 * 60 * min, 24 * 60 * min, 7 * 24 * 60 * min)
        expected.forEachIndexed { i, wait ->
            val r = v.check(EntryKind.TEXT, "nope$i", emptyList()) as EntryResult.Wrong
            assertEquals("try ${i + 1}", wait, r.waitMillis)
            clock.pass(wait)
        }
        assertEquals(7, v.failures())
        assertEquals(EntryResult.Opened, v.check(EntryKind.TEXT, "blue42", emptyList()))
        assertEquals(0, v.failures())
        assertEquals(EntryResult.Wrong(1, 0), v.check(EntryKind.TEXT, "nope", emptyList()))
    }

    @Test fun `a wall clock set back does not shorten the wait, even after the app was killed`() {
        var v = vault(); v.set(EntryKind.TEXT, "blue42", emptyList())
        repeat(3) { v.check(EntryKind.TEXT, "no$it", emptyList()) }
        clock.elapsed += 4 * min; clock.wall -= 3 * 24 * 60 * min       // 4 minutes really passed; the clock went back 3 days
        v = vault()
        assertEquals(6 * min, v.remainingMillis())
        assertTrue(v.check(EntryKind.TEXT, "blue42", emptyList()) is EntryResult.Waiting)
    }

    @Test fun `after a restart of the phone the wall clock alone counts`() {
        var v = vault(); v.set(EntryKind.TEXT, "blue42", emptyList())
        repeat(3) { v.check(EntryKind.TEXT, "no$it", emptyList()) }
        clock.boot = 8; clock.elapsed = 1_000; clock.wall += 3 * min
        v = vault()
        assertEquals(7 * min, v.remainingMillis())
    }

    @Test fun `the timeout is the person's, within the realm's maximum, else the default`() {
        val v = vault()
        assertEquals(15, v.effectiveTimeoutMinutes(15, 40_320))
        v.setTimeoutMinutes(90); assertEquals(90, v.effectiveTimeoutMinutes(15, 40_320))
        // the realm lowers its maximum later: the person's length is cut to it
        assertEquals(60, v.effectiveTimeoutMinutes(15, 60))
        // nothing chosen: the realm's default
        assertEquals(10, EntryVault(MapPrefs(), clock).effectiveTimeoutMinutes(10, 40_320))
    }

    @Test fun `setting a new code clears the wait and turning it off forgets it`() {
        val v = vault(); v.set(EntryKind.TEXT, "blue42", emptyList())
        repeat(3) { v.check(EntryKind.TEXT, "no$it", emptyList()) }
        assertTrue(v.remainingMillis() > 0)
        v.set(EntryKind.FOODS, "", listOf("pizza", "cake", "corn", "apple"))   // "Forgot it" -> a new code
        assertEquals(0, v.remainingMillis()); assertEquals(0, v.failures())
        v.clear()
        assertFalse(v.hasCode()); assertFalse(v.enabled.value)
        assertEquals(EntryResult.NoCode, v.check(EntryKind.TEXT, "x", emptyList()))
    }

    @Test fun `the offer is asked once`() {
        val v = vault()
        assertFalse(v.offerAnswered()); v.answerOffer(); assertTrue(vault().offerAnswered())
        v.reset(); assertFalse(vault().offerAnswered())
    }
}
