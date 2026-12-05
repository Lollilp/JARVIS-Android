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
