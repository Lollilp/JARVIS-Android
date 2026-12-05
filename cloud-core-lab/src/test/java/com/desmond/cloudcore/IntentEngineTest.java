package com.desmond.cloudcore;

import static com.desmond.cloudcore.IntentEngine.Reason.*;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class IntentEngineTest {
    @Test public void acceptsOnlyTheTwoInboxFormsWithOrdinaryAsrFormatting() {
        for (String text : new String[]{"джарвис сообщения", "джарвис сообщение", "ДЖАРВИС, Сообщения!",
                "  Джарвис,сообщение. ", "Джарвис\u00a0сообщения", "\nДжарвис, сообщения.\n"}) {
            assertEquals(text, new IntentEngine.Decision(IntentEngine.Intent.SMART_INBOX, ALLOWED_PHRASE),
                    strict(text));
        }
    }

    @Test public void rejectsNegationsAroundBothCommandForms() {
        for (String text : new String[]{"Джарвис, без сообщений", "Джарвис, не сообщения",
                "Джарвис, не сообщение", "Нет, Джарвис, сообщение", "Джарвис, сообщения не нужны",
                "Джарвис, никаких сообщений"}) {
            rejects(text, NEGATION);
        }
    }

    @Test public void requiresTheExactNameInTheFirstPosition() {
        for (String text : new String[]{"Дарвис, сообщения", "Джервис, сообщение", "Jarvis, сообщения",
                "Джарвиc, сообщения", "Привет, Джарвис, сообщения", "Сообщения, Джарвис", "Джар вис сообщения"}) {
            rejects(text, NAME_REQUIRED);
        }
    }

    @Test public void rejectsSilenceAndTheNameOnItsOwn() {
        for (String text : new String[]{"", "  \n", "…", "?!", "\u00a0"}) rejects(text, EMPTY);
        rejects("Джарвис!", COMMAND_MISSING);
    }

    @Test public void rejectsExtraWordsAlternativeCommandsAndOtherWordForms() {
        for (String text : new String[]{"Джарвис, сообщение пожалуйста",
                "Джарвис, сообщения, сообщение"}) {
            rejects(text, EXTRA_WORDS);
        }
        rejects("Джарвис, сообщения или музыка", CONFLICT);
        rejects("Джарвис, сообщения. Джарвис, сообщение", CONFLICT);
        rejects("Джарвис, сообщениe", AMBIGUOUS_FORM);
        for (String text : new String[]{"Джарвис, музыка", "Джарвис, сообщений", "Джарвис, сообщениия",
                "Джарвис, покажи сообщения", "Джарвис, включи большое окно", "Джарвис, покажи новое сообщения"}) {
            rejects(text, UNSUPPORTED_COMMAND);
        }
        rejects("Джарвис, сообщения заряд батареи пожалуйста", CONFLICT);
    }

    @Test public void rejectsAmbiguousFormattingEvenWhenAsrScoringIgnoresIt() {
        for (String text : new String[]{"Джарвис: сообщения", "«Джарвис, сообщения»", "Джарвис, сообщения?",
                "Джарвис. Сообщения", "Джарвис — сообщения", "Джарвис,\nсообщения", "Джарвис, сообщения..."}) {
            assertEquals("джарвис сообщения", LabScore.normalize(text));
            rejects(text, AMBIGUOUS_FORM);
        }
    }

    @Test public void theLabReferenceForEachScenarioHasAnExplicitExpectedIntent() {
        for (var scenario : LabScore.Scenario.values()) {
            if (scenario == LabScore.Scenario.SEMANTIC_INBOX || scenario.target == LabScore.Target.CONTEXT_CHOICE) continue;
            assertEquals(scenario.title, scenario.expectedIntent, EngineTestLibrary.ENGINE.evaluate(scenario.reference, 85)[1].decision().intent());
        }
    }

    @Test public void morphologyAndExplicitLanguageVariantsAreOptInProfiles() {
        var pairs = java.util.Map.of("покажи сообщения", INFLECTED_FORM, "входящие", SYNONYM,
                "проверь сообщения", ALTERNATIVE, "саобщения", PHONETIC_FORM);
        for (var pair : pairs.entrySet()) {
            var outcomes = EngineTestLibrary.ENGINE.evaluate("Джарвис, " + pair.getKey(), 85);
            assertEquals(IntentEngine.Intent.NONE, outcomes[0].decision().intent());
            assertEquals(IntentEngine.Intent.SMART_INBOX, outcomes[1].decision().intent());
            assertEquals(pair.getValue(), outcomes[1].decision().reason());
            assertEquals(outcomes[1].decision(), outcomes[2].decision());
        }
    }

    @Test public void fuzzyCandidateIsThresholdedAndNeverAdmitted() {
        var engine = EngineTestLibrary.ENGINE;
        var permissive = engine.evaluate("Джарвис, сообщеня", 85)[2];
        assertEquals(FUZZY_CANDIDATE, permissive.decision().reason());
        assertEquals(IntentEngine.Intent.NONE, permissive.decision().intent());
        assertEquals(IntentEngine.Intent.SMART_INBOX, permissive.candidate().intent());
        org.junit.Assert.assertNull(engine.evaluate("Джарвис, сообщеня", 95)[2].candidate());
        for (String text : new String[]{"Дарвис, сообщеня", "Джарвис, не сообщеня",
                "Джарвис, сообщеня или время", "Джарвис, сообщеня пожалуйста", "Джарвис, сообщеня?"}) {
            var fuzzy = engine.evaluate(text, 80)[2];
            assertEquals(IntentEngine.Intent.NONE, fuzzy.decision().intent());
            org.junit.Assert.assertNull(text, fuzzy.candidate());
        }
    }

    @Test public void rejectsTiedCandidatesAndExactDeclarationsForConflictingIntents() {
        var first = new IntentEngine.Intent("FIRST");
        var second = new IntentEngine.Intent("SECOND");
        var engine = new IntentEngine(1, java.util.List.of(
                new IntentEngine.Phrase("погода", first, ALLOWED_PHRASE, true),
                new IntentEngine.Phrase("порода", second, ALLOWED_PHRASE, true),
                new IntentEngine.Phrase("сведения", first, ALLOWED_PHRASE, false),
                new IntentEngine.Phrase("сведения", second, SYNONYM, false),
                new IntentEngine.Phrase("погода порода", first, ALTERNATIVE, false)));
        var fuzzy = engine.evaluate("Джарвис, побода", 80)[2];
        assertEquals(FUZZY_AMBIGUOUS, fuzzy.decision().reason());
        org.junit.Assert.assertNull(fuzzy.candidate());
        for (String conflict : new String[]{"Джарвис, сведения", "Джарвис, погода порода"}) {
            var outcomes = engine.evaluate(conflict, 80);
            for (int i = 0; i < IntentEngine.Profile.SEMANTIC.ordinal(); i++) {
                var outcome = outcomes[i];
                assertEquals(CONFLICT, outcome.decision().reason());
                assertEquals(IntentEngine.Intent.NONE, outcome.decision().intent());
            }
        }
    }

    private static IntentEngine.Decision strict(String text) {
        return EngineTestLibrary.ENGINE.evaluate(text, 85)[0].decision();
    }

    private static void rejects(String text, IntentEngine.Reason reason) {
        assertEquals(text, new IntentEngine.Decision(IntentEngine.Intent.NONE, reason), strict(text));
    }
}
