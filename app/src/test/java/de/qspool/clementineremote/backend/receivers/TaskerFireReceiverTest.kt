package de.qspool.clementineremote.backend.receivers

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import de.qspool.clementineremote.App
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.ClementineService
import de.qspool.clementineremote.backend.KnownHosts
import de.qspool.clementineremote.ui.TaskerSettings
import de.qspool.clementineremote.utils.bundle.LocalePluginIntent
import de.qspool.clementineremote.utils.bundle.PluginBundleManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/** Any app can send Tasker's broadcast, so it only connects where the user chose to. */
@RunWith(RobolectricTestRunner::class)
class TaskerFireReceiverTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()

    @Before
    fun setUp() {
        App.getPreferences().edit()
            .putString(SharedPreferencesKeys.SP_KEY_IP, "192.168.1.20")
            .putStringSet(SharedPreferencesKeys.SP_KNOWN_IP, setOf("192.168.1.21"))
            .commit()
    }

    private fun saved(host: String) =
        PluginBundleManager.generateBundle(context, TaskerSettings.ACTION_CONNECT, host, 5500, 0)

    /** As saved before actions were signed, and as another app could make. */
    private fun unsigned(host: String) =
        saved(host).apply { remove(PluginBundleManager.BUNDLE_EXTRA_STRING_SIGNATURE) }

    /** The host connected to, if any. */
    private fun fire(bundle: Bundle): String? {
        TaskerFireReceiver().onReceive(
            context,
            Intent(LocalePluginIntent.ACTION_FIRE_SETTING).putExtra(LocalePluginIntent.EXTRA_BUNDLE, bundle),
        )
        return shadowOf(context).nextStartedService?.getStringExtra(ClementineService.EXTRA_STRING_IP)
    }

    @Test
    fun connectsWhereTheUserChose() {
        assertEquals("10.0.0.5", fire(saved("10.0.0.5")))
    }

    @Test
    fun doesNotConnectWhereAnotherAppChooses() {
        assertNull(fire(unsigned("10.0.0.5")))
        // A signature only goes with what it was made for.
        val changed = saved("10.0.0.5").apply {
            putString(PluginBundleManager.BUNDLE_EXTRA_STRING_IP, "10.0.0.6")
        }
        assertNull(fire(changed))
    }

    @Test
    fun olderActionsStillConnectToAKnownClementine() {
        assertEquals("192.168.1.20", fire(unsigned("192.168.1.20")))
        assertEquals("192.168.1.21", fire(unsigned("192.168.1.21")))

        // Also recognises addresses stored in the ordered SP_KNOWN_HOSTS format.
        App.getPreferences().edit().apply {
            KnownHosts.save(this, listOf("192.168.1.22", "192.168.1.21"))
        }.commit()
        assertEquals("192.168.1.22", fire(unsigned("192.168.1.22")))
    }
}
