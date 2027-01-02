package de.qspool.clementineremote.backend

import android.content.SharedPreferences
import androidx.core.content.edit
import de.qspool.clementineremote.SharedPreferencesKeys
import org.json.JSONArray
import org.json.JSONException

/**
 * Previously connected Clementine addresses, stored most recently used first as a JSON array
 * under [SharedPreferencesKeys.SP_KNOWN_HOSTS]. Migrates existing entries from the legacy
 * unordered [SharedPreferencesKeys.SP_KNOWN_IP] string set on first load.
 */
object KnownHosts {

    /**
     * Reads saved addresses in most-recent-first order without modifying preferences.
     * Falls back to [SharedPreferencesKeys.SP_KNOWN_IP] if [SharedPreferencesKeys.SP_KNOWN_HOSTS]
     * has not been written yet, placing [SharedPreferencesKeys.SP_KEY_IP] first when present.
     */
    @JvmStatic
    fun read(prefs: SharedPreferences): List<String> {
        val raw = prefs.getString(SharedPreferencesKeys.SP_KNOWN_HOSTS, null)
        if (raw != null) {
            return decode(raw)
        }
        return migrateFromLegacy(prefs)
    }

    /**
     * Loads saved addresses in most-recent-first order, migrating from
     * [SharedPreferencesKeys.SP_KNOWN_IP] to [SharedPreferencesKeys.SP_KNOWN_HOSTS] the first time.
     */
    @JvmStatic
    fun load(prefs: SharedPreferences): List<String> {
        if (prefs.contains(SharedPreferencesKeys.SP_KNOWN_HOSTS)) {
            return decode(prefs.getString(SharedPreferencesKeys.SP_KNOWN_HOSTS, null).orEmpty())
        }
        val migrated = migrateFromLegacy(prefs)
        if (prefs.contains(SharedPreferencesKeys.SP_KNOWN_IP)) {
            prefs.edit { save(this, migrated) }
        }
        return migrated
    }

    /**
     * Returns [hosts] with [host] moved to (or inserted at) the front, without duplicates.
     * Blank hosts leave the list unchanged.
     */
    @JvmStatic
    fun add(hosts: List<String>, host: String): List<String> {
        val trimmed = host.trim()
        if (trimmed.isEmpty()) {
            return hosts
        }
        return buildList(hosts.size + 1) {
            add(trimmed)
            for (existing in hosts) {
                val clean = existing.trim()
                if (clean.isNotEmpty() && clean != trimmed && clean !in this) {
                    add(clean)
                }
            }
        }
    }

    /** Persists [hosts] in order and removes the legacy [SharedPreferencesKeys.SP_KNOWN_IP] key. */
    @JvmStatic
    fun save(editor: SharedPreferences.Editor, hosts: List<String>) {
        val array = JSONArray()
        for (host in hosts) {
            val clean = host.trim()
            if (clean.isNotEmpty()) {
                array.put(clean)
            }
        }
        editor.putString(SharedPreferencesKeys.SP_KNOWN_HOSTS, array.toString())
        editor.remove(SharedPreferencesKeys.SP_KNOWN_IP)
    }

    /** Whether [host] is among the previously connected addresses (before or after migration). */
    @JvmStatic
    fun contains(prefs: SharedPreferences, host: String): Boolean = host.trim() in read(prefs)

    private fun migrateFromLegacy(prefs: SharedPreferences): List<String> {
        val legacy = prefs.getStringSet(SharedPreferencesKeys.SP_KNOWN_IP, null)
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.distinct()
            .orEmpty()
        if (legacy.isEmpty()) {
            return emptyList()
        }
        val lastIp = prefs.getString(SharedPreferencesKeys.SP_KEY_IP, null)?.trim().orEmpty()
        return buildList(legacy.size) {
            if (lastIp.isNotEmpty() && lastIp in legacy) {
                add(lastIp)
            }
            for (address in legacy) {
                if (address !in this) {
                    add(address)
                }
            }
        }
    }

    private fun decode(raw: String): List<String> {
        if (raw.isBlank()) {
            return emptyList()
        }
        return try {
            val array = JSONArray(raw)
            buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val value = array.optString(i).trim()
                    if (value.isNotEmpty() && value !in this) {
                        add(value)
                    }
                }
            }
        } catch (_: JSONException) {
            emptyList()
        }
    }
}
