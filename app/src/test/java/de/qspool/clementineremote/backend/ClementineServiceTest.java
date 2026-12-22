package de.qspool.clementineremote.backend;

import android.content.Intent;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ServiceController;

import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import de.qspool.clementineremote.App;
import de.qspool.clementineremote.backend.ClementinePlayerConnection.ConnectionStatus;
import de.qspool.clementineremote.backend.pb.ClementineMessage;
import de.qspool.clementineremote.backend.pb.ClementineMessage.ErrorMessage;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class ClementineServiceTest {

    private ServiceController<ClementineService> mService;

    private ClementineService createService() {
        mService = Robolectric.buildService(ClementineService.class).create();
        return mService.get();
    }

    /**
     * Destroys the service, as Android does. Otherwise its media session still listens to a
     * connection made as the test ends, and starts during the next test, which fails.
     */
    @After
    public void destroyService() {
        if (mService != null) {
            mService.destroy();
        }
    }

    @Test
    public void clementineStartingToPlayStartsPlaying() {
        assertTrue(ClementineService.startsPlaying(ClementineMessage.getMessage(MsgType.PLAY)));
        assertFalse(ClementineService.startsPlaying(ClementineMessage.getMessage(MsgType.PAUSE)));
    }

    /**
     * The connection hands its listeners the errors it has too, such as losing the connection:
     * they don't start anything playing, or crash for want of a message type.
     */
    @Test
    public void errorsDontStartPlaying() {
        for (ErrorMessage error : ErrorMessage.values()) {
            if (error == ErrorMessage.NONE) {
                continue;
            }
            assertFalse(error.toString(),
                    ClementineService.startsPlaying(new ClementineMessage(error)));
        }
    }

    @Test
    public void replacingClosingConnectionIgnoresOldDisconnectedEvents() throws Exception {
        App.Clementine = new Clementine();
        ClementinePlayerConnection oldConnection = new ClementinePlayerConnection();
        oldConnection.closeConnection(ClementineMessage.getMessage(MsgType.DISCONNECT));
        assertTrue(oldConnection.isClosedOrClosing());
        App.ClementineConnection = oldConnection;
        RemoteRepository.attach(oldConnection);

        ClementineMessage oldInfo = new ClementineMessage(
                ClementineMessage.getMessageBuilder(MsgType.INFO)
                        .setResponseClementineInfo(
                                ResponseClementineInfo.newBuilder()
                                        .setVersion("1.5")
                                        .setServerId("srv-old")
                                        .setAllowDownloads(true)
                                        .addFeatures(ServerFeature.SERVER_FEATURE_SYNC)
                                        .addFeatures(ServerFeature.SERVER_FEATURE_RENDERING)
                                        .addFeatures(ServerFeature.SERVER_FEATURE_BROWSE)
                                        .addFeatures(ServerFeature.SERVER_FEATURE_ENQUEUE_NEXT)));
        oldConnection.fireOnClementineMessageReceived(oldInfo);
        assertTrue(RemoteRepository.getSyncing().getValue().getAvailable());
        assertTrue(RemoteRepository.getOutputs().getValue().getSupported());
        assertTrue(RemoteRepository.getBrowsing().getValue().getSupported());
        assertTrue(RemoteRepository.getCanEnqueueNext().getValue());

        ClementineService service = createService();
        Intent startIntent = new Intent(RuntimeEnvironment.getApplication(), ClementineService.class);
        startIntent.putExtra(ClementineService.SERVICE_ID, ClementineService.SERVICE_START);

        try {
            service.handleServiceAction(startIntent);
            ClementinePlayerConnection newConnection = App.ClementineConnection;
            assertNotNull(newConnection);
            assertNotSame(oldConnection, newConnection);

            // Attaching a new connection immediately clears stale per-connection state.
            assertEquals(ConnectionStatus.IDLE, RemoteRepository.getConnection().getValue());
            assertFalse(RemoteRepository.getSyncing().getValue().getAvailable());
            assertFalse(RemoteRepository.getOutputs().getValue().getSupported());
            assertFalse(RemoteRepository.getBrowsing().getValue().getSupported());
            assertFalse(RemoteRepository.getCanEnqueueNext().getValue());

            // Wait for the player looper thread to create mHandler and finish posting IDLE.
            for (int i = 0; i < 100 && newConnection.mHandler == null; i++) {
                Thread.sleep(10);
            }
            assertNotNull(newConnection.mHandler);
            CountDownLatch looperReady = new CountDownLatch(1);
            assertTrue(newConnection.mHandler.post(looperReady::countDown));
            assertTrue(looperReady.await(5, TimeUnit.SECONDS));

            newConnection.fireOnConnectionStatusChanged(ConnectionStatus.CONNECTED);
            assertEquals(ConnectionStatus.CONNECTED, RemoteRepository.getConnection().getValue());

            // Late DISCONNECTED or INFO from the replaced connection must not clobber the new one.
            oldConnection.fireOnConnectionStatusChanged(ConnectionStatus.DISCONNECTED);
            oldConnection.fireOnClementineMessageReceived(oldInfo);
            assertEquals(ConnectionStatus.CONNECTED, RemoteRepository.getConnection().getValue());
            assertFalse(RemoteRepository.getSyncing().getValue().getAvailable());
            assertFalse(RemoteRepository.getOutputs().getValue().getSupported());
            assertFalse(RemoteRepository.getBrowsing().getValue().getSupported());
            assertFalse(RemoteRepository.getCanEnqueueNext().getValue());
        } finally {
            ClementinePlayerConnection current = App.ClementineConnection;
            if (current != null) {
                current.disconnect(ClementineMessage.getMessage(MsgType.DISCONNECT));
                if (current.mHandler != null) {
                    current.mHandler.getLooper().quit();
                }
                current.fireOnConnectionStatusChanged(ConnectionStatus.DISCONNECTED);
            }
            RemoteRepository.refresh();
            App.ClementineConnection = null;
        }
    }

    @Test
    public void staleDisconnectAfterSupersedingStartDoesNotStopForegroundOrService() throws Exception {
        App.Clementine = new Clementine();
        ClementineService service = createService();
        Intent firstStart = new Intent(RuntimeEnvironment.getApplication(), ClementineService.class);
        firstStart.putExtra(ClementineService.SERVICE_ID, ClementineService.SERVICE_START);

        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            service.onStartCommand(firstStart, 0, 1);
            ClementinePlayerConnection firstConnection = App.ClementineConnection;
            assertNotNull(firstConnection);
            for (int i = 0; i < 100 && firstConnection.mHandler == null; i++) {
                Thread.sleep(10);
            }
            assertNotNull(firstConnection.mHandler);

            CountDownLatch releaseFirst = new CountDownLatch(1);
            firstConnection.mHandler.post(() -> {
                try {
                    releaseFirst.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });
            firstConnection.closeConnection(ClementineMessage.getMessage(MsgType.DISCONNECT));
            assertTrue(firstConnection.isClosedOrClosing());

            Intent secondStart = new Intent(RuntimeEnvironment.getApplication(), ClementineService.class);
            secondStart.putExtra(ClementineService.SERVICE_ID, ClementineService.SERVICE_START);
            secondStart.putExtra(ClementineService.EXTRA_STRING_IP, server.getInetAddress().getHostAddress());
            secondStart.putExtra(ClementineService.EXTRA_INT_PORT, server.getLocalPort());
            service.onStartCommand(secondStart, 0, 2);

            server.setSoTimeout(5000);
            try (Socket accepted = server.accept()) {
                ClementinePlayerConnection secondConnection = App.ClementineConnection;
                assertNotNull(secondConnection);
                assertNotSame(firstConnection, secondConnection);
                assertFalse(Shadows.shadowOf(service).isForegroundStopped());
                assertFalse(Shadows.shadowOf(service).isStoppedBySelf());

                // Release firstConnection so its queued DISCONNECTED runs after secondStart.
                Thread firstThread = firstConnection.mHandler.getLooper().getThread();
                releaseFirst.countDown();
                firstThread.join(5000);
                assertFalse(firstThread.isAlive());
                firstConnection.fireOnConnectionStatusChanged(ConnectionStatus.NO_CONNECTION);

                assertFalse(Shadows.shadowOf(service).isForegroundStopped());
                assertFalse(Shadows.shadowOf(service).isStoppedBySelf());
            }
        } finally {
            ClementinePlayerConnection current = App.ClementineConnection;
            if (current != null) {
                current.disconnect(ClementineMessage.getMessage(MsgType.DISCONNECT));
                if (current.mHandler != null) {
                    current.mHandler.getLooper().quit();
                }
            }
            RemoteRepository.refresh();
            App.ClementineConnection = null;
        }
    }

    @Test
    public void replacingClosingConnectionQuitsOldLooperThread() throws Exception {
        App.Clementine = new Clementine();
        ClementinePlayerConnection closingConnection = new ClementinePlayerConnection() {
            @Override
            public synchronized boolean isClosedOrClosing() {
                return true;
            }
        };
        Thread oldThread = new Thread(closingConnection);
        oldThread.start();
        for (int i = 0; i < 100 && closingConnection.mHandler == null; i++) {
            Thread.sleep(10);
        }
        assertNotNull(closingConnection.mHandler);

        ClementineService service = createService();
        App.ClementineConnection = closingConnection;
        service.mPlayerThread = oldThread;

        Intent startIntent = new Intent(RuntimeEnvironment.getApplication(), ClementineService.class);
        startIntent.putExtra(ClementineService.SERVICE_ID, ClementineService.SERVICE_START);
        try {
            service.handleServiceAction(startIntent);
            oldThread.join(5000);
            assertFalse(oldThread.isAlive());
        } finally {
            if (oldThread.isAlive() && closingConnection.mHandler != null) {
                closingConnection.mHandler.getLooper().quit();
                oldThread.join(5000);
            }
            ClementinePlayerConnection current = App.ClementineConnection;
            if (current != null && current != closingConnection) {
                current.disconnect(ClementineMessage.getMessage(MsgType.DISCONNECT));
                if (current.mHandler != null) {
                    current.mHandler.getLooper().quit();
                }
            }
            RemoteRepository.refresh();
            App.ClementineConnection = null;
        }
    }
}
