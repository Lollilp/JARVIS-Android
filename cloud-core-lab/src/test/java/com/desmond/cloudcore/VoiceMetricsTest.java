package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;

public class VoiceMetricsTest {
    @Test public void wordEditBreakdownPreservesWerAndReportsApproximateEndingChanges() {
        assertEquals(new LabScore.Edits(1, 0, 0, 1),
                LabScore.compareText("джарвис сообщения", "джарвис сообщение").edits());
        assertEquals(new LabScore.Edits(0, 1, 0, 0),
                LabScore.compareText("джарвис покажи сообщения", "джарвис сообщения").edits());
        assertEquals(new LabScore.Edits(0, 0, 1, 0),
                LabScore.compareText("джарвис сообщения", "ну джарвис сообщения").edits());
        assertEquals(new LabScore.Edits(1, 0, 0, 0),
                LabScore.compareText("джарвис сообщения", "дарвис сообщения").edits());
        var multiple = LabScore.compareText("джарвис покажи сообщения", "ну джарвис сообщение");
        assertEquals(3, multiple.errors());
    }

    @Test public void signalSummariesCountQuietEdgesWithoutCallingThemSpeech() {
        byte[] pcm = new byte[16_000];
        pcm[6400] = -1;
        pcm[6401] = 127;
        try (var clip = new PcmClip(pcm, pcm.length)) {
            var data = PcmDiagnostics.measure(clip);
            var signal = new VoiceMetrics.Signal();
            signal.add(data);
            assertEquals(8000, signal.samples);
            assertEquals(7999, signal.zeroSamples);
            assertEquals(1, signal.clippedSamples);
            assertEquals(1, signal.clippedClips);
            assertEquals(1, signal.activeWindows);
            assertEquals(25, signal.totalWindows);
            assertEquals(0, signal.nearStart);
            assertEquals(0, signal.nearEnd);
        }
        try (var clip = new PcmClip(new byte[8000], 8000)) {
            var signal = new VoiceMetrics.Signal();
            signal.add(PcmDiagnostics.measure(clip));
            assertEquals(1, signal.noActivity);
            assertEquals(0, signal.rmsFinite);
        }
    }

    @Test public void pairCountsDeclaredGainsAndLossesAndKeepsFailuresSeparate() {
        byte[] pcm = new byte[8000];
        var seen = new ArrayList<VoiceExperiment.Observation>();
        VoiceExperiment.run(VoiceExperiment.Selection.PCM, LabScore.Scenario.INBOX, new PcmClip(pcm, pcm.length),
                (clip, nbest) -> {
                    if (seen.size() == 2) throw new IllegalStateException("simulated decoder error");
                    String text = seen.isEmpty() ? "Дарвис, сообщения" : "Джарвис, сообщения";
                    return new VoskAlternatives.Decoded(text, List.of());
                }, EngineTestLibrary.ENGINE, 85, () -> false, seen::add);
        var pair = new VoiceMetrics.Pair();
        for (var variant : seen.subList(1, seen.size())) pair.add(seen.get(0), variant);
        assertEquals(2, pair.completed);
        assertEquals(1, pair.failed);
        assertEquals(2, pair.wordErrorsImproved);
        assertEquals(-2, pair.wordErrorDelta);
        assertEquals(2, pair.firstNameGained);
        assertEquals(2, pair.acceptGained);
    }
}
