package com.desmond.cloudcore;

import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Explicit allowlist of numeric aggregates and fixed, application-defined enum identifiers. */
final class DiagnosticReport {
    static String create(Map<LabScore.Scenario, TrialStats[]> stats, TestSeries series, int fuzzyThreshold,
                         ContextualDialogue.Trace trace, VoiceMetrics.Mic mic, Map<DualAsr.End, Long> dualEndings,
                         RuntimeTelemetry.Report runtime) throws JSONException {
        return create(stats, series, fuzzyThreshold, trace, mic, dualEndings, runtime, null);
    }

    static String create(Map<LabScore.Scenario, TrialStats[]> stats, TestSeries series, int fuzzyThreshold,
                         ContextualDialogue.Trace trace, VoiceMetrics.Mic mic, Map<DualAsr.End, Long> dualEndings,
                         RuntimeTelemetry.Report runtime, CloudVerification.Trace verification) throws JSONException {
        var rows = new JSONArray();
        long revision = 0;
        for (var scenario : LabScore.Scenario.values()) {
            var byLane = stats.get(scenario);
            if (byLane == null) continue;
            for (var lane : VoiceExperiment.Lane.values()) {
                TrialStats data = byLane[lane.ordinal()];
                if (data != null) {
                    rows.put(row(scenario, lane, data));
                    revision += data.done + data.failures + data.mocked + data.hybrid.cloud.values().stream().mapToLong(Long::longValue).sum();
                }
            }
        }
        long dualRevisions = dualEndings.values().stream().mapToLong(Long::longValue).sum();
        long runtimeRevision = runtimeRevision(runtime);
        long verificationRevision = verification == null ? 0 : verification.revision();
        var report = new JSONObject()
                .put("schemaVersion", 11)
                .put("appVersion", "0.2.4")
                .put("seriesId", series.id().toString())
                .put("snapshotRevision", revision + trace.revision() + mic.recordings + dualRevisions + runtimeRevision + verificationRevision)
                .put("conditions", new JSONObject().put("environment", series.environment().name())
                        .put("speech", series.speech().name()))
                .put("libraryVersion", series.libraryVersion())
                .put("fuzzyThreshold", fuzzyThreshold)
                .put("rows", rows);
        if (trace.revision() > 0) report.put("dialogueTimeline", timeline(trace));
        if (mic.recordings > 0) report.put("micCapture", mic(mic));
        if (!dualEndings.isEmpty()) report.put("dualAsrEndings", counts(dualEndings));
        if (runtimeRevision > 0) report.put("adaptiveAsr", adaptive(runtime));
        if (verificationRevision > 0) report.put("cloudVerification", verification(verification));
        return report.toString(2) + "\n";
    }

    private static JSONObject row(LabScore.Scenario scenario, VoiceExperiment.Lane lane, TrialStats data)
            throws JSONException {
        var profiles = new JSONArray();
        for (var profile : IntentEngine.Profile.values()) {
            var intent = data.intents[profile.ordinal()];
            profiles.put(new JSONObject()
                    .put("profile", profile.name())
                    .put("diagnosticProjection", profile == IntentEngine.Profile.SEMANTIC)
                    .put("positive", intent.positives)
                    .put("negative", intent.negatives)
                    .put("correct", intent.correct)
                    .put("falseAccepts", intent.falseAccepts)
                    .put("falseRejects", intent.falseRejects)
                    .put("wrongIntents", intent.wrongIntents)
                    .put("candidates", intent.candidates)
                    .put("correctCandidates", intent.correctCandidates)
                    .put("rejectionsByReason", counts(intent.rejectionReasons))
                    .put("processingNsTotal", intent.elapsedNs)
                    .put("decisionMetrics", decisions(intent.decisions)));
        }
        var row = new JSONObject()
                .put("scenario", scenario.name())
                .put("lane", lane.name())
                .put("asrCompleted", data.done)
                .put("asrExact", data.exact)
                .put("asrEmpty", data.empty)
                .put("asrFailed", data.failures)
                .put("asrMock", data.mocked)
                .put("wordErrors", data.errors)
                .put("referenceWords", data.words)
                .put("asrWordEdits", new JSONObject().put("substitutions", data.substitutions)
                        .put("deletions", data.deletions).put("insertions", data.insertions)
                        .put("nearEndingSubstitutions", data.nearEndingSubstitutions))
                .put("expectedFirstNameMissing", data.expectedNameMissing)
                .put("expectedFirstNameLater", data.expectedNameMoved)
                .put("exactName", data.names)
                .put("exactNameFirst", data.namesFirst)
                .put("insertedName", data.inserted)
                .put("falseAsrCommand", data.falseCommands)
                .put("asrElapsedMsTotal", data.elapsed)
                .put("pcmPreparationNsTotal", data.preparationNs)
                .put("asrGrammar", counts(data.asrGrammar))
                .put("asrGrammarDifferentFromReference", counts(data.asrGrammarDifferentFromReference))
                .put("intentProfiles", profiles);
        if (!data.contextEvents.isEmpty()) {
            row.put("contextual", new JSONObject().put("decisionMetrics", decisions(data.contextual))
                    .put("events", counts(data.contextEvents))
                    .put("rejectionsByReason", counts(data.contextualRejections)));
        }
        if (!data.hybrid.local.isEmpty()) row.put("hybrid", hybrid(data.hybrid));
        if (data.signal.clips > 0) row.put("signalQuality", signal(data.signal));
        if (data.pair.completed + data.pair.failed > 0) row.put("pairVsOriginal", pair(data.pair));
        if (data.dual.first.passes + data.dual.second.passes > 0) row.put("dualAsr", dual(data.dual));
        if (lane == VoiceExperiment.Lane.NBEST) {
            row.put("lowerAlternatives", data.lowerAlternatives)
                    .put("trialsWithLowerName", data.lowerNames)
                    .put("trialsWithNameOnlyBelowTop", data.lowerNameOnly)
                    .put("trialsWithLowerCommand", data.lowerCommands);
        }
        return row;
    }

