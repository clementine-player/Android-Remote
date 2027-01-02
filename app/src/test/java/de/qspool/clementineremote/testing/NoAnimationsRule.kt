package de.qspool.clementineremote.testing

import android.provider.Settings
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment

/**
 * Turns animations off, as in Android's developer options. Robolectric waits for a new activity
 * to stop drawing, which the connect screen's progress indicator never does: the test then hangs
 * until it runs out of memory.
 */
class NoAnimationsRule : ExternalResource() {

    override fun before() {
        val resolver = RuntimeEnvironment.getApplication().contentResolver
        Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    }
}
