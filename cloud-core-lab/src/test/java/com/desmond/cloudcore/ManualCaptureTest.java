package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAudioRecord;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class ManualCaptureTest {
    private final AtomicInteger read = new AtomicInteger();
    private final AtomicReference<ManualCapture> capture = new AtomicReference<>();
    private final AtomicReference<ManualCapture.Result> result = new AtomicReference<>();

    @Before public void syntheticMicrophone() {
        ShadowAudioRecord.setSource(new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] target, int offset, int size, boolean blocking) {
                assertTrue(blocking);
                int start = read.getAndAdd(size);
                for (int i = 0; i < size; i++) target[offset + i] = sample(start + i);
                return size;
            }
        });
    }

    @After public void clearMicrophone() {
        ShadowAudioRecord.clearSource();
    }

    @Test public void preservesInitialSamplesAndReadsRealTailAfterStop() {
        capture.set(new ManualCapture(() -> {
            assertEquals(3200, read.get());
            capture.get().finishClip();
        }, result::set));
        capture.get().run();
        assertFalse(result.get().failed());
        var timing = result.get().timing();
        assertEquals(ManualCapture.End.COMPLETE, timing.end());
        assertEquals(PcmClip.RATE, timing.reportedRateHz());
        assertTrue(timing.openMs() <= timing.firstReadMs());
        assertTrue(timing.firstReadMs() <= timing.readyMs());
        assertTrue(timing.readyMs() <= timing.elapsedMs());
        assertTrue(timing.stopToEndMs() >= 0);
        try (var clip = result.get().clip()) {
            assertEquals(8000, clip.sampleCount());
            assertEquals(500, result.get().diagnostics().durationMs());
            for (int i = 0; i < clip.sampleCount(); i++) assertEquals(sample(i), clip.sample(i));
        }
    }

    @Test public void hardLimitStopsAtTenSecondsWithoutPadding() {
        capture.set(new ManualCapture(() -> {}, result::set));
        capture.get().run();
        try (var clip = result.get().clip()) {
            assertEquals(160_000, clip.sampleCount());
            assertEquals(160_000, read.get());
            assertEquals(sample(159_999), clip.sample(159_999));
            assertTrue(result.get().diagnostics().reachedLimit());
        }
    }

    @Test public void privacyCancellationDoesNotDeliverTheTailOrAClip() {
        capture.set(new ManualCapture(() -> capture.get().discard(), result::set));
        capture.get().run();
        assertEquals(3200, read.get());
        assertNull(result.get().clip());
        assertNull(result.get().diagnostics());
        assertFalse(result.get().failed());
        assertEquals(ManualCapture.End.CANCELLED, result.get().timing().end());
    }

    @Test public void readFailureAndWatchdogTimeoutAreDistinctFromSilentValidPcm() {
        ShadowAudioRecord.setSource(new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] target, int offset, int size, boolean blocking) {
                return android.media.AudioRecord.ERROR_DEAD_OBJECT;
            }
        });
        new ManualCapture(() -> fail("A failed read cannot signal readiness"), result::set).run();
        assertNull(result.get().clip());
        assertEquals(ManualCapture.End.READ_ERROR, result.get().timing().end());
        assertEquals(-1, result.get().timing().firstReadMs());

        var timedOut = new ManualCapture(() -> fail("Timeout before opening cannot signal readiness"), result::set);
        timedOut.timeout();
        timedOut.run();
        assertEquals(ManualCapture.End.TIMEOUT, result.get().timing().end());
        assertNull(result.get().clip());
    }

    private static short sample(int index) {
        return (short) (index % 30723 + 101);
    }
}