    private static JSONObject verification(CloudVerification.Trace trace) throws JSONException {
        var events = new JSONArray();
        for (var event : trace.events()) {
            var entry = new JSONObject().put("attempt", event.attempt()).put("offsetMs", event.offsetMs())
                    .put("event", event.event().name()).put("mode", event.mode().name());
            if (event.cause() != null) entry.put("cause", event.cause().name());
            if (event.error() != null) entry.put("error", event.error().name());
            events.put(entry);
        }
        return new JSONObject().put("protocolVersion", CloudVerification.VERSION)
                .put("counts", counts(trace.counts())).put("errors", counts(trace.errors()))
                .put("realRequestLatency", duration(trace.latency()))
                .put("costSamples", trace.costSamples()).put("estimatedMicros", trace.estimatedMicros())
                .put("lastReservedTotalMicros", trace.reservedMicros())
                .put("events", events).put("droppedEvents", trace.dropped());
    }

    private static long runtimeRevision(RuntimeTelemetry.Report report) {
        if (report == null) return 0;
        var lifecycle = report.lifecycle();
        return lifecycle.openAttempts() + lifecycle.loads() + lifecycle.loadFailures() + lifecycle.recognitions()
                + lifecycle.signals().values().stream().mapToLong(Long::longValue).sum()
                + report.requests().outcomes.values().stream().mapToLong(Long::longValue).sum()
                + report.preloads().processCpu.count;
    }

    private static JSONObject adaptive(RuntimeTelemetry.Report report) throws JSONException {
        var lifecycle = report.lifecycle();
        return new JSONObject().put("state", lifecycle.state().name())
                .put("openAttempts", lifecycle.openAttempts()).put("loads", lifecycle.loads())
                .put("loadFailures", lifecycle.loadFailures()).put("decodeFailures", lifecycle.decodeFailures())
                .put("preloadLoads", lifecycle.preloadLoads()).put("loadMsTotal", lifecycle.loadMsTotal())
                .put("recognitions", lifecycle.recognitions()).put("reuses", lifecycle.reuses())
                .put("reuseGapMsTotal", lifecycle.reuseGapMsTotal()).put("releasedResidencyMsTotal", lifecycle.residentMsTotal())
                .put("releasedResidencyMsMax", lifecycle.residentMsMax())
                .put("releases", counts(lifecycle.releases())).put("releaseSignals", counts(lifecycle.signals()))
                .put("outcomes", counts(report.requests().outcomes))
                .put("processingButtonToDecision", duration(report.requests().endToEnd))
                .put("workerQueue", duration(report.requests().workerQueue))
                .put("requestResources", resources(report.requests()))
                .put("preloadResources", resources(report.preloads()));
    }

    private static JSONObject resources(RuntimeTelemetry data) throws JSONException {
        return new JSONObject().put("processCpu", duration(data.processCpu))
                .put("processPssSampledPeakKb", data.pssPeakKb).put("processPssSamples", data.pssSamples)
                .put("thermalPeak", data.thermalPeak).put("chargeCounterSamples", data.chargeSamples)
                .put("dischargeUah", data.chargeDeltaUah).put("energyCounterSamples", data.energySamples)
                .put("dischargeNwh", data.energyDeltaNwh);
    }

    private static JSONObject dual(DualAsrMetrics data) throws JSONException {
        return new JSONObject().put("evaluated", data.evaluated).put("correct", data.correct)
                .put("guardTrials", data.guardTrials).put("guardRejected", data.guardRejected)
                .put("firstEngine", loadByOrder(data.first)).put("secondEngine", loadByOrder(data.second));
    }

    private static JSONObject loadByOrder(DualAsrMetrics.ByOrder data) throws JSONException {
        return new JSONObject().put("passes", data.passes).put("failed", data.failed)
                .put("coldOpen", duration(data.coldOpen)).put("firstDecode", duration(data.firstDecode))
                .put("warmDecode", duration(data.warmDecode)).put("processCpu", duration(data.cpu))
                .put("processPssBeforeTotalKb", data.pssBeforeTotalKb).put("processPssBeforeCount", data.pssBeforeCount)
                .put("processPssSampledPeakKb", data.pssPeakKb).put("processPssSamples", data.pssSamples)
                .put("thermalBeforeMax", data.thermalBeforeMax).put("thermalPeak", data.thermalPeak);
    }

