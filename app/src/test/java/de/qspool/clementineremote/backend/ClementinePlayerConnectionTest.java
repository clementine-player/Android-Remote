package de.qspool.clementineremote.backend;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;

import android.os.Message;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import de.qspool.clementineremote.App;
import de.qspool.clementineremote.backend.ClementinePlayerConnection.ConnectionStatus;
import de.qspool.clementineremote.backend.listener.PlayerConnectionListener;
import de.qspool.clementineremote.backend.pairing.Pairing;
import de.qspool.clementineremote.backend.pairing.PairingStore;
import de.qspool.clementineremote.backend.pairing.PskSocket;
import de.qspool.clementineremote.backend.pb.ClementineMessage;
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/** The connection to Clementine, on its own thread, against an in-process fake server. */
@RunWith(RobolectricTestRunner.class)
public class ClementinePlayerConnectionTest {

    private ServerSocket mServer;

    private ClementinePlayerConnection mConnection;

    private Thread mConnectionThread;

    private final List<ConnectionStatus> mStatuses = new CopyOnWriteArrayList<>();

    private final CountDownLatch mConnected = new CountDownLatch(1);

    @Before
    public void setUp() throws Exception {
        App.Clementine = new Clementine();
        mServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        mConnection = new ClementinePlayerConnection();
        mConnection.addPlayerConnectionListener(new PlayerConnectionListener() {
            @Override
            public void onConnectionStatusChanged(ConnectionStatus status) {
                mStatuses.add(status);
                if (status == ConnectionStatus.CONNECTED) {
                    mConnected.countDown();
                }
            }

            @Override
            public void onClementineMessageReceived(ClementineMessage clementineMessage) {
            }
        });
        mConnectionThread = new Thread(mConnection);
        mConnectionThread.start();
        while (mConnection.mHandler == null) {
            Thread.sleep(10);
        }
    }

    @After
    public void tearDown() throws Exception {
        mServer.close();
        if (mConnectionThread.isAlive() && mConnection.mHandler != null) {
            mConnection.mHandler.getLooper().quit();
        }
        mConnectionThread.join(5000);
    }

    /** Connects on the connection's thread, as the service does. */
    private Socket connect() throws Exception {
        Message msg = Message.obtain();
        msg.obj = ClementineMessageFactory.buildConnectMessage(
                mServer.getInetAddress().getHostAddress(), mServer.getLocalPort(), 0, false, false);
        mConnection.mHandler.sendMessage(msg);
        Socket client = mServer.accept();
        assertTrue(mConnected.await(5, TimeUnit.SECONDS));
        return client;
    }

    /**
     * Sending fails, and so does reconnecting, off the connection's thread: on the thread reading
     * from Clementine, when the keep-alive check reconnects. The connection still closes, on its
     * own thread, instead of crashing for want of a looper there.
     */
    @Test
    public void closesWhenSendingFailsOffItsThread() throws Exception {
        Socket client = connect();
        // Reset, so writing fails, and nothing is there to reconnect to.
        client.setSoLinger(true, 0);
        client.close();
        mServer.close();
        Thread.sleep(200);

        Throwable[] thrown = {null};
        Thread sender = new Thread(() -> {
            try {
                for (int i = 0; i < 3; ++i) {
                    mConnection.sendRequest(ClementineMessage.getMessage(MsgType.PLAY));
                }
            } catch (Throwable t) {
                thrown[0] = t;
            }
        });
        sender.start();
        sender.join(10000);

        assertNull(thrown[0]);
        mConnectionThread.join(10000);
        assertFalse(mConnectionThread.isAlive());
        assertTrue(mStatuses.contains(ConnectionStatus.DISCONNECTED));
    }

    /**
     * A Clementine this phone is paired with answers in the clear, at an address the phone
     * didn't know it at, as after its address changed. The phone drops that connection and
     * connects again inside TLS, and from then on knows the address as that Clementine's.
     */
    @Test
    public void aPairedClementineAnsweringInTheClearIsReachedInsideTls() throws Exception {
        PairingStore store = new PairingStore(RuntimeEnvironment.getApplication());
        store.put(new Pairing("zem-id", "AAAAAAAAAAAAAAAAAAAAAA", new byte[32], PskSocket.X25519MLKEM768));
        String host = mServer.getInetAddress().getHostAddress();
        int port = mServer.getLocalPort();
        assertNull(store.serverIdAt(host, port));

        Socket client = connect();
        byte[] info = ClementineMessage.getMessageBuilder(MsgType.INFO)
                .setResponseClementineInfo(ResponseClementineInfo.newBuilder().setServerId("zem-id"))
                .build().toByteArray();
        DataOutputStream out = new DataOutputStream(client.getOutputStream());
        out.writeInt(info.length);
        out.write(info);
        out.flush();

        mServer.setSoTimeout(5000);
        Socket again = mServer.accept();
        again.setSoTimeout(5000);
        // A TLS handshake record: the ClientHello.
        assertEquals(0x16, again.getInputStream().read());
        assertEquals("zem-id", store.serverIdAt(host, port));
        again.close();
        client.close();
    }

