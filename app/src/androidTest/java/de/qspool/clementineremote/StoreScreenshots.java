package de.qspool.clementineremote;

import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.filters.SdkSuppress;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.rule.GrantPermissionRule;
import androidx.test.uiautomator.By;
import androidx.test.uiautomator.BySelector;
import androidx.test.uiautomator.Direction;
import androidx.test.uiautomator.UiDevice;
import androidx.test.uiautomator.UiObject2;
import androidx.test.uiautomator.Until;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestWatcher;
import org.junit.runner.Description;
import org.junit.runner.RunWith;

import java.io.File;
import java.io.IOException;

import de.qspool.clementineremote.ui.ConnectActivity;
import de.qspool.clementineremote.ui.hints.Hints;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeNotNull;

/**
 * Takes the Google Play screenshots: the app connected to a real Clementine playing the
 * showcase library (clementine-it, built with LIBRARY=showcase). Runs only when given the
 * Clementine host, as .github/workflows/store-screenshots.yml does:
 *
 *   ./gradlew connectedFdroidDebugAndroidTest \
 *     -Pandroid.testInstrumentationRunnerArguments.class=de.qspool.clementineremote.StoreScreenshots \
 *     -Pandroid.testInstrumentationRunnerArguments.clementineHost=10.0.2.2
 *
 * The screenshots are saved on the device, in the app's external files directory under
 * screenshots/, numbered in the order the store shows them.
 */
@RunWith(AndroidJUnit4.class)
@SdkSuppress(minSdkVersion = 33)
@NeedsClementine
public class StoreScreenshots {

    private static final long TIMEOUT = 30_000;

    /** Long enough for a screen or sheet to animate in. */
    private static final long SETTLE_MILLIS = 1500;

    /** Syncing and indexing the library takes a while on an emulator. */
    private static final long LIBRARY_TIMEOUT = 120_000;

    /** Clementine's service for the radio streams saved in it. */
    private static final String RADIO_STREAMS = "Your radio streams";

    @Rule
    public final GrantPermissionRule mPermissions = AppPermissions.granted();

    /** On failure, keeps what the screen showed, to see why. */
    @Rule
    public final TestWatcher mOnFailure = new TestWatcher() {
        @Override
        protected void failed(Throwable e, Description description) {
            if (mDevice == null) {
                return;
            }
            mDevice.takeScreenshot(new File(mDir, "failure.png"));
            try {
                mDevice.dumpWindowHierarchy(new File(mDir, "failure.xml"));
            } catch (IOException ignored) {
            }
        }
    };

    private Context mContext;

    private UiDevice mDevice;

    private String mPackage;

    private File mDir;

    @Before
    public void setUp() {
        String host = InstrumentationRegistry.getArguments().getString("clementineHost");
        assumeNotNull(host);

        mContext = InstrumentationRegistry.getInstrumentation().getTargetContext();
        mDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation());
        mPackage = mContext.getPackageName();
        mDir = new File(mContext.getExternalFilesDir(null), "screenshots");
        mDir.mkdirs();
        // Screenshots from before; not what MediaSessionDeviceTest kept of a failure.
        File[] old = mDir.listFiles();
        if (old != null) {
            for (File file : old) {
                if (!file.getName().startsWith("media-")) {
                    file.delete();
                }
            }
        }

        // A clean status bar: System UI demo mode, set up here rather than in the workflow so
        // System UI is sure to be running.
        for (String command : new String[]{
                "settings put global sysui_demo_allowed 1",
                "am broadcast -a com.android.systemui.demo -e command enter",
                "am broadcast -a com.android.systemui.demo -e command clock -e hhmm 1000",
                "am broadcast -a com.android.systemui.demo -e command battery -e level 100 -e plugged false",
                "am broadcast -a com.android.systemui.demo -e command network -e wifi show -e level 4 -e fully true",
                "am broadcast -a com.android.systemui.demo -e command network -e mobile hide",
                "am broadcast -a com.android.systemui.demo -e command notifications -e visible false",
        }) {
            shell(command);
        }

