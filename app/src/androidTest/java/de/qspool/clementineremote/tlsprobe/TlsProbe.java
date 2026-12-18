package de.qspool.clementineremote.tlsprobe;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Vector;

import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

import org.bouncycastle.tls.BasicTlsPSKExternal;
import org.bouncycastle.tls.BasicTlsPSKIdentity;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.PRFAlgorithm;
import org.bouncycastle.tls.PSKTlsClient;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.ServerOnlyTlsAuthentication;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClient;
import org.bouncycastle.tls.TlsClientContext;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsContext;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.crypto.TlsCrypto;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

/**
 * TLS capability probe against tools/tlsprobe/refserver.sh (in the Clementine repository): one
 * case per port. Plain Java, so it runs on a JVM as well as in an Android device test.
 */
public final class TlsProbe {

    public static final byte[] PSK = new byte[32];
    public static final String PSK_IDENTITY = "clementine";
    public static final String EXPORTER_LABEL = "EXPORTER-clementine-probe";

    static {
        for (int i = 0; i < PSK.length; i++) PSK[i] = (byte) i;
    }

    public enum PskMode { NONE, TLS13, TLS12 }

    public static final class Case {
        public final int port;
        public final String name;
        public final boolean tls13Only;
        public final PskMode psk;
        public final boolean www;
        /** The group this port takes (IANA name and code), or null. */
        public final String group;
        public final int groupCode;

        Case(int port, String name, boolean tls13Only, PskMode psk, boolean www, String group, int groupCode) {
            this.port = port;
            this.name = name;
            this.tls13Only = tls13Only;
            this.psk = psk;
            this.www = www;
            this.group = group;
            this.groupCode = groupCode;
        }
    }

    public static List<Case> cases() {
        List<Case> c = new ArrayList<>();
        c.add(new Case(4400, "baseline", false, PskMode.NONE, true, null, 0));
        String[] groups = {"X25519MLKEM768", "SecP256r1MLKEM768", "SecP384r1MLKEM1024", "MLKEM512",
                "MLKEM768", "MLKEM1024", "X25519", "secp256r1"};
        int[] codes = {0x11EC, 0x11EB, 0x11ED, 0x0200, 0x0201, 0x0202, 29, 23};
        for (int i = 0; i < groups.length; i++) {
            c.add(new Case(4401 + i, "group-" + groups[i], true, PskMode.NONE, true, groups[i], codes[i]));
        }
        String[] certs = {"ecdsa", "rsa", "ed25519", "mldsa44", "mldsa65", "mldsa87"};
        for (int i = 0; i < certs.length; i++) {
            c.add(new Case(4411 + i, "cert-" + certs[i], true, PskMode.NONE, true, null, 0));
        }
        c.add(new Case(4421, "psk13", true, PskMode.TLS13, true, null, 0));
        c.add(new Case(4422, "psk12", false, PskMode.TLS12, true, null, 0));
        c.add(new Case(4423, "psk13-mlkem1024", true, PskMode.TLS13, true, "MLKEM1024", 0x0202));
        c.add(new Case(4430, "exporter", true, PskMode.NONE, false, null, 0));
        return c;
    }

    /** Gets the exporter's value for a JSSE socket, or throws if the stack has no exporter. */
    public interface Exporter {
        byte[] export(SSLSocket socket, String label, int length) throws Exception;
    }

    /** Restricts a JSSE socket to the given groups, or throws if the stack can't. */
    public interface GroupSetter {
        void setGroups(SSLSocket socket, String[] groups) throws Exception;
    }

