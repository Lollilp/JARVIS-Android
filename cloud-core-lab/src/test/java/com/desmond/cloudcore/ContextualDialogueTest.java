package com.desmond.cloudcore;

import static com.desmond.cloudcore.IntentEngine.Disposition.*;
import static com.desmond.cloudcore.IntentEngine.Reason.AGREEMENT_MISMATCH;
import static com.desmond.cloudcore.IntentEngine.Reason.CONFLICT;
import static com.desmond.cloudcore.IntentEngine.Reason.CONTEXT_CHOICE;
import static com.desmond.cloudcore.IntentEngine.Reason.CONTEXT_INVALID_CHOICE;
import static com.desmond.cloudcore.IntentEngine.Reason.NAME_REQUIRED;
import static com.desmond.cloudcore.IntentEngine.Reason.NEGATION;
import static com.desmond.cloudcore.IntentEngine.Reason.UNSUPPORTED_COMMAND;
import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class ContextualDialogueTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void verifiesSignedV7CanReplaceActiveV6AndCannotBeReinstalled() throws Exception {
        var store = new LanguageLibraryStore(files.getRoot().toPath(), SemanticProfileTest.builtIn(),
                SignedLibraryUpdate.trustedKey());
        var v6 = SemanticProfileTest.bundle("library-v6.jarlib");
        var v7 = SemanticProfileTest.bundle("latest.jarlib");
        assertEquals(6, store.install(v6).engine().libraryVersion);
        assertEquals(7, store.install(v7).engine().libraryVersion);
        assertEquals(7, store.current().highest());
        assertEquals(6, store.rollback().engine().libraryVersion);
        assertEquals(7, store.current().highest());
        assertThrows(java.security.GeneralSecurityException.class, () -> store.install(v6));
        assertThrows(java.security.GeneralSecurityException.class, () -> store.install(v7));
    }

    @Test public void clarifiesBoundedHeldOutVariantsAndPreservesSafetyOnTheSameText() throws Exception {
        var engine = activeV7();
        var old = SemanticProfileTest.activeV6();
        int clarifications = 0;
        int rejections = 0;
        try (var fixture = getClass().getResourceAsStream("/contextual.tsv")) {
            assertNotNull(fixture);
            var reader = new BufferedReader(new InputStreamReader(fixture, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null;) {
                var row = line.split("\t");
                var outcomes = engine.evaluate(row[2], 85);
                var previous = old.evaluate(row[2], 85);
                for (int profile = 0; profile < IntentEngine.Profile.SEMANTIC.ordinal(); profile++) {
                    assertEquals(row[2], previous[profile].decision(), outcomes[profile].decision());
                    assertEquals(row[2], REJECT, outcomes[profile].decision().disposition());
                }
                var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
                assertEquals(row[2], IntentEngine.Disposition.valueOf(row[0]), semantic.disposition());
                assertFalse(row[2], IntentRouter.plan(outcomes).isPresent());
                var contextual = new ContextualDialogue().turn(row[2], semantic, 0);
                assertEquals(row[2], semantic, contextual.decision());
                if (semantic.disposition() == CLARIFICATION_REQUIRED) {
                    assertEquals(row[2], UNSUPPORTED_COMMAND, previous[3].decision().reason());
                    assertEquals(ContextualDialogue.Event.OPENED, contextual.event());
                    assertEquals(row[2], Set.of(row[1].split("\\+")), semantic.choices().stream()
                            .map(IntentEngine.Intent::id).collect(Collectors.toSet()));
                    clarifications++;
                } else {
                    assertEquals(row[2], IntentEngine.Reason.valueOf(row[1]), semantic.reason());
                    assertEquals(ContextualDialogue.Event.SINGLE_TURN, contextual.event());
                    rejections++;
                }
            }
        }
        assertEquals(6, clarifications);
        assertEquals(12, rejections);
    }

    @Test public void v6CanonicalClarificationWorksButAlternativeGrammarExposesTheOldBoundary() throws Exception {
        var v6 = SemanticProfileTest.activeV6();
        assertEquals(CLARIFICATION_REQUIRED, semantic(v6, LabScore.Scenario.SEMANTIC_CLARIFY.reference).disposition());
        for (String text : List.of("джарвис подскажи актуальные сведения", "джарвис покажи текущую информацию")) {
            assertEquals(UNSUPPORTED_COMMAND, semantic(v6, text).reason());
        }
    }

    @Test public void supportsEachChoiceOnceAndOnlyWithinTheOfferedGroup() throws Exception {
        var engine = activeV7();
        for (var scenario : Arrays.stream(LabScore.Scenario.values())
                .filter(test -> test.target == LabScore.Target.CONTEXT_CHOICE).toList()) {
            var dialogue = new ContextualDialogue();
            var question = Set.of(LabScore.Scenario.CONTEXT_SELECT_TIME, LabScore.Scenario.CONTEXT_SELECT_DATE).contains(scenario)
                    ? LabScore.Scenario.CONTEXT_TIME_DATE : LabScore.Scenario.CONTEXT_DEVICE;
            assertEquals(ContextualDialogue.Event.OPENED, turn(dialogue, engine, question.reference, 100).event());
            var answer = turn(dialogue, engine, scenario.reference, 100 + ContextualDialogue.TTL_MS - 1);
            assertEquals(ContextualDialogue.Event.RESOLVED, answer.event());
            assertEquals(ACCEPT, answer.decision().disposition());
            assertEquals(scenario.expectedIntent, answer.decision().intent());
            assertEquals(CONTEXT_CHOICE, answer.decision().reason());
            assertTrue(dialogue.offered(100 + ContextualDialogue.TTL_MS - 1).isEmpty());
            assertEquals(ContextualDialogue.Event.SINGLE_TURN,
                    turn(dialogue, engine, scenario.reference, 100 + ContextualDialogue.TTL_MS - 1).event());
        }
    }

    @Test public void expiresCancelsAndConsumesUnsafeOrUnknownReplies() throws Exception {
        var engine = activeV7();
        var dialogue = new ContextualDialogue();
        String question = LabScore.Scenario.CONTEXT_TIME_DATE.reference;
        String date = LabScore.Scenario.CONTEXT_SELECT_DATE.reference;
        turn(dialogue, engine, question, 100);
        assertEquals(ContextualDialogue.Event.SINGLE_TURN,
                turn(dialogue, engine, date, 100 + ContextualDialogue.TTL_MS).event());
        turn(dialogue, engine, question, 50_000);
        assertEquals(ContextualDialogue.Event.CANCELLED, turn(dialogue, engine, "джарвис отмена", 50_500).event());
        assertTrue(dialogue.offered(50_501).isEmpty());
        turn(dialogue, engine, question, 75_000);
        dialogue.reset();
        assertEquals(ContextualDialogue.Event.SINGLE_TURN, turn(dialogue, engine, date, 75_050).event());
        for (var reply : Map.ofEntries(
                Map.entry("джарвис заряд", CONTEXT_INVALID_CHOICE),
                Map.entry("джарвис удали сообщения", CONTEXT_INVALID_CHOICE),
                Map.entry("джарвис дату сейчас", CONTEXT_INVALID_CHOICE),
                Map.entry("дарвис дату", NAME_REQUIRED),
                Map.entry("джарвис не дату", NEGATION),
                Map.entry("джарвис дату или время", CONFLICT),
                Map.entry("джарвис покажи новое сообщения", AGREEMENT_MISMATCH)).entrySet()) {
            turn(dialogue, engine, question, 100_000);
            var result = turn(dialogue, engine, reply.getKey(), 100_080);
            assertEquals(reply.getKey(), ContextualDialogue.Event.REFUSED, result.event());
            assertEquals(reply.getKey(), REJECT, result.decision().disposition());
            assertEquals(reply.getKey(), reply.getValue(), result.decision().reason());
            assertTrue(dialogue.offered(100_080).isEmpty());
        }
    }

    static IntentEngine activeV7() throws Exception {
        return SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), SemanticProfileTest.bundle("latest.jarlib"),
                SemanticProfileTest.builtIn());
    }

    private static IntentEngine.Decision semantic(IntentEngine engine, String text) {
        return engine.evaluate(text, 85)[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
    }

    private static ContextualDialogue.Result turn(ContextualDialogue dialogue, IntentEngine engine, String text, long time) {
        return dialogue.turn(text, semantic(engine, text), time);
    }
}
