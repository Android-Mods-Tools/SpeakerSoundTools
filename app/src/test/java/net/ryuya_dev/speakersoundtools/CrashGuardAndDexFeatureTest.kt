package net.ryuya_dev.speakersoundtools

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrashGuardAndDexFeatureTest {
    private class MemoryPrefs : SharedPreferences {
        val data = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = data
        override fun getString(key: String?, defValue: String?): String? = data[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = data[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = data[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = data[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = data[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = data.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = LinkedHashMap<String, Any?>()
            override fun putString(key: String?, value: String?) = apply { pending[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun putInt(key: String?, value: Int) = apply { pending[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { pending[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { pending[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { pending[key!!] = value }
            override fun remove(key: String?) = apply { pending[key!!] = null }
            override fun clear() = apply { data.clear() }
            override fun commit(): Boolean { apply(); return true }
            override fun apply() {
                for ((k, v) in pending) if (v == null) data.remove(k) else data[k] = v
            }
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    @Test
    fun crashGuardBlocksAfterThreeIncompleteStartsAndResetsOnNewVersion() {
        val prefs = MemoryPrefs()
        val v1 = CrashGuard(prefs, moduleVersion = 10)
        assertTrue(v1.enter())
        assertTrue(v1.enter())
        assertTrue(v1.enter())
        assertFalse(v1.enter())

        val v2 = CrashGuard(prefs, moduleVersion = 11)
        assertTrue(v2.enter())
        v2.markHealthy()
        assertTrue(v2.enter())
    }

    @Test
    fun crashGuardReportsBlockedAndResetsFromGui() {
        val prefs = MemoryPrefs()
        val guard = CrashGuard(prefs, moduleVersion = 11)
        assertFalse(guard.isBlocked())
        repeat(3) { assertTrue(guard.enter()) }
        assertFalse(guard.enter())
        assertTrue(guard.isBlocked())

        assertTrue(guard.reset())
        assertFalse(guard.isBlocked())
        assertTrue(guard.enter())
    }

    @Test
    fun dexFeatureMapRoundTripsCleanly() {
        val original = mapOf("providerClass" to "a.b.C", "providerMethod" to "m")
        val encoded = DexFeatureCache.encodeMap(original)
        assertEquals(original, DexFeatureCache.decodeMap(encoded))
    }
}