    /** Java 20's SSLParameters.setNamedGroups, if this runtime has it. */
    public static GroupSetter sslParametersGroupSetter() {
        try {
            final Method set = SSLParameters.class.getMethod("setNamedGroups", String[].class);
            return (socket, groups) -> {
                SSLParameters p = socket.getSSLParameters();
                set.invoke(p, (Object) groups);
                socket.setSSLParameters(p);
            };
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    public static final X509TrustManager TRUST_ALL = new X509TrustManager() {
        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    };

    /** Creates a JSSE context; keyManager is a PSK key manager for the PSK cases, or null. */
    public interface ContextFactory {
        SSLContext create(KeyManager keyManager) throws Exception;
    }

    /**
     * Runs a case over JSSE. forcedGroup restricts the client to the case's group (through
     * groupSetter) rather than its defaults.
     */
    public static Map<String, Object> runJsse(String api, ContextFactory contexts, KeyManager pskKeyManager,
                                              Case c, String host, Exporter exporter,
                                              GroupSetter groupSetter, boolean forcedGroup) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("api", api);
        r.put("case", c.name + (forcedGroup ? "-forced" : ""));
        r.put("port", c.port);
        SSLSocket s = null;
        try {
            SSLContext ctx = contexts.create(c.psk != PskMode.NONE ? pskKeyManager : null);
            Socket plain = new Socket();
            plain.connect(new InetSocketAddress(host, c.port), 5000);
            plain.setSoTimeout(10000);
            s = (SSLSocket) ctx.getSocketFactory().createSocket(plain, host, c.port, true);
            List<String> protocols = Arrays.asList(s.getSupportedProtocols());
            r.put("supported_protocols", String.join(",", protocols));
            if (c.psk == PskMode.TLS12) {
                s.setEnabledProtocols(new String[]{"TLSv1.2"});
                List<String> psk = new ArrayList<>();
                for (String suite : s.getSupportedCipherSuites()) {
                    if (suite.contains("PSK")) psk.add(suite);
                }
                r.put("psk_suites", String.join(",", psk));
                s.setEnabledCipherSuites(psk.toArray(new String[0]));
            } else if (c.tls13Only) {
                if (!protocols.contains("TLSv1.3")) {
                    r.put("ok", false);
                    r.put("error", "no TLSv1.3");
                    return r;
                }
                s.setEnabledProtocols(new String[]{"TLSv1.3"});
            }
            if (forcedGroup) {
                groupSetter.setGroups(s, new String[]{c.group});
            }
            s.startHandshake();
            r.put("ok", true);
            r.put("protocol", s.getSession().getProtocol());
            r.put("cipher", s.getSession().getCipherSuite());
            if (exporter != null) {
                try {
                    r.put("exporter", hex(exporter.export(s, EXPORTER_LABEL, 32)));
                } catch (Throwable e) {
                    r.put("exporter_error", describe(e));
                }
            }
            exchange(s.getInputStream(), s.getOutputStream(), c, r);
        } catch (Throwable e) {
            r.put("ok", false);
            r.put("error", describe(e));
        } finally {
            if (s != null) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
            }
        }
        return r;
    }

