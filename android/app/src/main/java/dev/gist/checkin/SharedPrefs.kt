package dev.gist.checkin

import android.content.SharedPreferences

/**
 * A profile's settings ([Prefs], in the core) as Android's SharedPreferences, for the code that
 * was written against it. Values are typed and written straight through: commit() and apply()
 * both write now.
 */
class SharedPrefs(private val prefs: Prefs) : SharedPreferences {
    override fun getAll(): MutableMap<String, *> = HashMap(prefs.getAll())
    override fun getString(key: String, defValue: String?): String? = prefs.getString(key, defValue)
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        prefs.getStringSet(key, null)?.toMutableSet() ?: defValues
    override fun getInt(key: String, defValue: Int): Int = prefs.getInt(key, defValue)
    override fun getLong(key: String, defValue: Long): Long = prefs.getLong(key, defValue)
    override fun getFloat(key: String, defValue: Float): Float = prefs.getFloat(key, defValue)
    override fun getBoolean(key: String, defValue: Boolean): Boolean = prefs.getBoolean(key, defValue)
    override fun contains(key: String): Boolean = prefs.contains(key)
    override fun edit(): SharedPreferences.Editor = Editor(prefs.edit())

    // Nothing in Gist listens for changes.
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {}

    private class Editor(private val e: Prefs.Editor) : SharedPreferences.Editor {
        override fun putString(key: String, value: String?) = apply { e.putString(key, value) }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { e.putStringSet(key, values) }
        override fun putInt(key: String, value: Int) = apply { e.putInt(key, value) }
        override fun putLong(key: String, value: Long) = apply { e.putLong(key, value) }
        override fun putFloat(key: String, value: Float) = apply { e.putFloat(key, value) }
        override fun putBoolean(key: String, value: Boolean) = apply { e.putBoolean(key, value) }
        override fun remove(key: String) = apply { e.remove(key) }
        override fun clear() = apply { e.clear() }
        override fun commit(): Boolean = e.commit()
        override fun apply() {
            e.commit()
        }
    }
}
