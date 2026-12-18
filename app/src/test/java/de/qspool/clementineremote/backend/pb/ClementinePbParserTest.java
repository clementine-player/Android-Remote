package de.qspool.clementineremote.backend.pb;

import android.os.Handler;
import android.os.Looper;

import com.google.protobuf.ByteString;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import de.qspool.clementineremote.App;
import de.qspool.clementineremote.backend.Clementine;
import de.qspool.clementineremote.backend.ClementinePlayerConnection;
import de.qspool.clementineremote.backend.pb.ClementineMessage.ErrorMessage;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.EngineState;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Message;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Playlist;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Repeat;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RepeatMode;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.RequestSetVolume;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseClementineInfo;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseCurrentMetadata;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponsePlaylists;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponsePlaylistSongs;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.Shuffle;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ShuffleMode;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.SongMetadata;
import de.qspool.clementineremote.backend.player.MySong;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
public class ClementinePbParserTest {

    private ClementinePbParser mParser;

    @Before
    public void setUp() {
        App.Clementine = new Clementine();
        App.ClementineConnection = null;
        mParser = new ClementinePbParser();
    }

    private static Message.Builder message(MsgType type) {
        return ClementineMessage.getMessageBuilder(type);
    }

    private ClementineMessage parse(Message.Builder builder) {
        return mParser.parse(builder.build().toByteArray());
    }

    @Test
    public void rejectsGarbage() {
        ClementineMessage result = mParser.parse(new byte[]{(byte) 0xff, 0x01, 0x02});
        assertTrue(result.isErrorMessage());
        assertEquals(ErrorMessage.INVALID_DATA, result.getErrorMessage());
    }

    @Test
    public void rejectsClementineOlderThan13() {
        Message.Builder msg = message(MsgType.PLAY)
                .setVersion(ClementinePbParser.OLDEST_SERVER_VERSION - 1);
        assertEquals(ErrorMessage.OLD_PROTO, parse(msg).getErrorMessage());
        assertEquals(ErrorMessage.OLD_PROTO, parse(message(MsgType.PLAY).clearVersion()).getErrorMessage());
    }

    @Test
    public void acceptsEveryClementineSince13() {
        // Clementine 1.3 and 1.4 send 21, and newer ones more. The proto's default goes up when
        // it's updated from a newer Clementine, and that mustn't turn released ones away.
        assertEquals(21, ClementinePbParser.OLDEST_SERVER_VERSION);
        for (int version : new int[]{21, 23, 24, 1000}) {
            App.Clementine.setState(Clementine.State.STOP);
            ClementineMessage result = parse(message(MsgType.PLAY).setVersion(version));
            assertFalse("version " + version, result.isErrorMessage());
            assertEquals("version " + version, Clementine.State.PLAY, App.Clementine.getState());
        }
    }

    @Test
    public void info() {
        Message.Builder msg = message(MsgType.INFO).setResponseClementineInfo(
                ResponseClementineInfo.newBuilder()
                        .setVersion("Clementine 1.4.1")
                        .setState(EngineState.Playing));

        ClementineMessage result = parse(msg);

        assertFalse(result.isErrorMessage());
        assertEquals(MsgType.INFO, result.getMessageType());
        assertEquals("Clementine 1.4.1", App.Clementine.getVersion());
        assertEquals(Clementine.State.PLAY, App.Clementine.getState());
    }

    @Test
    public void currentMetainfo() {
        Message.Builder msg = message(MsgType.CURRENT_METAINFO).setResponseCurrentMetadata(
                ResponseCurrentMetadata.newBuilder().setSongMetadata(SongMetadata.newBuilder()
                        .setId(11)
                        .setTitle("Title")
                        .setArtist("Artist")
                        .setAlbum("Album")
                        .setLength(180)
                        .setArt(ByteString.EMPTY)));

        parse(msg);

        MySong song = App.Clementine.getCurrentSong();
        assertEquals(11, song.getId());
        assertEquals("Title", song.getTitle());
        assertEquals("Artist", song.getArtist());
        assertEquals("Album", song.getAlbum());
        assertEquals(180, song.getLength());
        assertEquals(0, App.Clementine.getSongPosition());
    }

