package com.desmond.cloudcore;

import java.util.EnumMap;

/** In-memory counters derived from recordings and recognition, with no content. */
final class VoiceMetrics {
    static final class Duration {
        long count, totalMs, maxMs;

        void add(long ms) {
            if (ms < 0) return;
            count++;
            totalMs += ms;
            maxMs = Math.max(maxMs, ms);
        }
    }

    static final class Mic {
        final EnumMap<ManualCapture.End, Long> endings = new EnumMap<>(ManualCapture.End.class);
        final Duration open = new Duration(), firstRead = new Duration(), ready = new Duration();
        final Duration readyUiQueue = new Duration(), stopToEnd = new Duration(), elapsed = new Duration();
        final Signal signal = new Signal();
        long recordings, bufferFramesMax;
        int reportedRateHz;

        void add(ManualCapture.Timing timing, long readyUiQueueMs, PcmDiagnostics pcm) {
            recordings++;
            if (pcm != null) signal.add(pcm);
            endings.merge(timing.end(), 1L, Long::sum);
            open.add(timing.openMs());
            firstRead.add(timing.firstReadMs());
            ready.add(timing.readyMs());
            readyUiQueue.add(readyUiQueueMs);
            stopToEnd.add(timing.stopToEndMs());
            elapsed.add(timing.elapsedMs());
            if (timing.reportedRateHz() > 0) reportedRateHz = timing.reportedRateHz();
            bufferFramesMax = Math.max(bufferFramesMax, timing.bufferFrames());
        }
    }

    static final class Signal {
        long clips, durationMs, samples, zeroSamples, clippedSamples, clippedClips, peakMax;
        long totalWindows, activeWindows, noActivity, nearStart, nearEnd, atCap;
        long rmsFinite, rmsTenthsTotal;

        void add(PcmDiagnostics pcm) {
            clips++;
            durationMs += pcm.durationMs();
            samples += pcm.samples();
            zeroSamples += pcm.zeroSamples();
            clippedSamples += pcm.clippedSamples();
            if (pcm.clippedSamples() != 0) clippedClips++;
            peakMax = Math.max(peakMax, pcm.peak());
            totalWindows += pcm.totalWindows();
            activeWindows += pcm.activeWindows();
            if (Double.isFinite(pcm.rmsDbfs())) {
                rmsFinite++;
                rmsTenthsTotal += Math.round(10 * pcm.rmsDbfs());
            }
            if (!pcm.hasSignal()) noActivity++;
            else {
                if (pcm.signalStartMs() < PcmDiagnostics.EDGE_MARGIN_MS) nearStart++;
                if (pcm.durationMs() - pcm.signalEndMs() < PcmDiagnostics.EDGE_MARGIN_MS) nearEnd++;
            }
            if (pcm.reachedLimit()) atCap++;
        }
    }

    static final class Pair {
        long completed, failed, wordErrorsImproved, wordErrorsTied, wordErrorsWorse, wordErrorDelta;
        long firstNameGained, firstNameLost, decisionChanged, acceptGained, acceptLost, decodeMsDelta;

        void add(VoiceExperiment.Observation baseline, VoiceExperiment.Observation candidate) {
            var raw = baseline.result();
            var variant = candidate.result();
            if (raw.error() != null || variant.error() != null) {
                failed++;
                return;
            }
            completed++;
            int delta = variant.recognition().score().errors() - raw.recognition().score().errors();
            wordErrorDelta += delta;
            if (delta < 0) wordErrorsImproved++;
            else if (delta > 0) wordErrorsWorse++;
            else wordErrorsTied++;
            decodeMsDelta += variant.totalMs() - raw.totalMs();
            boolean nameBefore = LabScore.startsWithExactName(raw.recognition().normalized());
            boolean nameAfter = LabScore.startsWithExactName(variant.recognition().normalized());
            if (nameBefore && !nameAfter) firstNameLost++;
            if (!nameBefore && nameAfter) firstNameGained++;
            var before = baseline.hybrid();
            var after = candidate.hybrid();
            if (before.disposition() != after.disposition() || !before.intent().equals(after.intent())) decisionChanged++;
            boolean acceptedBefore = before.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT;
            boolean acceptedAfter = after.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT;
            if (acceptedBefore && !acceptedAfter) acceptLost++;
            if (!acceptedBefore && acceptedAfter) acceptGained++;
        }
    }
}
