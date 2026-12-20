package de.qspool.clementineremote.backend

import android.os.Looper
import de.qspool.clementineremote.App
import de.qspool.clementineremote.backend.pb.ClementineMessage
import de.qspool.clementineremote.backend.pb.ClementinePbParser
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.BrowseAddResult
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Output
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.OutputState
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseBrowse
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseBrowseAdd
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseOutputs
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSmartPlaylists
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSyncManifest
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ServerFeature
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SmartPlaylist
import de.qspool.clementineremote.backend.streaming.ThisRenderer
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseCurrentMetadata
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseUpdateTrackPosition
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Shuffle
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ShuffleMode
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SongMetadata
import de.qspool.clementineremote.backend.player.MySong
import de.qspool.clementineremote.ui.player.PlayerViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * Clementine's messages, parsed as the connection does, show up in [RemoteRepository.nowPlaying];
 * the player's commands go out as Clementine's messages.
 */
@RunWith(RobolectricTestRunner::class)
class RemoteRepositoryTest {

    private val parser = ClementinePbParser()

    @Before
    fun setUp() {
        App.Clementine = Clementine()
        App.ClementineConnection = null
        RemoteRepository.refresh()
    }

    /** Parses a message into [App.Clementine] and hands it on, as the connection thread does. */
    private fun receive(message: Message.Builder) {
        RemoteRepository.onMessage(parser.parse(message.build().toByteArray()))
    }

    private fun message(type: MsgType) = ClementineMessage.getMessageBuilder(type)

    /** Lets the player's state catch up with what it combines, as the main thread does. */
    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    @Test
    fun followsTheCurrentSong() {
        assertNull(RemoteRepository.nowPlaying.value.song)

        receive(message(MsgType.CURRENT_METAINFO).setResponseCurrentMetadata(
            ResponseCurrentMetadata.newBuilder().setSongMetadata(
                SongMetadata.newBuilder()
                    .setId(3)
                    .setTitle("Clair de lune")
                    .setArtist("Claude Debussy")
                    .setLength(300))))

        val song = RemoteRepository.nowPlaying.value.song
        assertEquals("Clair de lune", song?.title)
        assertEquals(300, song?.length)
    }

    @Test
    fun followsPlaybackAndPosition() {
        receive(message(MsgType.PLAY))
        assertTrue(RemoteRepository.nowPlaying.value.isPlaying)

        receive(message(MsgType.UPDATE_TRACK_POSITION).setResponseUpdateTrackPosition(
            ResponseUpdateTrackPosition.newBuilder().setPosition(42)))
        assertEquals(42, RemoteRepository.nowPlaying.value.positionSeconds)

        receive(message(MsgType.PAUSE))
        assertFalse(RemoteRepository.nowPlaying.value.isPlaying)
    }

    @Test
    fun followsShuffle() {
        receive(message(MsgType.SHUFFLE).setShuffle(
            Shuffle.newBuilder().setShuffleMode(ShuffleMode.Shuffle_All)))

        assertEquals(Clementine.ShuffleMode.ALL, RemoteRepository.nowPlaying.value.shuffle)
    }

    @Test
    fun ignoresErrors() {
        val before = RemoteRepository.nowPlaying.value
        RemoteRepository.onMessage(ClementineMessage(ClementineMessage.ErrorMessage.IO_EXCEPTION))
        assertEquals(before, RemoteRepository.nowPlaying.value)
    }

    @Test
    fun playerSendsCommands() {
        val sent = mutableListOf<ClementineMessage>()
        val player = PlayerViewModel(send = { sent += it })
        App.Clementine.currentSong = MySong()

        player.playPause()
        player.next()
        player.previous()
        player.seekTo(61)
        player.rate(4f)
        player.stopAfterCurrent()

        assertEquals(
            listOf(MsgType.PLAYPAUSE, MsgType.NEXT, MsgType.PREVIOUS, MsgType.SET_TRACK_POSITION,
                MsgType.RATE_SONG, MsgType.STOP_AFTER),
            sent.map { it.messageType })
        assertEquals(61, sent[3].message.requestSetTrackPosition.position)
        assertEquals(0.8f, sent[4].message.requestRateSong.rating, 0.001f)
    }

    @Test
    fun seekingShowsTheNewPositionAtOnce() {
        val player = PlayerViewModel(send = {})

        player.seekTo(61)
        idle()

        assertEquals(61, player.nowPlaying.value.positionSeconds)
    }