    /** Bouncy Castle's own TLS API (not its JSSE provider), which takes external PSKs. */
    public static Map<String, Object> runBc(Case c, String host, boolean forcedGroup) {
        Map<String, Object> r = new LinkedHashMap<>();
        r.put("api", "bouncycastle-tls");
        r.put("case", c.name + (forcedGroup ? "-forced" : ""));
        r.put("port", c.port);
        try (Socket plain = new Socket()) {
            plain.connect(new InetSocketAddress(host, c.port), 5000);
            plain.setSoTimeout(10000);
            final TlsCrypto crypto = new BcTlsCrypto(new SecureRandom());
            final ProtocolVersion[] versions = c.tls13Only ? ProtocolVersion.TLSv13.only()
                    : c.psk == PskMode.TLS12 ? ProtocolVersion.TLSv12.only()
                    : ProtocolVersion.TLSv13.downTo(ProtocolVersion.TLSv12);
            final int[] forced = forcedGroup ? new int[]{c.groupCode} : null;
            final TlsAuthentication auth = new ServerOnlyTlsAuthentication() {
                @Override
                public void notifyServerCertificate(TlsServerCertificate serverCertificate) {
                }
            };
            final TlsContext[] ctxHolder = new TlsContext[1];
            final String[] exportHolder = new String[1];
            TlsClient client;
            if (c.psk == PskMode.TLS12) {
                client = new PSKTlsClient(crypto, new BasicTlsPSKIdentity(PSK_IDENTITY.getBytes(StandardCharsets.UTF_8), PSK)) {
                    @Override
                    protected ProtocolVersion[] getSupportedVersions() {
                        return versions;
                    }

                    @Override
                    public void init(TlsClientContext context) {
                        super.init(context);
                        ctxHolder[0] = context;
                    }

                    @Override
                    public void notifyHandshakeComplete() throws IOException {
                        super.notifyHandshakeComplete();
                        exportHolder[0] = hex(ctxHolder[0].exportKeyingMaterial(EXPORTER_LABEL, null, 32));
                    }
                };
            } else {
                final boolean psk = c.psk == PskMode.TLS13;
                client = new DefaultTlsClient(crypto) {
                    @Override
                    protected ProtocolVersion[] getSupportedVersions() {
                        return versions;
                    }

                    @Override
                    public void init(TlsClientContext context) {
                        super.init(context);
                        ctxHolder[0] = context;
                    }

                    @Override
                    public void notifyHandshakeComplete() throws IOException {
                        super.notifyHandshakeComplete();
                        exportHolder[0] = hex(ctxHolder[0].exportKeyingMaterial(EXPORTER_LABEL, null, 32));
                    }

                    @Override
                    protected Vector getSupportedGroups(Vector namedGroupRoles) {
                        if (forced == null) return super.getSupportedGroups(namedGroupRoles);
                        Vector<Integer> v = new Vector<>();
                        v.add(forced[0]);
                        return v;
                    }

                    @Override
                    public Vector getEarlyKeyShareGroups() {
                        if (forced == null) return super.getEarlyKeyShareGroups();
                        Vector<Integer> v = new Vector<>();
                        v.add(forced[0]);
                        return v;
                    }

                    @Override
                    public Vector getExternalPSKs() {
                        if (!psk) return null;
                        Vector<Object> v = new Vector<>();
                        v.add(new BasicTlsPSKExternal(PSK_IDENTITY.getBytes(StandardCharsets.UTF_8),
                                crypto.createSecret(PSK), PRFAlgorithm.tls13_hkdf_sha256));
                        return v;
                    }

                    @Override
                    public TlsAuthentication getAuthentication() {
                        return auth;
                    }
                };
            }
            TlsClientProtocol protocol = new TlsClientProtocol(plain.getInputStream(), plain.getOutputStream());
            protocol.connect(client);
            TlsContext ctx = ctxHolder[0];
            r.put("ok", true);
            if (ctx != null) {
                r.put("protocol", String.valueOf(ctx.getServerVersion()));
                r.put("cipher", String.format("0x%04X", ctx.getSecurityParametersConnection().getCipherSuite()));
                r.put("group", String.format("0x%04X", ctx.getSecurityParametersConnection().getNegotiatedGroup()));
                r.put("exporter", exportHolder[0]);
            }
            exchange(protocol.getInputStream(), protocol.getOutputStream(), c, r);
            protocol.close();
        } catch (Throwable e) {
            r.put("ok", false);
            r.put("error", describe(e));
        }
        return r;
    }

    /** Sends a request; for -www ports, reads the page and keeps s_server's view of the client. */
    private static void exchange(InputStream in, OutputStream out, Case c, Map<String, Object> r) throws IOException {
        out.write((c.www ? "GET / HTTP/1.0\r\n\r\n" : "probe\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        if (!c.www) return;
        ByteArrayOutputStream page = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try {
            int n;
            while ((n = in.read(buf)) > 0) page.write(buf, 0, n);
        } catch (IOException e) {
            // s_server closes without close_notify sometimes; what was read is enough.
        }
        String text = new String(page.toByteArray(), StandardCharsets.UTF_8);
        for (String key : new String[]{"Supported groups", "Shared groups", "Signature Algorithms",
                "Shared Signature Algorithms"}) {
            for (String line : text.split("\n")) {
                if (line.startsWith(key + ":")) {
                    r.put("server_view_" + key.toLowerCase().replace(' ', '_'), line.substring(key.length() + 1).trim());
                    break;
                }
            }
        }
    }

    public static String describe(Throwable e) {
        StringBuilder b = new StringBuilder();
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (b.length() > 0) b.append(" <- ");
            b.append(t.getClass().getName()).append(": ").append(t.getMessage());
        }
        return b.toString();
    }

    public static String hex(byte[] b) {
        StringBuilder s = new StringBuilder();
        for (byte x : b) s.append(String.format("%02X", x));
        return s.toString();
    }

    public static String toJson(Map<String, Object> m) {
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, Object> e : m.entrySet()) {
            if (b.length() > 1) b.append(',');
            b.append(quote(e.getKey())).append(':');
            Object v = e.getValue();
            if (v instanceof Boolean || v instanceof Number) b.append(v);
            else b.append(quote(String.valueOf(v)));
        }
        return b.append('}').toString();
    }

    private static String quote(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char ch : s.toCharArray()) {
            if (ch == '"' || ch == '\\') b.append('\\').append(ch);
            else if (ch < 0x20) b.append(String.format("\\u%04x", (int) ch));
            else b.append(ch);
        }
        return b.append('"').toString();
    }

    private TlsProbe() {
    }
}
