package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.Test;

public class PcmDiagnosticsTest {
    @Test public void silenceHasNoEdgesAndNegativeInfiniteRms() {
        try (var clip = new PcmClip(new byte[PcmClip.MIN_BYTES], PcmClip.MIN_BYTES)) {
            var info = PcmDiagnostics.measure(clip);
            assertEquals(250, info.durationMs());
            assertEquals(4000, info.samples());
            assertEquals(16000, info.sampleRateHz());
            assertEquals(Double.NEGATIVE_INFINITY, info.rmsDbfs(), 0);
            assertEquals(0, info.peak());
            assertEquals(0, info.clippedSamples());
            assertFalse(info.hasSignal());
            assertFalse(info.reachedLimit());
        }
    }

    @Test public void energyWindowsBracketTheSignalWithoutTouchingPcm() {
        var pcm = ByteBuffer.allocate(16_000).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 3200; i < 6400; i++) pcm.putShort(i * 2, (short) (i % 2 == 0 ? 1000 : -1000));
        byte[] expected = pcm.array().clone();
        try (var clip = new PcmClip(pcm.array(), pcm.capacity())) {
            var info = PcmDiagnostics.measure(clip);
            assertEquals(500, info.durationMs());
            assertEquals(200, info.signalStartMs());
            assertEquals(400, info.signalEndMs());
            assertEquals(1000, info.peak());
            assertEquals(20 * Math.log10(Math.sqrt(0.4) * 1000 / 32768), info.rmsDbfs(), 1e-10);
            assertArrayEquals(expected, pcm.array());
        }
    }

    @Test public void signedExtremesAndSignalAtBothEdgesAreReported() {
        var pcm = ByteBuffer.allocate(PcmClip.MAX_BYTES).order(ByteOrder.LITTLE_ENDIAN);
        pcm.putShort(0, Short.MIN_VALUE);
        pcm.putShort(pcm.capacity() - 2, Short.MAX_VALUE);
        try (var clip = new PcmClip(pcm.array(), pcm.capacity())) {
            var info = PcmDiagnostics.measure(clip);
            assertEquals(0, info.signalStartMs());
            assertEquals(10_000, info.signalEndMs());
            assertEquals(32768, info.peak());
            assertEquals(2, info.clippedSamples());
            assertTrue(info.reachedLimit());
        }
    }
}