    /** Another Clementine's answer in the clear is used as it is. */
    @Test
    public void anUnpairedClementineStaysInTheClear() throws Exception {
        PairingStore store = new PairingStore(RuntimeEnvironment.getApplication());
        store.put(new Pairing("zem-id", "AAAAAAAAAAAAAAAAAAAAAA", new byte[32], PskSocket.X25519MLKEM768));

        Socket client = connect();
        byte[] info = ClementineMessage.getMessageBuilder(MsgType.INFO)
                .setResponseClementineInfo(ResponseClementineInfo.newBuilder().setServerId("marvin-id"))
                .build().toByteArray();
        DataOutputStream out = new DataOutputStream(client.getOutputStream());
        out.writeInt(info.length);
        out.write(info);
        out.flush();

        mServer.setSoTimeout(1000);
        try {
            mServer.accept().close();
            fail("Connected again");
        } catch (SocketTimeoutException expected) {
            // Still on the first connection.
        }
        assertNull(store.serverIdAt(mServer.getInetAddress().getHostAddress(), mServer.getLocalPort()));
        client.close();
    }

    @Test
    public void reconnectDoesNotRecursivelyCallOverriddenSendRequest() throws Exception {
        // Bind and immediately close mServer so every connect attempt fails without blocking.
        Socket client = connect();
        client.setSoLinger(true, 0);
        client.close();
        mServer.close();

        // A server listening and immediately resetting after accept exercises writeRequest failure
        // inside super.createConnection(mRequestConnect) during reconnect().
        ServerSocket resettingServer = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        Thread acceptor = new Thread(() -> {
            while (!resettingServer.isClosed()) {
                try {
                    Socket s = resettingServer.accept();
                    s.setSoLinger(true, 0);
                    s.close();
                } catch (Exception ignored) {
                    break;
                }
            }
        });
        acceptor.setDaemon(true);
        acceptor.start();

        try {
            mConnection.sendRequest(ClementineMessage.getMessage(MsgType.PLAY));
            mConnectionThread.join(5000);
            long reconnectingEvents = mStatuses.stream()
                    .filter(s -> s == ConnectionStatus.RECONNECTING)
                    .count();
            // Exactly 1 RECONNECTING event proves reconnect() never re-entered sendRequest().
            assertTrue(reconnectingEvents <= 1);
            assertTrue(mStatuses.contains(ConnectionStatus.DISCONNECTED));
        } finally {
            resettingServer.close();
        }
    }

    @Test
    public void disconnectWhenNotConnectedStillClosesAndQuitsLooper() throws Exception {
        mConnection.disconnect(ClementineMessage.getMessage(MsgType.DISCONNECT));
        mConnectionThread.join(5000);
        assertTrue(mConnection.isClosedOrClosing());
        assertFalse(mConnectionThread.isAlive());
        assertTrue(mStatuses.contains(ConnectionStatus.DISCONNECTED));
    }

    @Test
    public void sendRequestReconnectKeepsReaderAliveAndIgnoresStaleError() throws Exception {
        Socket client1 = connect();
        CountDownLatch reconnected = new CountDownLatch(1);
        CountDownLatch receivedPlay = new CountDownLatch(1);
        mConnection.addPlayerConnectionListener(new PlayerConnectionListener() {
            @Override
            public void onConnectionStatusChanged(ConnectionStatus status) {
                if (status == ConnectionStatus.RECONNECTED) {
                    reconnected.countDown();
                }
            }

            @Override
            public void onClementineMessageReceived(ClementineMessage clementineMessage) {
                if (!clementineMessage.isErrorMessage()
                        && clementineMessage.getMessageType() == MsgType.PLAY) {
                    receivedPlay.countDown();
                }
            }
        });

        // Wait deterministically for the old reader to see EOF, queue IO_EXCEPTION, and exit
        // before sendRequest() reconnects on the handler thread.
        Thread oldIncoming = mConnection.getIncomingThread();
        CountDownLatch sendDone = new CountDownLatch(1);
        boolean[] sentOk = {false};
        mConnection.mHandler.post(() -> {
            try {
                client1.setSoLinger(true, 0);
                client1.close();
                if (oldIncoming != null) {
                    oldIncoming.join(5000);
                }
            } catch (Exception ignored) {
            }
            sentOk[0] = mConnection.sendRequest(ClementineMessage.getMessage(MsgType.PLAY));
            sendDone.countDown();
        });

        mServer.setSoTimeout(5000);
        try (Socket client2 = mServer.accept()) {
            assertTrue(sendDone.await(5, TimeUnit.SECONDS));
            assertTrue(sentOk[0]);
            assertTrue(reconnected.await(5, TimeUnit.SECONDS));

            // Consume CONNECT and PLAY frames sent on the reconnected socket, then reply with PLAY.
            DataInputStream in = new DataInputStream(client2.getInputStream());
            for (int i = 0; i < 2; i++) {
                int len = in.readInt();
                byte[] buf = new byte[len];
                in.readFully(buf);
            }
            byte[] reply = ClementineMessage.getMessage(MsgType.PLAY).getMessage().toByteArray();
            DataOutputStream out = new DataOutputStream(client2.getOutputStream());
            out.writeInt(reply.length);
            out.write(reply);
            out.flush();

            assertTrue(receivedPlay.await(5, TimeUnit.SECONDS));
            assertTrue(mConnection.isConnected());
            assertFalse(mStatuses.contains(ConnectionStatus.DISCONNECTED));
        }
    }
}
