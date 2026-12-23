package de.qspool.clementineremote.backend

import android.os.Environment
import android.os.Looper
import com.google.protobuf.ByteString
import de.qspool.clementineremote.App
import de.qspool.clementineremote.SharedPreferencesKeys
import de.qspool.clementineremote.backend.elements.DownloaderResult
import de.qspool.clementineremote.backend.library.LibraryDatabaseHelper
import de.qspool.clementineremote.backend.listener.OnLibraryDownloadListener
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseLibraryChunk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowStatFs
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
class ClementineLibraryDownloaderTest {

    /** Sends three chunks of 1000 bytes of a library it says has 1500. */
    private fun serve(server: ServerSocket) = thread(isDaemon = true) {
        try {
            server.accept().use { socket ->
                val input = DataInputStream(socket.getInputStream())
                val output = DataOutputStream(socket.getOutputStream())
                while (true) {
                    val request = ByteArray(input.readInt()).also(input::readFully)
                    if (Message.parseFrom(request).type != MsgType.GET_LIBRARY) continue
                    for (number in 1..3) {
                        val chunk = Message.newBuilder().setVersion(27).setType(MsgType.LIBRARY_CHUNK).setResponseLibraryChunk(
                            ResponseLibraryChunk.newBuilder().setChunkNumber(number).setChunkCount(1000)
                                .setSize(1500).setData(ByteString.copyFrom(ByteArray(1000))),
                        ).build().toByteArray()
                        output.writeInt(chunk.size)
                        output.write(chunk)
                    }
                    output.flush()
                }
            }
        } catch (e: IOException) {
            // The client has gone.
        }
    }

    /** The space on the phone is checked against the size Clementine says. */
    @Test
    fun refusesALibraryBiggerThanItSaid() {
        ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
            serve(server)
            App.Clementine = Clementine()
            App.getPreferences().edit()
                .putString(SharedPreferencesKeys.SP_KEY_IP, "127.0.0.1")
                .putString(SharedPreferencesKeys.SP_KEY_PORT, server.localPort.toString())
                .commit()
            ShadowStatFs.registerStats(Environment.getExternalStorageDirectory(), 1_000_000, 1_000_000, 1_000_000)

            var result: DownloaderResult? = null
            ClementineLibraryDownloader(App.getApp()).apply {
                addOnLibraryDownloadListener(object : OnLibraryDownloadListener {
                    override fun OnProgressUpdate(progress: Long, total: Int) {}
                    override fun OnOptimizeLibrary() {}
                    override fun OnLibraryDownloadFinished(r: DownloaderResult) {
                        result = r
                    }
                })
                startDownload(ClementineMessage.getMessage(MsgType.GET_LIBRARY))
            }
            // The download runs in the background and reports on the main thread.
            val deadline = System.currentTimeMillis() + 15_000
            while (result == null && System.currentTimeMillis() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                Thread.sleep(20)
            }

            assertEquals(DownloaderResult.DownloadResult.ERROR, result?.result)
            assertFalse(LibraryDatabaseHelper().partialLibraryDb.exists())
        }
    }
}
