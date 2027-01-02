package de.qspool.clementineremote.ui;

import android.Manifest;
import android.app.PendingIntent;
import android.content.Intent;
import android.content.pm.ServiceInfo;


import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ServiceController;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.List;

import de.qspool.clementineremote.App;
import de.qspool.clementineremote.testing.StrictModeRule;
import de.qspool.clementineremote.backend.Clementine;
import de.qspool.clementineremote.backend.ClementineService;
import de.qspool.clementineremote.testing.NoAnimationsRule;
import de.qspool.clementineremote.utils.Utilities;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.robolectric.Shadows.shadowOf;

/**
 * Behaviour required by the Android versions the app targets: edge-to-edge layout, runtime
 * permissions, the foreground service and immutable PendingIntents.
 */
@RunWith(RobolectricTestRunner.class)
public class PlatformComplianceTest {

    @Rule
    public final NoAnimationsRule mNoAnimations = new NoAnimationsRule();

    @Rule
    public final StrictModeRule mStrictMode = new StrictModeRule();

    @Before
    public void setUp() {
        App.Clementine = new Clementine();
        App.ClementineConnection = null;
    }

    private static List<String> missingPermissions() {
        ConnectActivity activity = Robolectric.buildActivity(ConnectActivity.class).create().get();
        return Arrays.asList(activity.missingPermissions());
    }

    @Test
    public void asksForNotificationsButNotStorageOnCurrentAndroid() {
        List<String> missing = missingPermissions();
        assertTrue(missing.contains(Manifest.permission.POST_NOTIFICATIONS));
        assertTrue(missing.contains(Manifest.permission.READ_PHONE_STATE));
        assertFalse(missing.contains(Manifest.permission.WRITE_EXTERNAL_STORAGE));
    }

    @Test
    @Config(sdk = 28)
    public void asksForStorageButNotNotificationsOnAndroid9() {
        List<String> missing = missingPermissions();
        assertTrue(missing.contains(Manifest.permission.WRITE_EXTERNAL_STORAGE));
        assertFalse(missing.contains(Manifest.permission.POST_NOTIFICATIONS));
    }

    @Test
    public void connectRequestPutsTheServiceInTheForeground() {
        Intent connect = new Intent().putExtra(ClementineService.EXTRA_STRING_IP, "192.0.2.1");
        ServiceController<ClementineService> controller =
                Robolectric.buildService(ClementineService.class, connect).create()
                        .startCommand(0, 1);

        assertNotNull(shadowOf(controller.get()).getLastForegroundNotification());
        assertFalse(shadowOf(controller.get()).isForegroundStopped());

        controller.destroy();
        assertTrue(shadowOf(controller.get()).isForegroundStopped());
    }

    @Test
    public void playingOnThisPhoneAddsMediaPlaybackToTheForegroundService() {
        Intent connect = new Intent().putExtra(ClementineService.EXTRA_STRING_IP, "192.0.2.1");
        ServiceController<ClementineService> controller =
                Robolectric.buildService(ClementineService.class, connect).create()
                        .startCommand(0, 1);
        ClementineService service = controller.get();
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                service.getForegroundServiceType());

        service.setPlayingHere(true);
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                service.getForegroundServiceType());
        assertFalse(shadowOf(service).isForegroundStopped());

        service.setPlayingHere(false);
        assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                service.getForegroundServiceType());
        controller.destroy();
    }

    @Test
    public void pendingIntentsAreImmutable() {
        PendingIntent intent = Utilities.getClementineRemotePendingIntent(
                org.robolectric.RuntimeEnvironment.getApplication());
        assertTrue(shadowOf(intent).isImmutable());
    }
}
