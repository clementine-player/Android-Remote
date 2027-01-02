package de.qspool.clementineremote.backend

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.ui.connect.ConnectList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class KnownHostsTest {

    private lateinit var prefs: SharedPreferences

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        prefs = context.getSharedPreferences("known_hosts_test", Context.MODE_PRIVATE)
        prefs.edit(commit = true) { clear() }
    }

    @Test
    fun addsNewestFirstAndShowsFiveMostRecentInUsedBefore() {
        var hosts = emptyList<String>()
        for (i in 1..7) {
            hosts = KnownHosts.add(hosts, "192.168.1.$i")
        }
        assertEquals(
            listOf("192.168.1.7", "192.168.1.6", "192.168.1.5", "192.168.1.4", "192.168.1.3", "192.168.1.2", "192.168.1.1"),
            hosts,
        )
        assertEquals(
            listOf("192.168.1.7", "192.168.1.6", "192.168.1.5", "192.168.1.4", "192.168.1.3"),
            ConnectList.usedBefore(hosts, typed = "", edited = false),
        )
    }

    @Test
    fun reusingAnAddressMovesItToFrontWithoutDuplicate() {
        val initial = listOf("192.168.1.3", "192.168.1.2", "192.168.1.1")
        assertEquals(
            listOf("192.168.1.1", "192.168.1.3", "192.168.1.2"),
            KnownHosts.add(initial, " 192.168.1.1 "),
        )
    }

    @Test
    fun orderIsKeptAfterSavingAndLoading() {
        val hosts = listOf("10.0.0.9", "192.168.1.20", "zem.local", "10.0.0.2")
        prefs.edit(commit = true) { KnownHosts.save(this, hosts) }

        assertEquals(hosts, KnownHosts.load(prefs))
        assertTrue(KnownHosts.contains(prefs, "zem.local"))
        assertFalse(KnownHosts.contains(prefs, "10.0.0.99"))
    }

    @Test
    fun migratesLegacyPreferencePuttingLastUsedFirstWithoutLosingAddresses() {
        val legacy = setOf("192.168.1.10", "192.168.1.20", "192.168.1.30", "10.0.0.5")
        prefs.edit(commit = true) {
            putStringSet(SharedPreferencesKeys.SP_KNOWN_IP, legacy)
            putString(SharedPreferencesKeys.SP_KEY_IP, "192.168.1.20")
        }

        // contains() works even before load() migrates.
        assertTrue(KnownHosts.contains(prefs, "10.0.0.5"))

        val loaded = KnownHosts.load(prefs)
        assertEquals("192.168.1.20", loaded.first())
        assertEquals(legacy, loaded.toSet())
        assertEquals(legacy.size, loaded.size)
        assertFalse(prefs.contains(SharedPreferencesKeys.SP_KNOWN_IP))
        assertTrue(prefs.contains(SharedPreferencesKeys.SP_KNOWN_HOSTS))

        // Subsequent loads keep the exact migrated order.
        assertEquals(loaded, KnownHosts.load(prefs))
    }

    @Test
    fun migrationKeepsAllAddressesWhenLastUsedIsNotInLegacySet() {
        val legacy = setOf("192.168.1.10", "192.168.1.30")
        prefs.edit(commit = true) {
            putStringSet(SharedPreferencesKeys.SP_KNOWN_IP, legacy)
            putString(SharedPreferencesKeys.SP_KEY_IP, "10.0.0.1")
        }

        val loaded = KnownHosts.load(prefs)
        assertEquals(legacy, loaded.toSet())
        assertEquals(2, loaded.size)
        assertFalse(prefs.contains(SharedPreferencesKeys.SP_KNOWN_IP))
    }
}