    private static JSONObject mic(VoiceMetrics.Mic mic) throws JSONException {
        return new JSONObject().put("recordings", mic.recordings).put("endings", counts(mic.endings))
                .put("reportedRateHz", mic.reportedRateHz).put("bufferFramesMax", mic.bufferFramesMax)
                .put("openFromRequest", duration(mic.open)).put("firstReadFromRequest", duration(mic.firstRead))
                .put("readyFromRequest", duration(mic.ready)).put("readyUiQueue", duration(mic.readyUiQueue))
                .put("stopToEnd", duration(mic.stopToEnd)).put("captureElapsed", duration(mic.elapsed))
                .put("originalSignal", signal(mic.signal));
    }

    private static JSONObject duration(VoiceMetrics.Duration timing) throws JSONException {
        return new JSONObject().put("count", timing.count).put("totalMs", timing.totalMs).put("maxMs", timing.maxMs);
    }

    private static JSONObject signal(VoiceMetrics.Signal data) throws JSONException {
        return new JSONObject().put("clips", data.clips).put("durationMsTotal", data.durationMs)
                .put("samples", data.samples).put("zeroSamples", data.zeroSamples)
                .put("clippedSamples", data.clippedSamples).put("clippedClips", data.clippedClips)
                .put("peakMax", data.peakMax).put("rmsFiniteClips", data.rmsFinite)
                .put("rmsTenthsDbfsTotal", data.rmsTenthsTotal).put("activeWindows20Ms", data.activeWindows)
                .put("totalWindows20Ms", data.totalWindows).put("noActivity", data.noActivity)
                .put("activityNearStart", data.nearStart).put("activityNearEnd", data.nearEnd)
                .put("atPcmCap", data.atCap);
    }

    private static JSONObject pair(VoiceMetrics.Pair data) throws JSONException {
        return new JSONObject().put("completed", data.completed).put("failed", data.failed)
                .put("wordErrorsImproved", data.wordErrorsImproved).put("wordErrorsTied", data.wordErrorsTied)
                .put("wordErrorsWorse", data.wordErrorsWorse).put("wordErrorDelta", data.wordErrorDelta)
                .put("decodeMsDelta", data.decodeMsDelta).put("firstNameGained", data.firstNameGained)
                .put("firstNameLost", data.firstNameLost).put("decisionChanged", data.decisionChanged)
                .put("acceptGained", data.acceptGained).put("acceptLost", data.acceptLost);
    }

    private static JSONObject decisions(TrialStats.DecisionStats data) throws JSONException {
        return new JSONObject()
                .put("intentTrials", data.intentTrials).put("intentCorrect", data.intentCorrect)
                .put("clarificationTrials", data.clarificationTrials).put("clarificationCorrect", data.clarificationCorrect)
                .put("safeRejectTrials", data.safeRejectTrials).put("safeRejectCorrect", data.safeRejectCorrect)
                .put("grammarTrials", data.grammarTrials).put("grammarRejected", data.grammarRejected)
                .put("cancelTrials", data.cancelTrials).put("cancelCorrect", data.cancelCorrect)
                .put("timeoutTrials", data.timeoutTrials).put("timeoutCorrect", data.timeoutCorrect)
                .put("afterResetTrials", data.afterResetTrials).put("afterResetCorrect", data.afterResetCorrect)
                .put("observed", counts(data.observed));
    }

    private static JSONObject hybrid(HybridDiagnostics data) throws JSONException {
        var evidence = new JSONObject();
        for (var entry : data.asr.entrySet()) evidence.put(entry.getKey().name(), counts(entry.getValue()));
        return new JSONObject().put("local", counts(data.local)).put("cloud", counts(data.cloud))
                .put("reasons", counts(data.reasons)).put("guardDetails", counts(data.details))
                .put("asrEvidence", evidence).put("cloudErrors", counts(data.cloudErrors))
                .put("cloudMsTotal", data.cloudMsTotal);
    }

    private static JSONObject timeline(ContextualDialogue.Trace trace) throws JSONException {
        var events = new JSONArray();
        for (var item : trace.events()) {
            var event = new JSONObject().put("sessionId", item.sessionId()).put("offsetMs", item.offsetMs())
                    .put("phase", item.phase().name());
            if (item.end() != null) event.put("end", item.end().name());
            if (item.reason() != null) event.put("reason", item.reason().name());
            events.put(event);
        }
        return new JSONObject().put("revision", trace.revision()).put("dropped", trace.dropped())
                .put("endings", counts(trace.endings())).put("events", events);
    }

    private static JSONObject counts(Map<? extends Enum<?>, Long> values) throws JSONException {
        var counts = new JSONObject();
        for (var entry : values.entrySet()) counts.put(entry.getKey().name(), entry.getValue());
        return counts;
    }
}
