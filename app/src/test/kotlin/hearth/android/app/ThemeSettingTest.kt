package hearth.android.app

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeSettingTest {
    @Test fun `System follows the phone, Dark and Light do not`() {
        assertTrue(ThemeChoice.SYSTEM.isDark(systemDark = true))
        assertFalse(ThemeChoice.SYSTEM.isDark(systemDark = false))
        assertTrue(ThemeChoice.DARK.isDark(systemDark = false))
        assertFalse(ThemeChoice.LIGHT.isDark(systemDark = true))
    }

    @Test fun `an unknown or missing stored value is System`() {
        assertEquals(ThemeChoice.SYSTEM, ThemeChoice.of(null))
        assertEquals(ThemeChoice.SYSTEM, ThemeChoice.of("sepia"))
        assertEquals(ThemeChoice.LIGHT, ThemeChoice.of("light"))
    }

    @Test fun `the choice is kept in the preferences and read back by the next start`() {
        val prefs = MapPrefs()
        val first = AppSettings(prefs)
        assertEquals(ThemeChoice.SYSTEM, first.current.theme)
        first.update { it.copy(theme = ThemeChoice.LIGHT) }
        assertEquals(ThemeChoice.LIGHT, first.state.value.theme)
        assertEquals("light", prefs.getString(AppSettings.THEME, null))
        assertEquals(ThemeChoice.LIGHT, AppSettings(prefs).current.theme)
        // the other settings are left as they were
        assertEquals(15, AppSettings(prefs).current.pollMinutes)
    }
}

/** SharedPreferences in a map: enough for AppSettings. */
private class MapPrefs : SharedPreferences {
    val map = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> = map
    override fun getString(key: String, defValue: String?) = map[key] as String? ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String, defValue: Int) = map[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long) = map[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float) = map[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = map[key] as Boolean? ?: defValue
    override fun contains(key: String) = key in map
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        val pending = mutableMapOf<String, Any?>()
        override fun putString(key: String, value: String?): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor { pending[key] = values; return this }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending[key] = value; return this }
        override fun remove(key: String): SharedPreferences.Editor { pending[key] = null; return this }
        override fun clear(): SharedPreferences.Editor { map.clear(); return this }
        override fun commit(): Boolean { apply(); return true }
        override fun apply() { map.putAll(pending) }
    }
}