    @Test
    public void playPauseStop() {
        parse(message(MsgType.PLAY));
        assertEquals(Clementine.State.PLAY, App.Clementine.getState());
        parse(message(MsgType.PAUSE));
        assertEquals(Clementine.State.PAUSE, App.Clementine.getState());
        parse(message(MsgType.STOP));
        assertEquals(Clementine.State.STOP, App.Clementine.getState());
    }

    @Test
    public void volume() {
        parse(message(MsgType.SET_VOLUME)
                .setRequestSetVolume(RequestSetVolume.newBuilder().setVolume(33)));
        assertEquals(33, App.Clementine.getVolume());
    }

    @Test
    public void repeatAndShuffle() {
        parse(message(MsgType.REPEAT)
                .setRepeat(Repeat.newBuilder().setRepeatMode(RepeatMode.Repeat_Album)));
        assertEquals(Clementine.RepeatMode.ALBUM, App.Clementine.getRepeatMode());

        parse(message(MsgType.SHUFFLE)
                .setShuffle(Shuffle.newBuilder().setShuffleMode(ShuffleMode.Shuffle_Albums)));
        assertEquals(Clementine.ShuffleMode.ALBUMS, App.Clementine.getShuffleMode());
    }

    @Test
    public void playlists() {
        parse(message(MsgType.PLAYLISTS).setResponsePlaylists(ResponsePlaylists.newBuilder()
                .addPlaylist(Playlist.newBuilder().setId(1).setName("One").setItemCount(3))
                .addPlaylist(Playlist.newBuilder().setId(2).setName("Two").setActive(true))));

        assertEquals(2, App.Clementine.getPlaylistManager().getAllPlaylists().size());
        assertEquals("One", App.Clementine.getPlaylistManager().getPlaylist(1).getName());
        assertEquals(2, App.Clementine.getPlaylistManager().getActivePlaylistId());
    }

    /**
     * Clementine sends a song it can't read (a missing file, say) with no fields set, so with
     * index 0. Its place in the list is its index in the playlist.
     */
    @Test
    public void playlistSongsAreNumberedByTheirPlace() {
        parse(message(MsgType.PLAYLISTS).setResponsePlaylists(ResponsePlaylists.newBuilder()
                .addPlaylist(Playlist.newBuilder().setId(1).setName("One"))));
        parse(message(MsgType.PLAYLIST_SONGS).setResponsePlaylistSongs(ResponsePlaylistSongs.newBuilder()
                .setRequestedPlaylist(Playlist.newBuilder().setId(1))
                .addSongs(SongMetadata.newBuilder().setIndex(0).setTitle("First"))
                .addSongs(SongMetadata.getDefaultInstance())
                .addSongs(SongMetadata.newBuilder().setIndex(2).setTitle("Third"))
                .addSongs(SongMetadata.getDefaultInstance())));

        List<MySong> songs = App.Clementine.getPlaylistManager().getPlaylist(1).getPlaylistSongs();
        List<Integer> indexes = new ArrayList<>();
        for (MySong song : songs) {
            indexes.add(song.getIndex());
        }
        assertEquals(Arrays.asList(0, 1, 2, 3), indexes);
        assertEquals("Third", songs.get(2).getTitle());
    }

    @Test
    public void keepAliveWithoutConnection() {
        assertEquals(MsgType.KEEP_ALIVE, parse(message(MsgType.KEEP_ALIVE)).getMessageType());
    }

    @Test
    public void factoryShuffleAndRepeatFollowPlayerState() throws Exception {
        App.Clementine.setShuffleMode(Clementine.ShuffleMode.INSIDE_ALBUM);
        App.Clementine.setRepeatMode(Clementine.RepeatMode.TRACK);

        Message shuffle = Message.parseFrom(
                ClementineMessageFactory.buildShuffle().getMessage().toByteArray());
        Message repeat = Message.parseFrom(
                ClementineMessageFactory.buildRepeat().getMessage().toByteArray());

        assertEquals(ShuffleMode.Shuffle_InsideAlbum, shuffle.getShuffle().getShuffleMode());
        assertEquals(RepeatMode.Repeat_Track, repeat.getRepeat().getRepeatMode());
    }

