package com.desmond.cloudcore;

import static org.junit.Assert.*;

import org.junit.Test;

public class TrialStatsTest {
    @Test public void russianNormalizationHandlesCasePunctuationAndCanonicalUnicode() {
        assertEquals("джарвис сообщения", LabScore.normalize("«ДЖАРВИС,\u00A0сообщения!»"));
        assertEquals("елка свои", LabScore.normalize("Ёлка, свои!"));
        assertEquals("елка свой", LabScore.normalize("Е\u0308ЛКА, сво\u0438\u0306!"));
        assertEquals("jarvis сообщения", LabScore.normalize("Jarvis, сообщения."));
        assertEquals("джар вис сообщения", LabScore.normalize("Джар-вис, сообщения"));
        assertFalse(LabScore.evaluate(LabScore.Scenario.INBOX, "Джар-вис, сообщения").score().exact());
    }

    @Test public void countsEditsOnRecognitionsAndSeparatesEmptyFailureAndMock() {
        var stats = new TrialStats(LabScore.Scenario.INBOX);
        stats.add(result(LabScore.Scenario.INBOX, "Джарвис, сообщения.", false));
        stats.add(result(LabScore.Scenario.INBOX, "Сообщения", false));
        stats.add(result(LabScore.Scenario.INBOX, "Дарвис сообщения", false));
        stats.add(result(LabScore.Scenario.INBOX, "Ну Джарвис, сообщения.", false));
        stats.add(result(LabScore.Scenario.INBOX, "", false));
        stats.add(result(LabScore.Scenario.INBOX, "Джарвис сообщения", true));
        stats.add(TrialRunner.Result.failed(TrialRunner.Variant.NONE, TrialRunner.Error.TIMEOUT, 100));
        assertEquals(5, stats.done);
        assertEquals(1, stats.exact);
        assertEquals(1, stats.empty);
        assertEquals(1, stats.mocked);
        assertEquals(1, stats.failures);
        assertEquals(5, stats.errors);
        assertEquals(10, stats.words);
        assertEquals(50, stats.werPercent(), 0);
        assertEquals(5 * 25, stats.elapsed);
        assertEquals(5 * 13, stats.estimates);
        assertEquals(5, stats.providerEstimates);
        assertEquals(1, stats.intents[0].correct);
        assertEquals(0, stats.intents[0].falseAccepts);
        assertEquals(4, stats.intents[0].falseRejects);
    }

    @Test public void silenceHasUndefinedWerAndInsertionsCanPushWerAboveOneHundred() {
        var silence = new TrialStats(LabScore.Scenario.SILENCE);
        silence.add(result(LabScore.Scenario.SILENCE, "Джарвис, сообщения", false));
        assertEquals(1, silence.falseCommands);
        assertEquals(1, silence.inserted);
        assertEquals(2, silence.errors);
        assertTrue(Double.isNaN(silence.werPercent()));
        assertEquals(1, silence.intents[0].falseAccepts);
        var inbox = new TrialStats(LabScore.Scenario.INBOX);
        inbox.add(result(LabScore.Scenario.INBOX, "так вот прямо джарвис сообщения", false));
        assertEquals(150, inbox.werPercent(), 0);
    }

    @Test public void inboxAliasImprovesIntentAccuracyWithoutChangingTranscriptionScores() {
        var scenario = LabScore.Scenario.INBOX;
        var stats = new TrialStats(scenario);
        for (String text : new String[]{"Джарвис, сообщения", "Джарвис, сообщение", "джарвис сообщение",
                "джарвис сообщения", "джарвис сообщение"}) {
            stats.add(result(scenario, text, false));
        }
        assertEquals(2, stats.exact);
        assertEquals(5, stats.names);
        assertEquals(30, stats.werPercent(), 0);
        assertEquals(5, stats.intents[0].correct);
        assertEquals(100, stats.intents[0].accuracy(), 0);
        assertEquals(0, stats.intents[0].falseRejects);
    }

    @Test public void correctRejectionAndFalseAcceptanceAreSeparateFromTheAsrBaseline() {
        var scenario = LabScore.Scenario.NEGATION;
        var stats = new TrialStats(scenario);
        assertTrue(Double.isNaN(stats.intents[0].accuracy()));
        stats.add(result(scenario, "Джарвис, без сообщений", false));
        stats.add(result(scenario, "Джарвис, сообщение", false));
        assertEquals(1, stats.intents[0].correct);
        assertEquals(1, stats.intents[0].falseAccepts);
        assertEquals(0, stats.intents[0].falseRejects);
        assertEquals(0, stats.falseCommands);
        assertEquals(50, stats.intents[0].accuracy(), 0);
    }

    private static TrialRunner.Result result(LabScore.Scenario scenario, String text, boolean mock) {
        var timing = new TrialRunner.CloudReplyTimes(mock, 4, 10, 13, true, 10_000);
        return TrialRunner.Result.recognized(TrialRunner.Variant.NONE, LabScore.evaluate(scenario, text), 25, timing, EngineTestLibrary.ENGINE, IntentEngine.DEFAULT_THRESHOLD);
    }
}
