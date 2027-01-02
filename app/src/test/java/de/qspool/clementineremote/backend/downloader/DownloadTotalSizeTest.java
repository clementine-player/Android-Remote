package de.qspool.clementineremote.backend.downloader;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import de.qspool.clementineremote.backend.pb.ClementineRemoteProtocolBuffer.ResponseDownloadTotalSize;

/** The size of a whole download, as Clementine tells it before the first song. */
public class DownloadTotalSizeTest {

    private static final long SIZE_3_7_GIB = 3_972_844_748L;

    @Test
    public void readsTheSizeOfADownloadOver2GiB() {
        ResponseDownloadTotalSize totalSize = ResponseDownloadTotalSize.newBuilder()
                .setTotalSize(Integer.MAX_VALUE)
                .setTotalSize64(SIZE_3_7_GIB)
                .build();
        assertEquals(SIZE_3_7_GIB, ClementineSongDownloader.totalBytes(totalSize));
    }

    /** Older Clementines don't send total_size_64. */
    @Test
    public void readsTheSizeFromAnOlderClementine() {
        ResponseDownloadTotalSize totalSize = ResponseDownloadTotalSize.newBuilder()
                .setTotalSize(1_000_000)
                .build();
        assertEquals(1_000_000L, ClementineSongDownloader.totalBytes(totalSize));
    }
}
