/* This file is part of the Android Clementine Remote.
 * Copyright (C) 2013, Andreas Muttscheller <asfa194@gmail.com>
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
*/

package de.qspool.clementineremote.backend.downloader;

import android.net.Uri;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import de.qspool.clementineremote.App;
import de.qspool.clementineremote.backend.ClementinePlayerConnection;
import de.qspool.clementineremote.backend.ClementineSimpleConnection;
import de.qspool.clementineremote.backend.elements.DownloaderResult;
import de.qspool.clementineremote.backend.elements.DownloaderResult.DownloadResult;
import de.qspool.clementineremote.backend.pb.ClementineMessage;
import de.qspool.clementineremote.backend.pb.ClementineMessage.ErrorMessage;
import de.qspool.clementineremote.backend.pb.ClementineMessageFactory;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.DownloadItem;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.MsgType;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseDownloadTotalSize;
import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseSongFileChunk;
import de.qspool.clementineremote.backend.player.MyPlaylist;
import de.qspool.clementineremote.backend.player.MySong;
import de.qspool.clementineremote.utils.DownloadSpeedCalculator;
import de.qspool.clementineremote.utils.IDownloadCalculatorSource;
import de.qspool.clementineremote.backend.BackgroundTask;
import de.qspool.clementineremote.utils.Utilities;

