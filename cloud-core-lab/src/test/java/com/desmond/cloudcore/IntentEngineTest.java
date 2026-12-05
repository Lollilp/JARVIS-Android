package com.desmond.cloudcore;

import static com.desmond.cloudcore.IntentEngine.Reason.*;
import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class IntentEngineTest {
    @Test public void acceptsOnlyTheTwoInboxFormsWithOrdinaryAsrFormatting() {
        for (String text : new String[]{"джарвис сообщения", "джарвис сообщение", "ДЖАРВИС, Сообщения!",
                "  Джарвис,сообщение. ", "Джарвис\u00a0сообщения", "\nДжарвис, сообщения.\n"}) {
            assertEquals(text, new IntentEngine.Decision(IntentEngine.Intent.SMART_INBOX, ALLOWED_PHRASE),
                    IntentEngine.classify(text));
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
        for (String text : new String[]{"Джарвис, покажи сообщения", "Джарвис, сообщение пожалуйста",
                "Джарвис, сообщения или музыка", "Джарвис, сообщения, сообщение",
                "Джарвис, сообщения. Джарвис, сообщение"}) {
            rejects(text, EXTRA_WORDS);
        }
        for (String text : new String[]{"Джарвис, музыка", "Джарвис, сообщений", "Джарвис, сообщениe",
                "Джарвис, сообщениия"}) {
            rejects(text, UNSUPPORTED_COMMAND);
        }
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
            assertEquals(scenario.title, scenario.expectedIntent, IntentEngine.classify(scenario.reference).intent());
        }
    }

    private static void rejects(String text, IntentEngine.Reason reason) {
        assertEquals(text, new IntentEngine.Decision(IntentEngine.Intent.NONE, reason), IntentEngine.classify(text));
    }
}
