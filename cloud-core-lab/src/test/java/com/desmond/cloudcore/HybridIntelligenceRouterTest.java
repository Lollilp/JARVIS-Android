package com.desmond.cloudcore;

import static com.desmond.cloudcore.HybridIntelligenceRouter.Disposition.*;
import static com.desmond.cloudcore.HybridIntelligenceRouter.Reason.*;
import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class HybridIntelligenceRouterTest {
    private IntentEngine engine;

    @Before public void library() throws Exception {
        engine = ContextualDialogueTest.activeV7();
    }

    @Test public void independentPhrasesExerciseLocalAndOptInRoutesOnTheSameInput() throws Exception {
        var counts = new EnumMap<HybridIntelligenceRouter.Reason, Integer>(HybridIntelligenceRouter.Reason.class);
        try (var input = getClass().getResourceAsStream("/hybrid.tsv")) {
            assertNotNull(input);
            var reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null;) {
                var columns = line.split("\t");
                var source = HybridIntelligenceRouter.Reason.valueOf(columns[0]);
                var local = route(columns[2], false);
                var optional = route(columns[2], true);
                assertEquals(line, source, local.reason());
                switch (source) {
                    case LOCAL_MORPHOLOGY, LOCAL_SEMANTIC -> {
                        assertEquals(line, ACCEPT, local.disposition());
                        assertEquals(line, columns[1], local.intent().id());
                    }
                    case CONTEXT_CLARIFICATION -> assertEquals(line, CLARIFICATION_REQUIRED, local.disposition());
                    case LOCAL_GUARD -> {
                        assertEquals(line, REJECT, local.disposition());
                        assertEquals(line, columns[1], local.detail().name());
                    }
                    default -> fail(line);
                }
                if (source == LOCAL_SEMANTIC) {
                    assertEquals(line, NEEDS_CLOUD, optional.disposition());
                    assertEquals(line, SEMANTIC_REVIEW, optional.reason());
                    assertEquals(line, local.intent(), optional.intent());
                } else assertEquals(line, local, optional);
                counts.merge(source, 1, Integer::sum);
            }
        }
        assertEquals(Map.of(LOCAL_MORPHOLOGY, 4, LOCAL_SEMANTIC, 6, CONTEXT_CLARIFICATION, 4, LOCAL_GUARD, 10), counts);
    }

    @Test public void aFuzzyCandidateAndACloudResponseCannotRescueALocalRefusal() {
        var hypotheses = engine.evaluate("джарвис собщения", 85);
        assertNotNull(hypotheses[IntentEngine.Profile.FUZZY.ordinal()].candidate());
        for (String line : List.of("дарвис сообщения", "джарвис не открывай входящие",
                "джарвис перешли входящие", "джарвис входящие или время", "джарвис собщения")) {
            var rejected = route(line, true);
            assertEquals(line, REJECT, rejected.disposition());
            assertSame(rejected, HybridIntelligenceRouter.confirm(rejected, review("джарвис сообщения", false)));
        }
    }

    @Test public void cloudCanConfirmOnlyTheSameIntentAndTheLocalGatesApplyAgain() {
        var pending = route("джарвис отобрази входящие сообщения", true);
        assertEquals(NEEDS_CLOUD, pending.disposition());
        assertEquals(CLOUD_CONFIRMED, HybridIntelligenceRouter.confirm(pending, review("джарвис сообщения", false)).reason());
        var disagreed = HybridIntelligenceRouter.confirm(pending, review("джарвис который час", false));
        assertEquals(REJECT, disagreed.disposition());
        assertEquals(CLOUD_DISAGREEMENT, disagreed.reason());
        for (String line : List.of("дарвис сообщения", "джарвис не открывай входящие",
                "джарвис перешли входящие", "джарвис входящие или время", "джарвис собщения",
                "джарвис подскажи свежие сведения", "джарвис отобрази входящее сообщения")) {
            var rejected = HybridIntelligenceRouter.confirm(pending, review(line, false));
            assertEquals(line, REJECT, rejected.disposition());
            assertEquals(line, CLOUD_GUARD, rejected.reason());
        }
        var mock = HybridIntelligenceRouter.confirm(pending, review("джарвис сообщения", true));
        assertEquals(NEEDS_CLOUD, mock.disposition());
        assertEquals(CLOUD_MOCK, mock.reason());
        assertEquals(CLOUD_ERROR, HybridIntelligenceRouter.confirm(pending,
                TrialRunner.Result.failed(TrialRunner.Variant.NONE, TrialRunner.Error.TIMEOUT, 2000)).reason());
    }

    @Test public void anIndependentShortMorphologicalCommandCannotResurrectAClosedReply() {
        String messages = "джарвис сообщения";
        assertEquals(LOCAL_MORPHOLOGY, route(messages, true).reason());
        var context = new ContextualDialogue();
        String question = LabScore.Scenario.CONTEXT_DEVICE.reference;
        var ready = engine.evaluate(question, 85);
        context.turn(null, question, ready[3].decision(), 0);
        var ticket = context.captureRequested(19_000);
        context.captureReady(ticket, 19_200);
        var outcomes = engine.evaluate(messages, 85);
        var result = context.turn(ticket, messages, outcomes[3].decision(), 25_000);
        var hybrid = HybridIntelligenceRouter.route(outcomes, result, true);
        assertEquals(REJECT, hybrid.disposition());
        assertEquals(CONTEXT_REFUSED, hybrid.reason());
        assertEquals(IntentEngine.Reason.CONTEXT_STALE_REPLY, hybrid.detail());
        assertEquals(ContextualDialogue.End.TIMEOUT, result.priorEnd());
    }

    private HybridIntelligenceRouter.Decision route(String text, boolean cloudReview) {
        var outcomes = engine.evaluate(text, 85);
        var context = new ContextualDialogue().turn(null, text, outcomes[3].decision(), 0);
        return HybridIntelligenceRouter.route(outcomes, context, cloudReview);
    }

    private TrialRunner.Result review(String text, boolean mock) {
        var scenario = LabScore.Scenario.SEMANTIC_INBOX;
        return TrialRunner.Result.recognized(TrialRunner.Variant.NONE, LabScore.evaluate(scenario, text), 50,
                new TrialRunner.CloudReplyTimes(mock, 5, 10, 0, false, 0), engine, 85);
    }
}