    @Test
    fun cyclingShuffleShowsTheNewModeAtOnce() {
        val sent = mutableListOf<ClementineMessage>()
        val player = PlayerViewModel(send = { sent += it })

        assertEquals(Clementine.ShuffleMode.ALL, player.cycleShuffle())
        idle()

        assertEquals(Clementine.ShuffleMode.ALL, player.nowPlaying.value.shuffle)
        assertEquals(MsgType.SHUFFLE, sent.single().messageType)
    }

    @Test
    fun lastFmAndVolumeCommands() {
        val sent = mutableListOf<ClementineMessage>()
        val player = PlayerViewModel(send = { sent += it })
        App.Clementine.currentSong = MySong()

        player.love()
        player.love()
        player.setVolume(80)

        // A song is loved once.
        assertEquals(listOf(MsgType.LOVE, MsgType.SET_VOLUME), sent.map { it.messageType })
        assertEquals(80, sent[1].message.requestSetVolume.volume)
    }

    @Test
    fun ratingShowsTheNewRatingAtOnce() {
        val player = PlayerViewModel(send = {})
        App.Clementine.currentSong = MySong()

        player.rate(4f)
        idle()

        assertEquals(0.8f, player.nowPlaying.value.song!!.rating, 0.001f)
    }

    @Test
    fun followsWhereClementinePlays() {
        receive(message(MsgType.INFO).setResponseClementineInfo(
            ResponseClementineInfo.newBuilder().setVersion("1.5").addFeatures(ServerFeature.SERVER_FEATURE_RENDERING)))
        assertTrue(RemoteRepository.outputs.value.supported)

        receive(message(MsgType.OUTPUTS).setResponseOutputs(ResponseOutputs.newBuilder()
            .addOutputs(Output.newBuilder().setOutputId("local").setDisplayName("studio")
                .setState(OutputState.OUTPUT_STATE_AVAILABLE))
            .addOutputs(Output.newBuilder().setOutputId(ThisRenderer.id()).setDisplayName("Pixel")
                .setState(OutputState.OUTPUT_STATE_ACTIVE))))

        val outputs = RemoteRepository.outputs.value
        assertEquals(listOf("local", ThisRenderer.id()), outputs.outputs.map { it.id })
        assertEquals("Pixel", outputs.active?.name)
        assertTrue(outputs.active!!.isThisPhone)
        assertEquals("studio", outputs.computerName)

        // A Clementine without remote streaming.
        receive(message(MsgType.INFO).setResponseClementineInfo(ResponseClementineInfo.newBuilder().setVersion("1.4")))
        assertFalse(RemoteRepository.outputs.value.supported)
    }

    @Test
    fun followsWhetherTheConnectionIsEncrypted() {
        val canEncrypt = ResponseClementineInfo.newBuilder().setVersion("1.5")
            .addFeatures(ServerFeature.SERVER_FEATURE_TLS_PSK)
        fun info(info: ResponseClementineInfo.Builder, encrypted: Boolean) = RemoteRepository.onMessage(
            parser.parse(message(MsgType.INFO).setResponseClementineInfo(info).build().toByteArray()), encrypted)

        info(canEncrypt, encrypted = true)
        assertEquals(RemoteRepository.Encryption.ENCRYPTED, RemoteRepository.encryption.value)

        info(canEncrypt, encrypted = false)
        assertEquals(RemoteRepository.Encryption.PAIRING_OFFERED, RemoteRepository.encryption.value)

        info(ResponseClementineInfo.newBuilder().setVersion("1.4"), encrypted = false)
        assertEquals(RemoteRepository.Encryption.NOT_OFFERED, RemoteRepository.encryption.value)
    }