        // Stay on the connect screen, and fill in Clementine's address.
        App.getPreferences().edit()
                .putBoolean(SharedPreferencesKeys.SP_KEY_AC, false)
                .putString(SharedPreferencesKeys.SP_KEY_IP, host)
                .putString(SharedPreferencesKeys.SP_KEY_PORT, "5500")
                .commit();
        // No first-use hints over the screens.
        Hints.seenAll();
    }

    /** Back to the light theme, which the tests after this one expect. */
    @After
    public void tearDown() {
        if (mDevice != null) {
            shell("cmd uimode night no");
        }
    }

    private void shell(String command) {
        try {
            mDevice.executeShellCommand(command);
        } catch (IOException e) {
            throw new AssertionError(command, e);
        }
    }

    private UiObject2 waitFor(BySelector selector, long timeout) {
        UiObject2 object = mDevice.wait(Until.findObject(selector), timeout);
        assertNotNull("Not shown: " + selector, object);
        return object;
    }

    private UiObject2 waitFor(BySelector selector) {
        return waitFor(selector, TIMEOUT);
    }

    /**
     * Waits out a "System UI isn't responding" dialog, which the foldable emulator has shown on CI
     * over the app it's meant to photograph, so the app can't be tapped.
     */
    private void dismissNotResponding() {
        UiObject2 wait = mDevice.wait(Until.findObject(By.res("android", "aerr_wait")), 3000);
        if (wait != null) {
            wait.click();
            mDevice.waitForIdle();
        }
    }

    /**
     * Scrolls the list tagged [list] down until [selector] shows, and returns that. Whether a
     * Compose list can scroll further isn't reported reliably, so it just scrolls until then.
     */
    private UiObject2 scrollTo(String list, BySelector selector) {
        for (int i = 0; i < 15 && !mDevice.hasObject(selector); i++) {
            waitFor(tag(list)).scroll(Direction.DOWN, 0.5f);
        }
        return waitFor(selector);
    }

    /** Scrolls the list tagged [list] back to its top. */
    private void scrollToTop(String list) {
        for (int i = 0; i < 3; i++) {
            waitFor(tag(list)).fling(Direction.UP);
        }
    }

    /** A Compose element, by its test tag: its resource name, without the package. */
    private static BySelector tag(String name) {
        return By.res(name);
    }

    private void screenshot(String name) {
        // Let animations and images settle.
        mDevice.waitForIdle();
        mDevice.waitForWindowUpdate(mPackage, 1000);
        assertTrue(name, mDevice.takeScreenshot(new File(mDir, name + ".png")));
    }

    /** Shows a screen with the navigation bar, and waits for it to settle. */
    private void navigateTo(String destination) {
        waitFor(tag(destination)).click();
        SystemClock.sleep(SETTLE_MILLIS);
        mDevice.waitForIdle();
    }

    /** Opens the player full screen from the mini player. */
    private void openPlayer() {
        waitFor(tag("miniPlayer")).click();
        waitFor(tag("btnCollapse"));
        SystemClock.sleep(SETTLE_MILLIS);
    }

    /** Closes the player, back to the screen below. */
    private void closePlayer() {
        waitFor(tag("btnCollapse")).click();
        SystemClock.sleep(SETTLE_MILLIS);
        mDevice.waitForIdle();
    }

    /**
     * Plays a track by tapping it in the queue, and opens the player. Clementine sometimes
     * starts another track instead, so this checks and tries again.
     */
    private void play(String title) {
        for (int attempt = 1; ; attempt++) {
            if (attempt > 1) {
                closePlayer();
            }
            // In the queue, not the mini player, which may show the same title.
            BySelector song = By.text(title).hasAncestor(tag("queueSongs"));
            waitFor(song);
            mDevice.waitForIdle();
            mDevice.findObject(song).click();
            openPlayer();
            if (mDevice.wait(Until.hasObject(tag("tvTitle").text(title)), 10_000)) {
                return;
            }
            assertTrue("Could not play " + title, attempt < 3);
        }
    }

    /**
     * Searches Clementine. Enter only submits once the keyboard is attached to the field, which
     * can take a moment, so press it until the search starts.
     */
    private void search(String text) {
        UiObject2 query = waitFor(tag("searchField"));
        query.click();
        query.setText(text);
        for (int attempt = 1; ; attempt++) {
            mDevice.waitForIdle();
            mDevice.pressEnter();
            if (mDevice.wait(Until.hasObject(tag("searchProgress")), 5000)
                    || mDevice.hasObject(tag("searchSections"))) {
                return;
            }
            assertTrue("Could not submit the search", attempt < 3);
            waitFor(tag("searchField")).click();
        }
    }

    /**
     * Opens "Enter the address" and taps Connect once the sheet and soft keyboard have settled,
     * retrying if the button moved while animating into place.
     */
    private void connectFromAddressSheet() {
        waitFor(tag("btnEnterAddress")).click();
        waitFor(tag("btnConnect"));
        for (int attempt = 1; ; attempt++) {
            mDevice.waitForIdle();
            UiObject2 connect = mDevice.findObject(tag("btnConnect"));
            if (connect != null) {
                connect.click();
            }
            if (mDevice.wait(Until.gone(tag("enterAddressSheet")), 3000)) {
                return;
            }
            assertTrue("Could not tap Connect in the address sheet", attempt < 3);
        }
    }

    /**
     * The player on a foldable emulator, light and dark, in the posture scripts/fold_screenshots.sh
     * has put it in, given as the {@code posture} instrumentation argument (outer, inner or
     * half_open); for pull requests, not the store listing. Skipped without it.
     */
    @Test
    public void takeFoldScreenshots() {
        String posture = InstrumentationRegistry.getArguments().getString("posture");
        assumeNotNull(posture);

        mContext.startActivity(new Intent(mContext, ConnectActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        dismissNotResponding();
        connectFromAddressSheet();
        waitFor(tag("navQueue"));
        play("Clair de lune");
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("fold_" + posture + "_player");
        closePlayer();

        shell("cmd uimode night yes");
        SystemClock.sleep(SETTLE_MILLIS);
        openPlayer();
        screenshot("dark_fold_" + posture + "_player");
    }

    @Test
    public void takeScreenshots() {
        mContext.startActivity(new Intent(mContext, ConnectActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        waitFor(tag("btnEnterAddress"));
        screenshot("6_connect");

        connectFromAddressSheet();
        // Connected: the queue shows.
        waitFor(tag("navQueue"));

        waitFor(By.text("Clair de lune").hasAncestor(tag("queueSongs")));
        screenshot("3_playlist");
        play("Clair de lune");
        // Let playback move along the seek bar.
        SystemClock.sleep(8000);
        screenshot("1_player");
        closePlayer();

        // The connection sheet, from the chip at the top.
        waitFor(tag("connectionChip")).click();
        waitFor(tag("btnSwitch"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("5_connection");
        // The settings, from the sheet; for pull requests, not the store listing.
        mDevice.findObject(tag("btnSettings")).click();
        waitFor(tag("settingsList"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("settings");
        mDevice.pressBack();
        waitFor(tag("navQueue"));

        navigateTo("navLibrary");
        // The library syncs from Clementine by itself once connected.
        waitFor(By.text("Frédéric Chopin"), LIBRARY_TIMEOUT);
        screenshot("2_library");
        mDevice.findObject(By.text("Frédéric Chopin")).click();
        // His songs, under their albums.
        waitFor(By.text("Nocturnes, Op. 9"));
        waitFor(By.textStartsWith("Nocturne in"));
        screenshot("2_library_album");

        // Clementine's internet services, at the top level, then the radio streams saved in it
        // (clementine-it/entrypoint.sh).
        navigateTo("navInternet");
        waitFor(tag("internetNode"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("10_internet");
        // The last of the services.
        scrollTo("internetNodes", By.text(RADIO_STREAMS)).click();
        waitFor(By.text("Groove Salad"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("11_internet_radio");
        // Back up to the services, where the dark screenshots start.
        mDevice.pressBack();
        waitFor(tag("internetNode"));

        navigateTo("navSearch");
        search("Gymnopédie");
        // Songs matched by title are listed straight away.
        BySelector tracks = By.textStartsWith("Gymnopédie No.");
        waitFor(tracks);
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("4_search");

        // The same screens in the dark theme: the store listing takes the numbered ones, and the
        // light theme's player after them (scripts/store_screenshots.py). The activity is recreated
        // in the dark, keeping where it was.
        shell("cmd uimode night yes");
        SystemClock.sleep(SETTLE_MILLIS);
        waitFor(tracks);
        screenshot("dark_4_search");

        navigateTo("navLibrary");
        waitFor(By.textStartsWith("Nocturne in"));
        screenshot("dark_2_library_album");
        // Up from Chopin's songs to the artists.
        mDevice.pressBack();
        waitFor(By.text("Frédéric Chopin"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("dark_2_library");

        navigateTo("navInternet");
        waitFor(tag("internetNode"));
        scrollToTop("internetNodes");
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("dark_10_internet");
        scrollTo("internetNodes", By.text(RADIO_STREAMS)).click();
        waitFor(By.text("Groove Salad"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("dark_11_internet_radio");
        mDevice.pressBack();
        waitFor(tag("internetNode"));

        navigateTo("navQueue");
        waitFor(By.text("Clair de lune").hasAncestor(tag("queueSongs")));
        screenshot("dark_3_playlist");
        openPlayer();
        screenshot("dark_1_player");
        closePlayer();

        waitFor(tag("connectionChip")).click();
        waitFor(tag("btnSettings")).click();
        waitFor(tag("settingsList"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("dark_settings");
        mDevice.pressBack();

        waitFor(tag("connectionChip")).click();
        waitFor(tag("btnSwitch"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("dark_5_connection");
        // Switching Clementine disconnects, back to the connect screen.
        mDevice.findObject(tag("btnSwitch")).click();
        waitFor(tag("btnEnterAddress"));
        SystemClock.sleep(SETTLE_MILLIS);
        screenshot("dark_6_connect");
    }
}
