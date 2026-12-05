package com.desmond.voicecore;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import org.junit.Test;
import static org.junit.Assert.*;

public class CoreTest {
    @Test public void ringWrapsAndClears() {
        var ring = new PcmRing(3);
        for (short i = 1; i <= 6; ++i) ring.append(i);
        short[] output = new short[3];
        ring.copyTo(output, 0);
        assertArrayEquals(new short[]{4, 5, 6}, output);
        ring.clear();
        assertEquals(0, ring.size());
        ring.append((short) 10);
        ring.copyTo(output, 0);
        assertEquals(10, output[0]);
    }

    @Test public void hitKeepsPrerollAndBoundedTail() {
        var probe = new CommandWindow(3, 2);
        assertNull(probe.accept((short) 1, false));
        assertNull(probe.accept((short) 2, false));
        assertNull(probe.accept((short) 3, true));
        assertNull(probe.accept((short) 4, true));
        assertArrayEquals(new short[]{1, 2, 3, 4, 5}, probe.accept((short) 5, false));
        assertNull(probe.accept((short) 6, true));
        probe.clear();
        assertNull(probe.accept((short) 10, false));
        assertNull(probe.accept((short) 20, true));
        assertNull(probe.accept((short) 30, false));
        assertArrayEquals(new short[]{10, 20, 30, 40}, probe.accept((short) 40, false));
    }

    @Test public void detectorRejectsSilenceEvenAtPermissiveThreshold() throws Exception {
        short[] reference = new short[4000];
        for (int i = 0; i < reference.length; ++i) reference[i] = (short) (10000 * Math.sin(0.2 * i));
        var bytes = new ByteArrayOutputStream();
        WakeWordEngine.write(new DataOutputStream(bytes),
                new WakeWordEngine.Template[]{WakeWordEngine.train(reference)}, 4);
        var detector = WakeWordEngine.load(new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())));
        for (int i = 0; i < 16000; ++i) assertFalse(detector.accept((short) 0));
        assertTrue(Float.isInfinite(detector.bestDistance()));
        int hits = 0;
        for (short sample : reference) if (detector.accept(sample)) hits++;
        for (int i = 0; i < 160; ++i) if (detector.accept((short) 0)) hits++;
        assertEquals(1, hits);
        detector.reset();
        assertTrue(Float.isInfinite(detector.bestDistance()));
    }

    @Test(expected = IOException.class) public void invalidModelRejected() throws Exception {
        WakeWordEngine.load(new DataInputStream(new ByteArrayInputStream(new byte[20])));
    }
}