public class ClementineSongDownloader extends
        BackgroundTask<ClementineMessage, DownloadStatus, DownloaderResult> {

    private static final int READ_TIMEOUT_MS = 3000;

    private static final long IDLE_TIMEOUT_MS = 120_000L;

    public static class DownloadedSong {
        public MySong song;
        public Uri uri;

        public DownloadedSong(MySong song, Uri uri) {
            this.song = song;
            this.uri = uri;
        }
    }

    private int mId;

    private SongDownloaderListener mSongDownloaderListener;

    private DownloadStatus mDownloadStatus;

    private DownloaderResult mDownloaderResult;

    private ClementineSimpleConnection mClient = new ClementineSimpleConnection();

    private DownloadStorage mStorage;

    private String mPlaylistName;

    private DownloadNetwork mNetwork = DownloadNetwork.ANY;

    private boolean mIsPlaylist = false;

    private boolean mCreatePlaylistDir = false;

    private boolean mCreateArtistDir = false;

    private boolean mCreateAlbumDir = false;

    private boolean mOverrideExistingFiles = false;

    private DownloadItem mItem;

    /**
     * Added to on the download's thread while the Downloads tab reads it on the main thread, so
     * the methods that touch it are synchronized.
     */
    private final List<DownloadedSong> mDownloadedSongs = new ArrayList<>();

    /** In bytes. Set on the download's thread while the Downloads tab reads it on the main thread. */
    private final AtomicLong mTotalFileSize = new AtomicLong();

    /** In bytes. Added to on the download's thread while the Downloads tab reads it. */
    private final AtomicLong mTotalDownloaded = new AtomicLong();

    /** Made once connected, on the download's thread; until then, there's no speed. */
    private volatile DownloadSpeedCalculator mDownloadSpeed;

    public ClementineSongDownloader() {
        mDownloadStatus = new DownloadStatus(mId).setState(
                DownloadStatus.DownloaderState.IDLE);
    }

    public void startDownload(ClementineMessage message) {
        if (mSongDownloaderListener == null) {
            throw new IllegalStateException("No listener defined!");
        }
        mItem = message.getMessage().getRequestDownloadSongs().getDownloadItem();

        execute(message);
    }

    @Override
    protected DownloaderResult doInBackground(ClementineMessage message) {
        publishProgress(new DownloadStatus(mId).setState(
                DownloadStatus.DownloaderState.IDLE));

        if (!mNetwork.allowsCurrentNetwork(App.getApp())) {
            return new DownloaderResult(mId, DownloaderResult.DownloadResult.NETWORK_NOT_ALLOWED);
        }

        // First create a connection
        if (!connect()) {
            return new DownloaderResult(mId, DownloaderResult.DownloadResult.CONNECTION_ERROR);
        }

        mDownloadSpeed = new DownloadSpeedCalculator(new IDownloadCalculatorSource() {
            @Override
            public long getBytesTotalDownloaded() {
                return getTotalDownloaded();
            }
        });

        // Start the download
        return startDownloading(message);
    }

    @Override
    protected void onProgressUpdate(DownloadStatus progress) {
        mDownloadStatus = progress;
        mSongDownloaderListener.onProgress(mDownloadStatus);
    }

    @Override
    protected void onCancelRequested() {
        // Socket.connect() ignores Thread.interrupt(); close an in-flight handshake socket immediately.
        mClient.abortConnecting();
    }

    @Override
    protected void onCancelled(DownloaderResult result) {
        // Preserve an explicit failure result (e.g., NOT_MOUNTED) if it raced with cancellation.
        DownloaderResult cancelled = (result != null && result.getResult() != DownloadResult.SUCCESSFUL)
                ? result
                : new DownloaderResult(mId, DownloadResult.CANCELLED);
        onPostExecute(cancelled);
    }

    @Override
    protected void onPostExecute(DownloaderResult result) {
        mDownloaderResult = result;
        mDownloadStatus.setState(DownloadStatus.DownloaderState.FINISHED)
                       .setProgress(100);
        mSongDownloaderListener.onDownloadResult(result);
    }

    /**
     * Connect to Clementine
     *
     * @return true if the connection was established, false if not
     */
    private boolean connect() {
        // Global connection may have been torn down between queueing and running the task.
        ClementinePlayerConnection connection = App.ClementineConnection;
        ClementineMessage connectMessage = connection != null ? connection.getRequestConnect() : null;
        if (connectMessage == null || connectMessage.isErrorMessage()) {
            return false;
        }
        int authCode = connectMessage.getMessage().getRequestConnect().getAuthCode();

        return mClient.createConnection(
                ClementineMessageFactory.buildConnectMessage(
                        connectMessage.getIp(),
                        connectMessage.getPort(),
                        authCode,
                        false,
                        true)
        );
    }

    /**
     * Start the Download
     */
    private DownloaderResult startDownloading(ClementineMessage clementineMessage) {
        DownloaderResult result = new DownloaderResult(mId, DownloadResult.SUCCESSFUL);

        DownloadStorage.PendingSong pending = null;
        MySong currentSong = new MySong();
        long pendingWritten = 0;
        long pendingExpectedSize = 0;
        long lastActivityMs = System.currentTimeMillis();

        // Do we have a playlist?
        checkIsPlaylist(clementineMessage);

        try {
            // Now request the songs
            if (!mClient.sendRequest(clementineMessage)) {
                return new DownloaderResult(mId, DownloadResult.CONNECTION_ERROR);
            }

            while (true) {
                // Check if the user canceled the process
                if (isCancelled()) {
                    result = new DownloaderResult(mId, DownloadResult.CANCELLED);
                    break;
                }

                // Read raw frames (without mutating global player state) using a finite timeout so
                // cancellation unblocks promptly while allowing IDLE_TIMEOUT_MS for transcoding/stalls.
                ClementineMessage message = mClient.readRawProtoc(READ_TIMEOUT_MS);

                // Check if an error occurred
                if (message.isErrorMessage()) {
                    if (message.getErrorMessage() == ErrorMessage.TIMEOUT) {
                        if ((System.currentTimeMillis() - lastActivityMs) >= IDLE_TIMEOUT_MS) {
                            result = new DownloaderResult(mId, DownloadResult.CONNECTION_ERROR);
                            break;
                        }
                        continue;
                    }
                    result = new DownloaderResult(mId, DownloadResult.CONNECTION_ERROR);
                    break;
                }
                lastActivityMs = System.currentTimeMillis();

                // Is the download forbidden?
                if (message.getMessageType() == MsgType.DISCONNECT) {
                    result = new DownloaderResult(mId, message);
                    break;
                }

                // Download finished?
                if (message.getMessageType() == MsgType.DOWNLOAD_QUEUE_EMPTY) {
                    // Older Desktop versions can send chunk_count off by one on 100 KB multiples,
                    // leaving pending open at queue end; commit iff all expected bytes arrived.
                    if (pending != null) {
                        if (pendingExpectedSize > 0 && pendingWritten == pendingExpectedSize) {
                            try {
                                addDownloadedSong(new DownloadedSong(currentSong, pending.commit()));
                            } catch (IOException | RuntimeException e) {
                                result = new DownloaderResult(mId, DownloadResult.NOT_MOUNTED);
                                pending.abort();
                            }
                        } else {
                            pending.abort();
                        }
                        pending = null;
                        pendingWritten = 0;
                        pendingExpectedSize = 0;
                    }
                    break;
                }

                // Total file size
                if (message.getMessageType() == MsgType.DOWNLOAD_TOTAL_SIZE) {
                    mTotalFileSize.set(totalBytes(message.getMessage().getResponseDownloadTotalSize()));
                    continue;
                }

                // Transcoding files?
                if (message.getMessageType() == MsgType.TRANSCODING_FILES) {
                    parseTranscodingMessage(message);
                    continue;
                }

                // Ignore other elements!
                if (message.getMessageType() != MsgType.SONG_FILE_CHUNK) {
                    continue;
                }

                ResponseSongFileChunk chunk = message.getMessage().getResponseSongFileChunk();

                // If we received chunk no 0, then we have to decide whether to
                // accept the song offered or not
                if (chunk.getChunkNumber() == 0) {
                    // Same 100 KB chunk_count off-by-one guard across consecutive songs: finalize or
                    // abort the previous song before opening the next offer so chunks don't mix.
                    if (pending != null) {
                        boolean commitFailed = false;
                        if (pendingExpectedSize > 0 && pendingWritten == pendingExpectedSize) {
                            try {
                                addDownloadedSong(new DownloadedSong(currentSong, pending.commit()));
                            } catch (IOException | RuntimeException e) {
                                result = new DownloaderResult(mId, DownloadResult.NOT_MOUNTED);
                                pending.abort();
                                commitFailed = true;
                            }
                        } else {
                            pending.abort();
                        }
                        pending = null;
                        pendingWritten = 0;
                        pendingExpectedSize = 0;
                        if (commitFailed) {
                            break;
                        }
                    }

                    currentSong = MySong.fromProtocolBuffer(chunk.getSongMetadata());
                    boolean accepted = processSongOffer(currentSong, chunk);

                    // If we don't accept the file, add the size so the DownloadManager can show it correctly
                    if (!accepted) {
                        mTotalDownloaded.addAndGet(chunk.getSize());
                        updateProgress(chunk, currentSong);
                    }

                    continue;
                }

                try {
                    // Chunk 1 carries the actual metadata/filename after any lossless transcoding (X-08).
                    if (chunk.getChunkNumber() == 1 && chunk.hasSongMetadata()) {
                        currentSong = MySong.fromProtocolBuffer(chunk.getSongMetadata());
                    }

                    // Check if we need to create a new file
                    if (pending == null) {
                        // Check if we have enough free space where the song goes
                        long freeSpace = mStorage.freeSpace();
                        if (freeSpace >= 0 && chunk.getSize() > freeSpace) {
                            result = new DownloaderResult(mId, DownloadResult.INSUFFIANT_SPACE);
                            break;
                        }

                        // This replaces an existing song. processSongOffer() only accepted the
                        // song if there is none, or the user wants to override it and it differs.
                        pending = mStorage.create(buildRelativeDir(chunk), buildFileName(chunk));
                        pendingWritten = 0;
                        pendingExpectedSize = chunk.getSize();
                    }

                    chunk.getData().writeTo(pending.getOutputStream());

                    int bytesWritten = chunk.getData().size();
                    pendingWritten += bytesWritten;
                    mTotalDownloaded.addAndGet(bytesWritten);

                    // Have we downloaded all chunks?
                    if (chunk.getChunkCount() == chunk.getChunkNumber()) {
                        addDownloadedSong(new DownloadedSong(currentSong, pending.commit()));
                        pending = null;
                        pendingWritten = 0;
                        pendingExpectedSize = 0;
                    }

                    // Update notification
                    updateProgress(chunk, currentSong);
                } catch (IOException | RuntimeException e) {
                    // MediaStore reports some failures, such as a full or missing volume, as
                    // runtime exceptions.
                    result = new DownloaderResult(mId, DownloaderResult.DownloadResult.NOT_MOUNTED);
                    break;
                }

            }
        } finally {
            // Delete an incomplete song
            if (pending != null) {
                pending.abort();
            }

            // Disconnect at the end
            mClient.disconnect(ClementineMessage.getMessage(MsgType.DISCONNECT));
        }

        return result;
    }

    private void parseTranscodingMessage(ClementineMessage message) {
        ClementineRemoteProtocolBuffer.ResponseTranscoderStatus status = message.getMessage()
                .getResponseTranscoderStatus();

        publishProgress(new DownloadStatus(mId)
                .setState(DownloadStatus.DownloaderState.TRANSCODING)
                .setTranscodingTotal(status.getTotal())
                .setTranscodingFinished(status.getProcessed()));
    }

    private void checkIsPlaylist(ClementineMessage clementineMessage) {
        mIsPlaylist = (clementineMessage.getMessage().getRequestDownloadSongs().getDownloadItem()
                == DownloadItem.APlaylist);
        if (mIsPlaylist) {
            int id = clementineMessage.getMessage().getRequestDownloadSongs().getPlaylistId();
            MyPlaylist playlist = App.Clementine.getPlaylistManager().getPlaylist(id);
            mPlaylistName = playlist != null ? playlist.getName() : "";
        }
    }

    /**
     * This method checks if the offered file exists and sends a response to Clementine:
     * see {@link #shouldDownload}.
     *
     * @param chunk The chunk with the metadata
     * @return a boolean indicating if the song will be sent or not
     */
    private boolean processSongOffer(MySong song, ResponseSongFileChunk chunk) {
        SavedSong existing;
        try {
            existing = mStorage.find(buildRelativeDir(chunk), buildFileName(chunk));
        } catch (IOException | RuntimeException e) {
            existing = null;
        }
        boolean accept = shouldDownload(existing, chunk.getSize(), mOverrideExistingFiles);

        mClient.sendRequest(ClementineMessageFactory.buildSongOfferResponse(accept));

        // A refused song is listed with the downloaded ones, as it is already here. An
        // accepted one is listed once it is saved.
        if (!accept && existing != null) {
            addDownloadedSong(new DownloadedSong(song, existing.uri));
        }

        return accept;
    }

    /**
     * Whether to download an offered song: if it isn't saved yet, or if the user wants
     * existing files overridden and the one saved isn't the same. The offer only tells the
     * file's size, so a saved song of the same size is taken to be the same: downloading a
     * playlist again then only downloads the songs that are new or changed.
     *
     * @param existing    The song saved under the same name, or null
     * @param offeredSize The size of the file offered, in bytes
     */
    static boolean shouldDownload(@Nullable SavedSong existing, long offeredSize,
            boolean overrideExisting) {
        if (existing == null) {
            return true;
        }
        return overrideExisting && existing.size != offeredSize;
    }

    /**
     * Updates the current notification.
     *
     * @param chunk The current downloaded chunk
     */
    private void updateProgress(ResponseSongFileChunk chunk, MySong song) {
        double progress = 0;
        if (chunk.getChunkNumber() > 0) {
            progress = (((double) (chunk.getFileNumber() - 1) / (double) chunk.getFileCount())
                    + (((double) chunk.getChunkNumber() / (double) chunk.getChunkCount())
                    / (double) chunk.getFileCount()))
                    * 100;
        }

        publishProgress(new DownloadStatus(mId)
                .setProgress(progress)
                .setSong(song)
                .setCurrentFileIndex(chunk.getFileNumber())
                .setTotalFiles(chunk.getFileCount())
                .setState(DownloadStatus.DownloaderState.DOWNLOADING));
    }

    /**
     * Returns the folder the song is saved in, relative to the download location, such as
     * "Artist/Album/", or "" for the download location itself.
     */
    String buildRelativeDir(ResponseSongFileChunk chunk) {
        StringBuilder sb = new StringBuilder();
        if (mIsPlaylist && mCreatePlaylistDir) {
            appendDir(sb, mPlaylistName);
        }

        if (mCreateArtistDir) {
            String artist = chunk.getSongMetadata().getAlbumartist();
            if (artist.isEmpty()) {
                artist = chunk.getSongMetadata().getArtist();
            }
            appendDir(sb, artist);

            if (mCreateAlbumDir) {
                appendDir(sb, chunk.getSongMetadata().getAlbum());
            }
        }

        return sb.toString();
    }

    private static void appendDir(StringBuilder sb, String name) {
        String dir = safeName(name).trim();
        if (!dir.isEmpty()) {
            sb.append(dir).append('/');
        }
    }

    /** The song's file name, or its title if that leaves nothing. */
    static String buildFileName(ResponseSongFileChunk chunk) {
        String name = safeName(chunk.getSongMetadata().getFilename());
        if (name.isEmpty()) {
            name = safeName(chunk.getSongMetadata().getTitle());
        }
        // safeName() can strip every character (e.g., all-dots/invalid names); never return empty.
        return name.isEmpty() ? "Untitled" : name;
    }

    /**
     * [name] without the characters file names can't have. A name of only dots, such as "..", is
     * dropped too, so no song is saved outside the download location.
     */
    private static String safeName(String name) {
        String safe = Utilities.removeInvalidFileCharacters(name);
        return safe.trim().matches("\\.*") ? "" : safe;
    }

    public DownloadItem getItem() {
        return mItem;
    }

    synchronized void addDownloadedSong(DownloadedSong song) {
        mDownloadedSongs.add(song);
    }

    /** The songs downloaded so far, as an unmodifiable copy. */
    public synchronized List<DownloadedSong> getDownloadedSongs() {
        return Collections.unmodifiableList(new ArrayList<>(mDownloadedSongs));
    }

    /** The size of the whole download, in bytes. */
    static long totalBytes(ResponseDownloadTotalSize totalSize) {
        // Older Clementines only send total_size, which stops at 2 GiB.
        return totalSize.hasTotalSize64() ? totalSize.getTotalSize64() : totalSize.getTotalSize();
    }

    public long getTotalFileSize() {
        return mTotalFileSize.get();
    }

    public long getTotalDownloaded() {
        return mTotalDownloaded.get();
    }

    public int getDownloadSpeedPerSecond() {
        DownloadSpeedCalculator speed = mDownloadSpeed;
        return speed == null ? 0 : speed.getDownloadSpeed();
    }

    public int getId() {
        return mId;
    }

    public void setId(int id) {
        mId = id;
    }

    public void setSongDownloaderListener(SongDownloaderListener songDownloaderListener) {
        mSongDownloaderListener = songDownloaderListener;
    }

    public void setNetwork(DownloadNetwork network) {
        mNetwork = network;
    }

    public void setStorage(DownloadStorage storage) {
        mStorage = storage;
    }

    void setIsPlaylist(boolean isPlaylist, String playlistName) {
        mIsPlaylist = isPlaylist;
        mPlaylistName = playlistName;
    }

    public void setCreatePlaylistDir(boolean createPlaylistDir) {
        mCreatePlaylistDir = createPlaylistDir;
    }

    public void setCreateArtistDir(boolean createArtistDir) {
        mCreateArtistDir = createArtistDir;
    }

    public void setCreateAlbumDir(boolean createAlbumDir) {
        mCreateAlbumDir = createAlbumDir;
    }

    public void setOverrideExistingFiles(boolean overrideExistingFiles) {
        mOverrideExistingFiles = overrideExistingFiles;
    }

    public String getPlaylistName() {
        return mPlaylistName;
    }

    public DownloadStatus getDownloadStatus() {
        return mDownloadStatus;
    }

    public DownloaderResult getDownloaderResult() {
        return mDownloaderResult;
    }
}
