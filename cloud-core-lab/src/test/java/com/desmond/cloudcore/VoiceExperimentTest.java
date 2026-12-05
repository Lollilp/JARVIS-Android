package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class VoiceExperimentTest {
    @Test public void normalizationIncreasesQuietSpeechAndKeepsSilenceAndPeakBounded() {
        try (var quiet = clip(600, false); var normalized = PcmPreparation.apply(quiet, PcmPreparation.Profile.NORMALIZE);
             var loud = clip(32_000, false); var limited = PcmPreparation.apply(loud, PcmPreparation.Profile.NORMALIZE);
             var silence = clip(0, false); var silent = PcmPreparation.apply(silence, PcmPreparation.Profile.NORMALIZE)) {
            assertEquals(quiet.sampleCount(), normalized.sampleCount());
            assertEquals(600, PcmDiagnostics.measure(quiet).peak());
            assertEquals(1800, PcmDiagnostics.measure(normalized).peak());
            assertTrue(PcmDiagnostics.measure(limited).peak() <= 29_490);
            assertEquals(0, PcmDiagnostics.measure(silent).peak());
        }
    }

    @Test public void denoisingReducesLowEnergyBackgroundAndPreservesSignalInterval() {
        try (var original = clip(7000, true); var denoised = PcmPreparation.apply(original, PcmPreparation.Profile.REDUCE_NOISE)) {
            assertEquals(original.sampleCount(), denoised.sampleCount());
            assertTrue(Math.abs(denoised.sample(1201)) < Math.abs(original.sample(1201)));
            assertTrue(Math.abs(denoised.sample(4801)) > Math.abs(original.sample(4801)) * 0.8);
            assertTrue(PcmDiagnostics.measure(denoised).signalEndMs() >= 400);
        }
    }

    @Test public void comparesOneRecordingAndNeverUsesALowerHypothesisAsTheResult() {
        var original = clip(1000, false);
        var seen = new ArrayList<PcmClip>();
        var results = new ArrayList<VoiceExperiment.Observation>();
        VoiceExperiment.run(VoiceExperiment.Selection.PCM_AND_NBEST, LabScore.Scenario.INBOX, original,
                (pcm, nbest) -> {
                    seen.add(pcm);
                    assertEquals(original.length, pcm.length);
                    if (nbest) {
                        assertSame(original, pcm);
                        return new VoskAlternatives.Decoded("Дарвис, сообщения", List.of("Джарвис, сообщения"));
                    }
                    return new VoskAlternatives.Decoded("Джарвис, сообщение", List.of());
                }, EngineTestLibrary.ENGINE, 85, () -> false, results::add);
        assertEquals(4, results.size());
        assertSame(original, seen.get(0));
        assertSame(original, seen.get(3));
        assertNotSame(original, seen.get(1));
        assertNotSame(original, seen.get(2));
        assertEquals(VoiceExperiment.Lane.PAIRED_ORIGINAL, results.get(0).lane());
        var nbest = results.get(3);
        assertTrue(nbest.lowerNameOnly());
        assertTrue(nbest.lowerCommand());
        assertEquals(IntentEngine.Intent.NONE, nbest.result().intents()[1].decision().intent());
        for (var used : seen) assertErased(used);
    }

    @Test public void cancellationStopsFurtherLanesAndWipesOwnedBuffers() {
        var original = clip(1000, false);
        var seen = new ArrayList<PcmClip>();
        var results = new ArrayList<VoiceExperiment.Observation>();
        var cancelled = new AtomicBoolean();
        VoiceExperiment.run(VoiceExperiment.Selection.PCM_AND_NBEST, LabScore.Scenario.INBOX, original,
                (pcm, nbest) -> {
                    seen.add(pcm);
                    if (seen.size() == 2) cancelled.set(true);
                    return new VoskAlternatives.Decoded("", List.of());
                }, EngineTestLibrary.ENGINE, 85, cancelled::get, results::add);
        assertEquals(1, results.size());
        assertEquals(2, seen.size());
        for (var used : seen) assertErased(used);
    }

    private static void assertErased(PcmClip used) {
        byte[] bytes = new byte[used.length];
        used.copyChunk(0, bytes);
        assertArrayEquals(new byte[bytes.length], bytes);
    }

    private static PcmClip clip(int amplitude, boolean stationaryNoise) {
        var bytes = ByteBuffer.allocate(16_000).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < bytes.capacity() / 2; i++) {
            int gain = stationaryNoise && (i < 3200 || i >= 6400) ? 350 : amplitude;
            bytes.putShort((short) (i % 2 == 0 ? gain : -gain));
        }
        return new PcmClip(bytes.array(), bytes.capacity());
    }
}