    @Test
    public void repeatOneByOneAndIntroRoundTrip() throws Exception {
        parse(message(MsgType.REPEAT)
                .setRepeat(Repeat.newBuilder().setRepeatMode(RepeatMode.Repeat_OneByOne)));
        assertEquals(Clementine.RepeatMode.ONE_BY_ONE, App.Clementine.getRepeatMode());
        Message oneByOne = Message.parseFrom(
                ClementineMessageFactory.buildRepeat().getMessage().toByteArray());
        assertEquals(RepeatMode.Repeat_OneByOne, oneByOne.getRepeat().getRepeatMode());

        parse(message(MsgType.REPEAT)
                .setRepeat(Repeat.newBuilder().setRepeatMode(RepeatMode.Repeat_Intro)));
        assertEquals(Clementine.RepeatMode.INTRO, App.Clementine.getRepeatMode());
        Message intro = Message.parseFrom(
                ClementineMessageFactory.buildRepeat().getMessage().toByteArray());
        assertEquals(RepeatMode.Repeat_Intro, intro.getRepeat().getRepeatMode());
    }

    @Test
    public void playlistsPreserveCachedSongsForUnchangedNonActivePlaylists() {
        parse(message(MsgType.PLAYLISTS).setResponsePlaylists(ResponsePlaylists.newBuilder()
                .addPlaylist(Playlist.newBuilder().setId(1).setName("One").setItemCount(2))
                .addPlaylist(Playlist.newBuilder().setId(2).setName("Two").setItemCount(1).setActive(true))));
        List<MySong> cachedOne = Arrays.asList(new MySong(), new MySong());
        List<MySong> cachedTwo = Arrays.asList(new MySong());
        App.Clementine.getPlaylistManager().playlistSongsDownloaded(1, cachedOne);
        App.Clementine.getPlaylistManager().playlistSongsDownloaded(2, cachedTwo);

        parse(message(MsgType.PLAYLISTS).setResponsePlaylists(ResponsePlaylists.newBuilder()
                .addPlaylist(Playlist.newBuilder().setId(1).setName("One").setItemCount(2))
                .addPlaylist(Playlist.newBuilder().setId(2).setName("Two").setItemCount(1).setActive(true))));

        assertEquals(2, App.Clementine.getPlaylistManager().getPlaylist(1).getPlaylistSongs().size());
        // Active playlist must drop cached songs so fresh PLAYLIST_SONGS repopulate even when length matches.
        assertEquals(0, App.Clementine.getPlaylistManager().getPlaylist(2).getPlaylistSongs().size());
    }

    @Test
    public void clearPlaylistUsesClearFlagOnClementine14Plus() {
        final List<Message> sent = new ArrayList<>();
        ClementinePlayerConnection previousConnection = App.ClementineConnection;
        ClementinePlayerConnection connection = new ClementinePlayerConnection();
        // Constructed on the test thread so mHandler dispatches on main looper.
        connection.mHandler = new de.qspool.clementineremote.backend.ClementineConnectionHandler(connection) {
            @Override
            public void handleMessage(android.os.Message msg) {
                if (msg.obj instanceof ClementineMessage) {
                    sent.add(((ClementineMessage) msg.obj).getMessage());
                }
            }
        };
        App.ClementineConnection = connection;
        try {
            parse(message(MsgType.PLAYLISTS).setResponsePlaylists(ResponsePlaylists.newBuilder()
                    .addPlaylist(Playlist.newBuilder().setId(1).setName("One").setItemCount(1).setActive(true))));
            MySong song = new MySong();
            song.setIndex(0);
            App.Clementine.getPlaylistManager().playlistSongsDownloaded(1, Arrays.asList(song));

            App.Clementine.setVersion("Clementine 1.4.0rc2");
            App.Clementine.getPlaylistManager().clearPlaylist(1);
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(MsgType.UPDATE_PLAYLIST, sent.get(0).getType());
            assertTrue(sent.get(0).getRequestUpdatePlaylist().getClearPlaylist());

            sent.clear();
            App.Clementine.getPlaylistManager().playlistSongsDownloaded(1, Arrays.asList(song));
            App.Clementine.setVersion("Clementine 1.3.1");
            App.Clementine.getPlaylistManager().clearPlaylist(1);
            org.robolectric.Shadows.shadowOf(Looper.getMainLooper()).idle();
            assertEquals(MsgType.REMOVE_SONGS, sent.get(0).getType());
        } finally {
            App.ClementineConnection = previousConnection;
        }
    }
}
