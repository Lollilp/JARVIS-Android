package com.desmond.cloudcore;

import java.util.Map;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Explicit allowlist of numeric aggregates and fixed, application-defined enum identifiers. */
final class DiagnosticReport {
    static String create(Map<LabScore.Scenario, TrialStats[]> stats, TestSeries series, int fuzzyThreshold,
                         ContextualDialogue.Trace trace) throws JSONException {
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
        var report = new JSONObject()
                .put("schemaVersion", 7)
                .put("appVersion", "0.2.0")
                .put("seriesId", series.id().toString())
                .put("snapshotRevision", revision + trace.revision())
                .put("conditions", new JSONObject().put("environment", series.environment().name())
                        .put("speech", series.speech().name()))
                .put("libraryVersion", series.libraryVersion())
                .put("fuzzyThreshold", fuzzyThreshold)
                .put("rows", rows);
        if (trace.revision() > 0) report.put("dialogueTimeline", timeline(trace));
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
        if (lane == VoiceExperiment.Lane.NBEST) {
            row.put("lowerAlternatives", data.lowerAlternatives)
                    .put("trialsWithLowerName", data.lowerNames)
                    .put("trialsWithNameOnlyBelowTop", data.lowerNameOnly)
                    .put("trialsWithLowerCommand", data.lowerCommands);
        }
        return row;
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
