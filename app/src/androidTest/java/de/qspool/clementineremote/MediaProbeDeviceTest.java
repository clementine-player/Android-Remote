package de.qspool.clementineremote;

import android.content.Context;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.datasource.okhttp.OkHttpDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.rule.GrantPermissionRule;

import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import de.qspool.clementineremote.tlsprobe.PskSocket;
import de.qspool.clementineremote.tlsprobe.TlsProbe;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;

import static org.junit.Assert.assertTrue;

/**
 * Media over TLS 1.3 PSK, the way the app would do it: OkHttp with a SocketFactory whose sockets
 * run Bouncy Castle's PSK handshake, for downloads and (through Media3's OkHttpDataSource) for
 * ExoPlayer. The server is Clementine's tools/tlsprobe/qt/pskproxy (port 8700) in front of
 * media/rangeserver.py (8710, plain HTTP, used here to check the bytes). Logs "MEDIAPROBE" lines.
 */
@RunWith(AndroidJUnit4.class)
public class MediaProbeDeviceTest {

    private static final String TAG = "MEDIAPROBE";
    private static final String[] FILES = {"tone.ogg", "tone.mp3", "tone.m4a"};

    @Rule
    public final GrantPermissionRule permissions = AppPermissions.localNetwork();

    private static String host() {
        return InstrumentationRegistry.getArguments().getString("tlsprobeHost", "10.0.2.2");
    }

    private static void emit(Map<String, Object> m) {
        m.put("sdk", Build.VERSION.SDK_INT);
        m.put("release", Build.VERSION.RELEASE);
        Log.i(TAG, TlsProbe.toJson(m));
    }

    private static final List<String> RANGES = Collections.synchronizedList(new ArrayList<>());

    private static OkHttpClient pskClient() {
        return new OkHttpClient.Builder()
                .socketFactory(PskSocket.factory())
                .protocols(Collections.singletonList(Protocol.HTTP_1_1))
                .addNetworkInterceptor((Interceptor) chain -> {
                    String range = chain.request().header("Range");
                    RANGES.add(range == null ? "none" : range);
                    return chain.proceed(chain.request());
                })
                .build();
    }

    private static String sha256(byte[] b) throws Exception {
        return TlsProbe.hex(MessageDigest.getInstance("SHA-256").digest(b));
    }

    @Test
    public void downloads() throws Exception {
        OkHttpClient psk = pskClient();
        OkHttpClient plain = new OkHttpClient();
        boolean allOk = true;
        for (String name : FILES) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("test", "download");
            r.put("file", name);
            try {
                byte[] expected;
                try (Response resp = plain.newCall(new Request.Builder().url("http://" + host() + ":8710/" + name).build()).execute()) {
                    expected = resp.body().bytes();
                }
                long t0 = SystemClock.elapsedRealtime();
                byte[] got;
                int status;
                try (Response resp = psk.newCall(new Request.Builder().url("http://" + host() + ":8700/" + name).build()).execute()) {
                    status = resp.code();
                    got = resp.body().bytes();
                }
                double seconds = (SystemClock.elapsedRealtime() - t0) / 1000.0;
                int half = expected.length / 2;
                byte[] tail;
                int tailStatus;
                try (Response resp = psk.newCall(new Request.Builder().url("http://" + host() + ":8700/" + name)
                        .header("Range", "bytes=" + half + "-").build()).execute()) {
                    tailStatus = resp.code();
                    tail = resp.body().bytes();
                }
                boolean whole = sha256(got).equals(sha256(expected));
                boolean resumed = tailStatus == 206 && Arrays.equals(tail, Arrays.copyOfRange(expected, half, expected.length));
                r.put("status", status);
                r.put("bytes", got.length);
                r.put("sha256_match", whole);
                r.put("seconds", seconds);
                r.put("mbit_per_s", got.length * 8 / seconds / 1e6);
                r.put("range_resume_ok", resumed);
                r.put("group", PskSocket.lastGroup);
                r.put("cipher", PskSocket.lastCipher);
                allOk &= whole && resumed;
            } catch (Throwable e) {
                r.put("error", TlsProbe.describe(e));
                allOk = false;
            }
            emit(r);
        }
        assertTrue(allOk);
    }

    @Test
    public void exoPlayerStreaming() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        boolean allOk = true;
        for (String name : FILES) {
            RANGES.clear();
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("test", "exoplayer");
            r.put("file", name);
            AtomicReference<ExoPlayer> playerRef = new AtomicReference<>();
            AtomicReference<String> error = new AtomicReference<>("");
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                ExoPlayer p = new ExoPlayer.Builder(context)
                        .setMediaSourceFactory(new DefaultMediaSourceFactory(new OkHttpDataSource.Factory(pskClient())))
                        .build();
                p.setVolume(0f);
                p.addListener(new Player.Listener() {
                    @Override
                    public void onPlayerError(PlaybackException e) {
                        error.set(e.getErrorCodeName() + ": " + TlsProbe.describe(e));
                    }
                });
                p.setMediaItem(MediaItem.fromUri("http://" + host() + ":8700/" + name));
                p.prepare();
                p.play();
                playerRef.set(p);
            });
            ExoPlayer p = playerRef.get();
            long t0 = SystemClock.elapsedRealtime();
            boolean started = waitFor(20000, () -> position(p) > 2000);
            r.put("started", started);
            r.put("start_seconds", (SystemClock.elapsedRealtime() - t0) / 1000.0);
            boolean seekOk = false;
            if (started) {
                long t1 = SystemClock.elapsedRealtime();
                InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> p.seekTo(200_000));
                seekOk = waitFor(20000, () -> position(p) > 202_000);
                r.put("seek_seconds", (SystemClock.elapsedRealtime() - t1) / 1000.0);
            }
            r.put("seek_and_play_ok", seekOk);
            r.put("error", error.get());
            r.put("ranges", String.join(" ", RANGES.subList(0, Math.min(12, RANGES.size()))));
            r.put("requests", RANGES.size());
            r.put("group", PskSocket.lastGroup);
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
                r.put("duration_ms", p.getDuration());
                p.release();
            });
            emit(r);
            allOk &= started && seekOk;
        }
        assertTrue(allOk);
    }

    private static long position(ExoPlayer p) {
        long[] pos = new long[1];
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> pos[0] = p.getCurrentPosition());
        return pos[0];
    }

    private interface Condition {
        boolean holds();
    }

    private static boolean waitFor(long timeoutMs, Condition c) {
        long end = SystemClock.elapsedRealtime() + timeoutMs;
        while (SystemClock.elapsedRealtime() < end) {
            if (c.holds()) return true;
            SystemClock.sleep(200);
        }
        return c.holds();
    }
}