    @Test
    fun followsWhetherClementineCanBeBrowsed() {
        val before = RemoteRepository.browsing.value.connection
        val received = mutableListOf<RemoteRepository.BrowseMessage>()
        val collecting = CoroutineScope(Dispatchers.Unconfined).launch {
            RemoteRepository.browseMessages.collect { received += it }
        }
        try {
            receive(message(MsgType.INFO).setResponseClementineInfo(
                ResponseClementineInfo.newBuilder().setVersion("1.5").addFeatures(ServerFeature.SERVER_FEATURE_BROWSE)))
            assertTrue(RemoteRepository.browsing.value.supported)
            assertEquals(before + 1, RemoteRepository.browsing.value.connection)

            // Clementine's answers are handed on, with the connection they came on.
            receive(message(MsgType.BROWSE).setResponseBrowse(ResponseBrowse.newBuilder().setNodeId("n1")))
            receive(message(MsgType.BROWSE_ADD_RESULT).setResponseBrowseAdd(ResponseBrowseAdd.newBuilder()
                .addNodeIds("n2").setResult(BrowseAddResult.BROWSE_ADD_RESULT_ADDED)))
            assertEquals(listOf(before + 1, before + 1), received.map { it.connection })
            assertEquals("n1", (received[0] as RemoteRepository.BrowseMessage.Browse).response.nodeId)
            assertEquals(listOf("n2"), (received[1] as RemoteRepository.BrowseMessage.AddResult).response.nodeIdsList)

            // Each connection is a new one; this Clementine can't be browsed.
            receive(message(MsgType.INFO).setResponseClementineInfo(ResponseClementineInfo.newBuilder().setVersion("1.4")))
            assertFalse(RemoteRepository.browsing.value.supported)
            assertEquals(before + 2, RemoteRepository.browsing.value.connection)
        } finally {
            collecting.cancel()
        }
    }

    @Test
    fun listsClementinesSmartPlaylists() {
        // Without syncing: playing them only needs Clementine to have them.
        receive(message(MsgType.INFO).setResponseClementineInfo(
            ResponseClementineInfo.newBuilder().setVersion("1.5")
                .addFeatures(ServerFeature.SERVER_FEATURE_SMART_PLAYLISTS)))
        assertFalse(RemoteRepository.syncing.value.supported)
        receive(message(MsgType.SMART_PLAYLISTS).setResponseSmartPlaylists(
            ResponseSmartPlaylists.newBuilder()
                .addSmartPlaylists(SmartPlaylist.newBuilder().setId("smart/library/0b6e").setName("Newest tracks"))
                .addSmartPlaylists(SmartPlaylist.newBuilder().setId("smart/library/7d21").setName("Dynamic random mix"))))
        assertEquals(
            listOf("Newest tracks", "Dynamic random mix"),
            RemoteRepository.smartPlaylists.value.map { it.name })

        // Asked for again on each connection, and none until Clementine answers.
        receive(message(MsgType.INFO).setResponseClementineInfo(
            ResponseClementineInfo.newBuilder().setVersion("1.5")))
        assertEquals(emptyList<SmartPlaylist>(), RemoteRepository.smartPlaylists.value)
    }

    @Test
    fun followsWhetherSongsCanBeSynced() {
        val received = mutableListOf<ResponseSyncManifest>()
        val collecting = CoroutineScope(Dispatchers.Unconfined).launch {
            RemoteRepository.syncManifests.collect { received += it }
        }
        try {
            // Debug builds, which tests are, have the features still being built.
            receive(message(MsgType.INFO).setResponseClementineInfo(
                ResponseClementineInfo.newBuilder().setVersion("1.5").setServerId("abc")
                    .setAllowDownloads(true).addFeatures(ServerFeature.SERVER_FEATURE_SYNC)))
            assertEquals(RemoteRepository.Syncing(true, "abc", true), RemoteRepository.syncing.value)
            assertTrue(RemoteRepository.syncing.value.available)

            receive(message(MsgType.SYNC_MANIFEST).setResponseSyncManifest(
                ResponseSyncManifest.newBuilder().setSourceId("playlist/1")))
            assertEquals(listOf("playlist/1"), received.map { it.sourceId })

            // Not while Clementine doesn't allow downloads.
            receive(message(MsgType.INFO).setResponseClementineInfo(
                ResponseClementineInfo.newBuilder().setVersion("1.5").setServerId("abc")
                    .addFeatures(ServerFeature.SERVER_FEATURE_SYNC)))
            assertFalse(RemoteRepository.syncing.value.available)

            // Nor without a server id, or the feature.
            receive(message(MsgType.INFO).setResponseClementineInfo(
                ResponseClementineInfo.newBuilder().setVersion("1.5").setAllowDownloads(true)
                    .addFeatures(ServerFeature.SERVER_FEATURE_SYNC)))
            assertFalse(RemoteRepository.syncing.value.supported)
            receive(message(MsgType.INFO).setResponseClementineInfo(
                ResponseClementineInfo.newBuilder().setVersion("1.4").setServerId("abc").setAllowDownloads(true)))
            assertFalse(RemoteRepository.syncing.value.supported)
        } finally {
            collecting.cancel()
        }
    }
}
