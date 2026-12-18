package de.qspool.clementineremote;

import android.net.ssl.SSLSockets;
import android.os.Build;
import android.util.Log;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.rule.GrantPermissionRule;

import org.conscrypt.Conscrypt;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.net.Socket;
import java.security.Provider;
import java.security.Security;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;

import de.qspool.clementineremote.tlsprobe.TlsProbe;

/**
 * TLS capability probe, not a test of the app: connects to the Clementine repository's
 * tools/tlsprobe/refserver.sh on the emulator's host and logs one "TLSPROBE" line per case,
 * for the platform's TLS, a bundled Conscrypt and Bouncy Castle's TLS API. Refusals are results,
 * so it never fails on them.
 */
@RunWith(AndroidJUnit4.class)
public class TlsProbeDeviceTest {

    private static final String TAG = "TLSPROBE";

    @Rule
    public final GrantPermissionRule permissions = AppPermissions.localNetwork();

    /**
     * Gives the PSK to the platform's TLS and to Conscrypt. Android's PskKeyManager is gone from
     * the SDK (37), but Conscrypt takes any KeyManager with these methods (DuckTypedPSKKeyManager).
     */
    public static final class Psk implements KeyManager {
        public String chooseServerKeyIdentityHint(Socket socket) {
            return null;
        }

        public String chooseServerKeyIdentityHint(SSLEngine engine) {
            return null;
        }

        public String chooseClientKeyIdentity(String identityHint, Socket socket) {
            return TlsProbe.PSK_IDENTITY;
        }

        public String chooseClientKeyIdentity(String identityHint, SSLEngine engine) {
            return TlsProbe.PSK_IDENTITY;
        }

        public SecretKey getKey(String identityHint, String identity, Socket socket) {
            return new SecretKeySpec(TlsProbe.PSK, "RAW");
        }

        public SecretKey getKey(String identityHint, String identity, SSLEngine engine) {
            return new SecretKeySpec(TlsProbe.PSK, "RAW");
        }
    }

    private static void emit(Map<String, Object> m) {
        m.put("sdk", Build.VERSION.SDK_INT);
        m.put("release", Build.VERSION.RELEASE);
        Log.i(TAG, TlsProbe.toJson(m));
    }

    private static TlsProbe.ContextFactory contexts(final Provider provider) {
        return km -> {
            SSLContext c = provider == null ? SSLContext.getInstance("TLS") : SSLContext.getInstance("TLS", provider);
            c.init(km == null ? null : new KeyManager[]{km}, new TrustManager[]{TlsProbe.TRUST_ALL}, null);
            return c;
        };
    }

    @Test
    public void probe() throws Exception {
        String host = InstrumentationRegistry.getArguments().getString("tlsprobeHost", "10.0.2.2");
        TlsProbe.Exporter platformExporter = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                ? (socket, label, length) -> SSLSockets.exportKeyingMaterial(socket, label, null, length)
                : null;
        TlsProbe.GroupSetter platformGroups = TlsProbe.sslParametersGroupSetter();
        Provider conscrypt = Conscrypt.newProvider();
        TlsProbe.Exporter conscryptExporter = (socket, label, length) ->
                Conscrypt.exportKeyingMaterial(socket, label, null, length);
        TlsProbe.GroupSetter conscryptGroups = (socket, groups) -> Conscrypt.setNamedGroups(socket, groups);

        Map<String, Object> env = new LinkedHashMap<>();
        env.put("event", "environment");
        StringBuilder providers = new StringBuilder();
        for (Provider p : Security.getProviders()) providers.append(p.getName()).append(' ').append(p.getVersion()).append(';');
        env.put("providers", providers.toString());
        SSLContext platform = SSLContext.getInstance("TLS");
        env.put("platform_tls_provider", platform.getProvider().getName());
        platform.init(null, null, null);
        env.put("platform_default_protocols", String.join(",", platform.getDefaultSSLParameters().getProtocols()));
        env.put("platform_supported_protocols", String.join(",", platform.getSupportedSSLParameters().getProtocols()));
        env.put("platform_default_suites", String.join(",", platform.getDefaultSSLParameters().getCipherSuites()));
        env.put("sslparameters_setNamedGroups", platformGroups != null);
        env.put("conscrypt_version", String.valueOf(Conscrypt.version().major()) + "." + Conscrypt.version().minor() + "." + Conscrypt.version().patch());
        emit(env);

        Psk psk = new Psk();
        for (TlsProbe.Case c : TlsProbe.cases()) {
            emit(TlsProbe.runJsse("platform", contexts(null), psk, c, host, platformExporter, platformGroups, false));
            if (c.group != null && platformGroups != null) {
                emit(TlsProbe.runJsse("platform", contexts(null), psk, c, host, platformExporter, platformGroups, true));
            }
            emit(TlsProbe.runJsse("conscrypt-bundled", contexts(conscrypt), psk, c, host, conscryptExporter, conscryptGroups, false));
            if (c.group != null) {
                emit(TlsProbe.runJsse("conscrypt-bundled", contexts(conscrypt), psk, c, host, conscryptExporter, conscryptGroups, true));
            }
            emit(TlsProbe.runBc(c, host, false));
            if (c.group != null) emit(TlsProbe.runBc(c, host, true));
        }
    }
}
