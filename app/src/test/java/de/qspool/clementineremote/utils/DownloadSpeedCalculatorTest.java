package de.qspool.clementineremote.utils;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.concurrent.TimeUnit;

public class DownloadSpeedCalculatorTest {

    /** A download of a big library goes past 2 GiB, the most an int holds. */
    @Test
    public void measuresSpeedPast2GiB() {
        long[] now = {0};
        long[] downloaded = {Integer.MAX_VALUE - 1_000L};
        DownloadSpeedCalculator speed =
                new DownloadSpeedCalculator(() -> downloaded[0], () -> now[0]);

        now[0] += TimeUnit.SECONDS.toNanos(1);
        downloaded[0] += 10_000_000L;
        assertEquals(10_000_000, speed.getDownloadSpeed());
    }
}
