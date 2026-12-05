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
        var recognized = TrialRunner.Result.recognized(null, LabScore.evaluate(scenario, sentinel),
                510, null, EngineTestLibrary.ENGINE, 85);
        profiles[0].add(recognized);
        var stats = new EnumMap<LabScore.Scenario, TrialStats[]>(LabScore.Scenario.class);
        stats.put(scenario, profiles);
        var series = TestSeries.start(TestSeries.Environment.UNCONFIRMED, TestSeries.Speech.QUIET, 3);
        String exported = DiagnosticReport.create(stats, series, 85);
        assertEquals(exported, DiagnosticReport.create(stats, series, 85));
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
            var score = LabScore.evaluate(scenario, text);
            lanes[0].add(TrialRunner.Result.recognized(null, score, 30, null, EngineTestLibrary.ENGINE, 85));
        }
        var cloud = new TrialRunner.CloudReplyTimes(true, 0, 0, 0, false, 0);
        lanes[0].add(TrialRunner.Result.recognized(null, LabScore.evaluate(scenario, texts.get(0)),
                30, cloud, EngineTestLibrary.ENGINE, 85));
        String export = DiagnosticReport.create(stats,
                TestSeries.start(TestSeries.Environment.QUIET, TestSeries.Speech.NATURAL, 5), 85);
        var root = new JSONObject(export);
        assertEquals(3, root.getInt("schemaVersion"));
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
}
