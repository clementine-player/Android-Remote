package de.qspool.clementineremote.tlsprobe;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Vector;

import javax.net.SocketFactory;

import org.bouncycastle.tls.BasicTlsPSKExternal;
import org.bouncycastle.tls.DefaultTlsClient;
import org.bouncycastle.tls.PRFAlgorithm;
import org.bouncycastle.tls.ProtocolVersion;
import org.bouncycastle.tls.ServerOnlyTlsAuthentication;
import org.bouncycastle.tls.TlsAuthentication;
import org.bouncycastle.tls.TlsClientContext;
import org.bouncycastle.tls.TlsClientProtocol;
import org.bouncycastle.tls.TlsServerCertificate;
import org.bouncycastle.tls.crypto.TlsCrypto;
import org.bouncycastle.tls.crypto.impl.bc.BcTlsCrypto;

/**
 * A socket that runs a TLS 1.3 PSK handshake (Bouncy Castle) as soon as it connects, and then
 * reads and writes plaintext. Handed to OkHttp as its SocketFactory, so OkHttp speaks plain
 * http:// over it while the bytes on the wire are TLS.
 */
public final class PskSocket extends Socket {

    /** Groups offered, in order: the hybrid first, then ML-KEM-1024, then X25519. */
    private static final int[] GROUPS = {0x11EC, 0x0202, 29};

    public static volatile String lastGroup = "";
    public static volatile String lastCipher = "";

    private TlsClientProtocol protocol;

    public static SocketFactory factory() {
        return new SocketFactory() {
            @Override
            public Socket createSocket() {
                return new PskSocket();
            }

            @Override
            public Socket createSocket(String host, int port) throws IOException {
                Socket s = new PskSocket();
                s.connect(new java.net.InetSocketAddress(host, port));
                return s;
            }

            @Override
            public Socket createSocket(String host, int port, InetAddress localHost, int localPort) throws IOException {
                return createSocket(host, port);
            }

            @Override
            public Socket createSocket(InetAddress host, int port) throws IOException {
                Socket s = new PskSocket();
                s.connect(new java.net.InetSocketAddress(host, port));
                return s;
            }

            @Override
            public Socket createSocket(InetAddress address, int port, InetAddress localAddress, int localPort) throws IOException {
                return createSocket(address, port);
            }
        };
    }

    @Override
    public void connect(SocketAddress endpoint, int timeout) throws IOException {
        super.connect(endpoint, timeout);
        final TlsCrypto crypto = new BcTlsCrypto(new SecureRandom());
        final TlsClientContext[] ctx = new TlsClientContext[1];
        DefaultTlsClient client = new DefaultTlsClient(crypto) {
            @Override
            protected ProtocolVersion[] getSupportedVersions() {
                return ProtocolVersion.TLSv13.only();
            }

            @Override
            public void init(TlsClientContext context) {
                super.init(context);
                ctx[0] = context;
            }

            @Override
            protected Vector getSupportedGroups(Vector namedGroupRoles) {
                Vector<Integer> v = new Vector<>();
                for (int g : GROUPS) v.add(g);
                return v;
            }

            @Override
            public Vector getEarlyKeyShareGroups() {
                Vector<Integer> v = new Vector<>();
                v.add(GROUPS[0]);
                return v;
            }

            @Override
            public Vector getExternalPSKs() {
                Vector<Object> v = new Vector<>();
                v.add(new BasicTlsPSKExternal(TlsProbe.PSK_IDENTITY.getBytes(StandardCharsets.UTF_8),
                        crypto.createSecret(TlsProbe.PSK), PRFAlgorithm.tls13_hkdf_sha256));
                return v;
            }

            @Override
            public TlsAuthentication getAuthentication() {
                return new ServerOnlyTlsAuthentication() {
                    @Override
                    public void notifyServerCertificate(TlsServerCertificate serverCertificate) throws IOException {
                        // A PSK server sends no certificate; one that does isn't ours.
                        throw new IOException("unexpected server certificate");
                    }
                };
            }
        };
        protocol = new TlsClientProtocol(super.getInputStream(), super.getOutputStream());
        protocol.connect(client);
        lastGroup = String.format("0x%04X", ctx[0].getSecurityParametersConnection().getNegotiatedGroup());
        lastCipher = String.format("0x%04X", ctx[0].getSecurityParametersConnection().getCipherSuite());
    }

    @Override
    public InputStream getInputStream() throws IOException {
        if (protocol == null) throw new IOException("not connected");
        return protocol.getInputStream();
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
        if (protocol == null) throw new IOException("not connected");
        return protocol.getOutputStream();
    }

    @Override
    public synchronized void close() throws IOException {
        try {
            if (protocol != null) protocol.close();
        } finally {
            super.close();
        }
    }

    @Override
    public void shutdownInput() {
        // Half-close isn't possible inside TLS; OkHttp only uses it to abandon a stream.
    }

    @Override
    public void shutdownOutput() {
    }
}
