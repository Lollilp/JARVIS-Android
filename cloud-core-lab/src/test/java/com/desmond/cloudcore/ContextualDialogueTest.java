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
                var contextual = new ContextualDialogue().turn(null, row[2], semantic, 0);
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
            assertTrue(dialogue.status(100 + ContextualDialogue.TTL_MS - 1).offered().isEmpty());
            assertEquals(ContextualDialogue.Event.NO_PENDING_REPLY,
                    turn(dialogue, engine, scenario.reference, 100 + ContextualDialogue.TTL_MS - 1).event());
        }
    }

    @Test public void expiresCancelsAndConsumesUnsafeOrUnknownReplies() throws Exception {
        var engine = activeV7();
        var dialogue = new ContextualDialogue();
        String question = LabScore.Scenario.CONTEXT_TIME_DATE.reference;
        String date = LabScore.Scenario.CONTEXT_SELECT_DATE.reference;
        turn(dialogue, engine, question, 100);
        assertEquals(ContextualDialogue.End.TIMEOUT,
                turn(dialogue, engine, date, 100 + ContextualDialogue.TTL_MS).priorEnd());
        turn(dialogue, engine, question, 50_000);
        assertEquals(ContextualDialogue.Event.CANCELLED, turn(dialogue, engine, "джарвис отмена", 50_500).event());
        assertTrue(dialogue.status(50_501).offered().isEmpty());
        turn(dialogue, engine, question, 75_000);
        dialogue.end(ContextualDialogue.End.MANUAL_RESET, 75_001);
        assertEquals(ContextualDialogue.End.MANUAL_RESET, turn(dialogue, engine, date, 75_050).priorEnd());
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
            assertTrue(dialogue.status(100_080).offered().isEmpty());
        }
    }

    @Test public void readyBeforeExpiryAllowsOneReplyOnlyUpToTheFixedHardDeadline() throws Exception {
        var engine = activeV7();
        var dialogue = new ContextualDialogue();
        String question = LabScore.Scenario.CONTEXT_TIME_DATE.reference;
        String date = LabScore.Scenario.CONTEXT_SELECT_DATE.reference;
        turn(dialogue, engine, question, 0);
        var ticket = dialogue.captureRequested(19_800);
        dialogue.captureReady(ticket, 19_999);
        assertEquals(1, dialogue.status(19_999).remainingMs());
        assertTrue(dialogue.status(20_000).finishing());
        assertEquals(5_000, dialogue.status(20_000).remainingMs());
        assertEquals(ContextualDialogue.Event.RESOLVED, dialogue.turn(ticket, date, semantic(engine, date), 24_999).event());
        assertEquals(ContextualDialogue.Event.STALE_REPLY, dialogue.turn(ticket, date, semantic(engine, date), 25_000).event());

        turn(dialogue, engine, question, 30_000);
        var expired = dialogue.captureRequested(49_800);
        dialogue.captureReady(expired, 50_000);
        assertEquals(ContextualDialogue.End.TIMEOUT, dialogue.status(50_000).lastEnd());
        assertEquals(ContextualDialogue.Event.STALE_REPLY, dialogue.turn(expired, question, semantic(engine, question), 50_050).event());
        assertTrue(dialogue.status(50_100).offered().isEmpty());

        turn(dialogue, engine, question, 60_000);
        var tookTooLong = dialogue.captureRequested(79_000);
        dialogue.captureReady(tookTooLong, 79_200);
        var result = dialogue.turn(tookTooLong, date, semantic(engine, date), 85_000);
        assertEquals(ContextualDialogue.End.TIMEOUT, result.priorEnd());
        assertEquals(ContextualDialogue.Event.STALE_REPLY, result.event());
        assertEquals(REJECT, result.decision().disposition());
    }

    @Test public void aStaleReplyCannotConsumeANewerDialogueAndResetEvidenceIsSingleUse() throws Exception {
        var engine = activeV7();
        var dialogue = new ContextualDialogue();
        String question = LabScore.Scenario.CONTEXT_TIME_DATE.reference;
        String date = LabScore.Scenario.CONTEXT_SELECT_DATE.reference;
        turn(dialogue, engine, question, 0);
        var old = dialogue.captureRequested(50);
        dialogue.captureReady(old, 60);
        dialogue.end(ContextualDialogue.End.BACKGROUND, 200);
        assertEquals(ContextualDialogue.End.BACKGROUND, turn(dialogue, engine, date, 300).priorEnd());
        assertNull(turn(dialogue, engine, date, 310).priorEnd());
        turn(dialogue, engine, question, 400);
        assertEquals(ContextualDialogue.Event.STALE_REPLY, dialogue.turn(old, date, semantic(engine, date), 500).event());
        assertEquals(2, dialogue.status(550).offered().size());
        assertEquals(ContextualDialogue.Event.RESOLVED, turn(dialogue, engine, date, 600).event());
        var openedIds = dialogue.trace().events().stream().filter(event -> event.phase() == ContextualDialogue.Phase.OPENED)
                .map(ContextualDialogue.Entry::sessionId).toList();
        assertEquals(List.of(1L, 2L), openedIds);
    }

    @Test public void timelineKeepsTheLatestEventsWithoutLosingClosureTotals() throws Exception {
        var engine = activeV7();
        var dialogue = new ContextualDialogue();
        String question = LabScore.Scenario.CONTEXT_TIME_DATE.reference;
        var semantic = semantic(engine, question);
        for (int session = 0; session < 250; session++) {
            long time = session * 30_000L;
            dialogue.turn(null, question, semantic, time);
            dialogue.status(time + 23_000);
        }
        var trace = dialogue.trace();
        assertEquals(500, trace.revision());
        assertEquals(384, trace.events().size());
        assertEquals(116, trace.dropped());
        assertEquals(250, trace.endings().get(ContextualDialogue.End.TIMEOUT).longValue());
        assertEquals(20_000, trace.events().get(trace.events().size() - 1).offsetMs());
    }

    static IntentEngine activeV7() throws Exception {
        return SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), SemanticProfileTest.bundle("latest.jarlib"),
                SemanticProfileTest.builtIn());
    }

    private static IntentEngine.Decision semantic(IntentEngine engine, String text) {
        return engine.evaluate(text, 85)[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
    }

    private static ContextualDialogue.Result turn(ContextualDialogue dialogue, IntentEngine engine, String text, long time) {
        var ticket = dialogue.captureRequested(time);
        dialogue.captureReady(ticket, time);
        return dialogue.turn(ticket, text, semantic(engine, text), time);
    }
}
