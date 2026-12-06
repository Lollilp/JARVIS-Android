package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.util.EnumMap;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class VoicePrivacyTest {
    @Test public void exportOnlyContainsAggregatesAndFixedIds() throws Exception {
        var scenario = LabScore.Scenario.INBOX;
        var profiles = new TrialStats[VoiceExperiment.Lane.values().length];
        profiles[0] = new TrialStats(scenario);
        String sentinel = "Секретная фраза и уникальный токен";
        var recognized = TrialRunner.Result.recognized(null, sentinel,
                510, null, EngineTestLibrary.ENGINE, 85, scenario);
        profiles[0].add(recognized);
        var stats = new EnumMap<LabScore.Scenario, TrialStats[]>(LabScore.Scenario.class);
        stats.put(scenario, profiles);
        var series = TestSeries.start(TestSeries.Environment.UNCONFIRMED, TestSeries.Speech.QUIET, 3);
        String exported = DiagnosticReport.create(stats, series, 85, new ContextualDialogue().trace(), new VoiceMetrics.Mic(), java.util.Map.of(), null);
        assertEquals(exported, DiagnosticReport.create(stats, series, 85, new ContextualDialogue().trace(), new VoiceMetrics.Mic(), java.util.Map.of(), null));
        assertFalse(exported.contains(sentinel));
        assertFalse(exported.contains("Секретная"));
        assertFalse(exported.contains("секретная"));
        assertFalse(exported.contains("джарвис сообщения"));
        var root = new JSONObject(exported);
        assertEquals(8, root.length());
        assertEquals(series.id().toString(), root.getString("seriesId"));
        assertEquals(1, root.getInt("snapshotRevision"));
        assertEquals(3, root.getInt("libraryVersion"));
        assertEquals("UNCONFIRMED", root.getJSONObject("conditions").getString("environment"));
        assertEquals("QUIET", root.getJSONObject("conditions").getString("speech"));
        var row = root.getJSONArray("rows").getJSONObject(0);
        assertEquals("INBOX", row.getString("scenario"));
        assertEquals(1, row.getInt("asrCompleted"));
        assertEquals(510, row.getInt("asrElapsedMsTotal"));
        assertEquals(1, row.getJSONArray("intentProfiles").getJSONObject(1).getInt("falseRejects"));
        for (String forbidden : List.of("transcript", "audio", "token", "address", "timestamp", "device")) {
            assertFalse(exported.contains(forbidden));
        }
    }

    @Test public void exportsSeparateRefusalReasonsWithoutRawTextAndExcludesMocks() throws Exception {
        var scenario = LabScore.Scenario.INBOX_DYNAMIC_V4;
        var lanes = new TrialStats[VoiceExperiment.Lane.values().length];
        var stats = new EnumMap<LabScore.Scenario, TrialStats[]>(LabScore.Scenario.class);
        stats.put(scenario, lanes);
        lanes[0] = new TrialStats(scenario);
        var texts = List.of("Дарвис, покажи новое сообщение", "Джарвис, покажи новое сообщения",
                "Джарвис, не покажи новое сообщение", "Джарвис, покажи новое сообщение пожалуйста",
                "Джарвис, покажи новое сообщение заряд батареи");
        for (String text : texts) {
            lanes[0].add(TrialRunner.Result.recognized(null, text, 30, null, EngineTestLibrary.ENGINE, 85, scenario));
        }
        var cloud = new TrialRunner.CloudReplyTimes(true, 0, 0, 0, false, 0);
        lanes[0].add(TrialRunner.Result.recognized(null, texts.get(0),
                30, cloud, EngineTestLibrary.ENGINE, 85, scenario));
        String export = DiagnosticReport.create(stats,
                TestSeries.start(TestSeries.Environment.QUIET, TestSeries.Speech.NATURAL, 5), 85, new ContextualDialogue().trace(), new VoiceMetrics.Mic(), java.util.Map.of(), null);
        var root = new JSONObject(export);
        assertEquals(10, root.getInt("schemaVersion"));
        var row = root.getJSONArray("rows").getJSONObject(0);
        assertEquals(1, row.getInt("asrMock"));
        for (int i = 0; i < 3; i++) {
            var reasons = row.getJSONArray("intentProfiles").getJSONObject(i).getJSONObject("rejectionsByReason");
            assertEquals(5, reasons.length());
            for (String reason : List.of("NAME_REQUIRED", "UNSUPPORTED_COMMAND", "NEGATION", "EXTRA_WORDS", "CONFLICT")) {
                assertEquals(1, reasons.getInt(reason));
            }
        }
        for (String text : texts) assertFalse(export.contains(text));
    }

    @Test public void ordinaryRefusalDoesNotCountAsClarificationAndExportHasNoPendingChoices() throws Exception {
        var scenario = LabScore.Scenario.CONTEXT_TIME_DATE;
        var data = new TrialStats(scenario);
        var engine = ContextualDialogueTest.activeV7();
        var dialogue = new ContextualDialogue();
        for (String heard : List.of("джарвис подскажи секретные сведения", scenario.reference)) {
            var result = TrialRunner.Result.recognized(null, heard, 50, null, engine, 85, scenario);
            data.add(result);
            data.add(dialogue.turn(null, heard, result.intents()[3].decision(), 100));
        }
        var lanes = new TrialStats[VoiceExperiment.Lane.values().length];
        lanes[0] = data;
        var series = TestSeries.start(TestSeries.Environment.QUIET, TestSeries.Speech.NATURAL, 7);
        String report = DiagnosticReport.create(java.util.Map.of(scenario, lanes), series, 85, dialogue.trace(), new VoiceMetrics.Mic(), java.util.Map.of(), null);
        var row = new JSONObject(report).getJSONArray("rows").getJSONObject(0);
        var semantic = row.getJSONArray("intentProfiles").getJSONObject(3);
        assertEquals(2, semantic.getInt("correct")); // Historical Intent Accuracy projects both outcomes to NONE.
        var decisions = row.getJSONObject("contextual").getJSONObject("decisionMetrics");
        assertEquals(2, decisions.getInt("clarificationTrials"));
        assertEquals(1, decisions.getInt("clarificationCorrect"));
        assertEquals(0, decisions.getInt("safeRejectTrials"));
        assertEquals(1, decisions.getJSONObject("observed").getInt("REJECT"));
        assertEquals(1, decisions.getJSONObject("observed").getInt("CLARIFICATION_REQUIRED"));
        assertFalse(report.contains("секретные"));
        assertFalse(report.contains(scenario.reference));
        assertFalse(report.contains("SHOW_DATE"));
        assertFalse(report.contains("SHOW_TIME"));
        var opened = new JSONObject(report).getJSONObject("dialogueTimeline").getJSONArray("events").getJSONObject(0);
        assertEquals(3, opened.length());
        assertEquals(1, opened.getLong("sessionId"));
        assertEquals(0, opened.getLong("offsetMs"));
        assertEquals("OPENED", opened.getString("phase"));
    }

    @Test public void hybridExportShowsAsrEvidenceAndSeparateCloudCountsWithoutWords() throws Exception {
        var scenario = LabScore.Scenario.SEMANTIC_INBOX;
        var engine = ContextualDialogueTest.activeV7();
        var stats = new TrialStats(scenario);
        var dialogue = new ContextualDialogue();
        String protectedText = "дарвис открой секретную переписку";
        var local = TrialRunner.Result.recognized(null, protectedText,
                35, null, engine, 85, scenario);
        var context = dialogue.turn(null, protectedText, local.intents()[3].decision(), 0);
        stats.add(local);
        stats.hybrid.local(scenario, local, HybridIntelligenceRouter.route(local.intents(), context, true));
        String semanticText = scenario.reference;
        var candidate = TrialRunner.Result.recognized(null, semanticText,
                40, null, engine, 85, scenario);
        var pending = HybridIntelligenceRouter.route(candidate.intents(),
                dialogue.turn(null, semanticText, candidate.intents()[3].decision(), 1), true);
        stats.add(candidate);
        stats.hybrid.local(scenario, candidate, pending);
        var mock = TrialRunner.Result.recognized(TrialRunner.Variant.NONE, semanticText,
                90, new TrialRunner.CloudReplyTimes(true, 3, 4, 0, false, 0), engine, 85, scenario);
        stats.hybrid.cloud(mock, HybridIntelligenceRouter.confirm(pending, mock));
        var lanes = new TrialStats[VoiceExperiment.Lane.values().length];
        lanes[0] = stats;
        String report = DiagnosticReport.create(java.util.Map.of(scenario, lanes),
                TestSeries.start(TestSeries.Environment.QUIET, TestSeries.Speech.NATURAL, 7), 85, dialogue.trace(), new VoiceMetrics.Mic(), java.util.Map.of(), null);
        assertFalse(report.contains("секретную"));
        assertFalse(report.contains(semanticText));
        assertFalse(report.contains("SMART_INBOX"));
        var root = new JSONObject(report);
        assertEquals(3, root.getInt("snapshotRevision"));
        var row = root.getJSONArray("rows").getJSONObject(0).getJSONObject("hybrid");
        assertEquals(1, row.getJSONObject("asrEvidence").getJSONObject("EXPECTED_NAME_MISSING").getInt("REJECT"));
        assertEquals(1, row.getJSONObject("local").getInt("NEEDS_CLOUD"));
        assertEquals(1, row.getJSONObject("cloud").getInt("NEEDS_CLOUD"));
        assertEquals(1, row.getJSONObject("reasons").getInt("CLOUD_MOCK"));
    }

    @Test public void lowerHypothesesAreOnlyKeptForACompleteSingleSpeechPart() throws Exception {
        var decoder = new VoskAlternatives();
        decoder.add("{\"alternatives\":[{\"text\":\"дарвис сообщения\"},{\"text\":\"джарвис сообщения\"}]}");
        decoder.add("{\"alternatives\":[{\"text\":\"\"}]}");
        assertEquals("дарвис сообщения", decoder.decoded().top());
        assertEquals(List.of("джарвис сообщения"), decoder.decoded().lower());
        decoder.add("{\"alternatives\":[{\"text\":\"пожалуйста\"},{\"text\":\"сейчас\"}]}");
        assertEquals("дарвис сообщения пожалуйста", decoder.decoded().top());
        assertTrue(decoder.decoded().lower().isEmpty());
    }

    @Test public void distinguishesAsrChangedToAllowedFormFromVerbatimAgreementRejectionInTheExport() throws Exception {
        var scenario = LabScore.Scenario.INBOX_AGREEMENT_NEGATIVE;
        var data = new TrialStats(scenario);
        var engine = SemanticProfileTest.activeV6();
        String allowed = "джарвис покажи новое сообщение";
        for (String transcript : List.of(scenario.reference, allowed)) {
            data.add(TrialRunner.Result.recognized(null, transcript, 12, null, engine, 85, scenario));
        }
        var lanes = new TrialStats[VoiceExperiment.Lane.values().length];
        lanes[0] = data;
        var series = TestSeries.start(TestSeries.Environment.QUIET, TestSeries.Speech.NATURAL, 6);
        String export = DiagnosticReport.create(java.util.Map.of(scenario, lanes), series, 85, new ContextualDialogue().trace(), new VoiceMetrics.Mic(), java.util.Map.of(), null);
        var row = new JSONObject(export).getJSONArray("rows").getJSONObject(0);
        assertEquals(1, row.getInt("asrExact"));
        assertEquals(1, row.getJSONObject("asrGrammar").getInt("AGREEMENT_MISMATCH"));
        assertEquals(1, row.getJSONObject("asrGrammar").getInt("APPROVED_TEMPLATE"));
        var different = row.getJSONObject("asrGrammarDifferentFromReference");
        assertEquals(1, different.length());
        assertEquals(1, different.getInt("APPROVED_TEMPLATE"));
        assertEquals(1, row.getJSONArray("intentProfiles").getJSONObject(1).getInt("falseAccepts"));
        assertTrue(row.getJSONArray("intentProfiles").getJSONObject(3).getBoolean("diagnosticProjection"));
        var grammar = row.getJSONArray("intentProfiles").getJSONObject(3).getJSONObject("decisionMetrics");
        assertEquals(2, grammar.getInt("grammarTrials"));
        assertEquals(1, grammar.getInt("grammarRejected"));
        assertEquals(0, grammar.getInt("safeRejectTrials"));
        assertFalse(export.contains(scenario.reference));
        assertFalse(export.contains(allowed));
    }
}
