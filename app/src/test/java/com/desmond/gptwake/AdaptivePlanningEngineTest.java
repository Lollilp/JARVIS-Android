package com.desmond.gptwake;

import com.desmond.gptwake.AdaptivePlanningEngine.Status;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.Test;

import static com.desmond.gptwake.AdaptivePlanningEngine.Status.*;
import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.GoalStep.Id.*;
import static org.junit.Assert.*;

public class AdaptivePlanningEngineTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2030-02-09T10:00:00Z");
    private final AdaptivePlanningEngine.Review review = new AdaptivePlanningEngine.Review(AdaptivePlanningEngine.selectiveEnabled(), false);
    private final CoreGoalSession base = firstPlan();
    private final TestContext context = new TestContext(base);

    @Test public void previewExplainsTheChangedRouteWithoutWritingOrReplacingTheBase() {
        assertSame(base, preview().session());
        var candidate = review.candidate();
        assertSame(base.goalPlan(), candidate.base());
        assertEquals(2, candidate.analysis().plan().version());
        assertEquals(base.goalPlan().planId(), candidate.analysis().plan().planId());
        assertEquals(PREPARE_PHONE, candidate.analysis().plan().goalId());
        assertTrue(candidate.difference().changes().observedCharge());
        assertTrue(candidate.difference().affected().containsAll(java.util.List.of(CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY)));
        assertTrue(candidate.difference().dependenciesChanged().contains(CONFIRM_MANUALLY));
        assertTrue(candidate.difference().risksChanged().contains(CHARGE));
        assertTrue(candidate.difference().criticalPathChanged());
        assertTrue(candidate.difference().alternativesChanged());
        assertEquals(BuildConfig.CORE_SELECTIVE_REPLANNING, candidate.selectiveComparison() != null);
        assertEquals(1, context.reads);
        assertEquals(0, context.writes);
        assertSame(base, context.stored);
    }

    @Test public void confirmationPreservesTwoVersionsAndConsumesTheToken() {
        preview();
        var candidate = review.candidate();
        context.now = NOW.plusSeconds(4);
        context.tick += 4_000;
        var outcome = review.confirm(candidate.id(), base, context);
        var next = outcome.session();
        assertEquals(ACCEPTED, outcome.status());
        assertSame(candidate.analysis().plan(), next.goalPlan());
        assertSame(base.goalPlan(), next.previousGoalPlan());
        assertEquals(1, context.writes);
        assertEquals(2, context.reads);
        assertNull(review.candidate());
        assertEquals(INVALID_CANDIDATE, review.confirm(candidate.id(), next, context).status());
        assertEquals(1, context.writes);
        assertEquals(2, context.reads);
        var restored = CoreGoalSession.restore(next.save(), next.saveHistory());
        assertEquals(next.goalPlan(), restored.historicalGoalPlan());
        assertEquals(base.goalPlan(), restored.previousGoalPlan());
        assertNull(restored.goalPlan());
    }

    @Test public void duplicateRequestReusesTheCurrentTokenAndDoesNotReadAgain() {
        preview();
        UUID original = review.candidate().id();
        assertEquals(PREVIEW, preview().status());
        assertEquals(original, review.candidate().id());
        assertEquals(1, context.reads);
    }

    @Test public void conflictingCardCannotSaveAfterTheFirstCandidateWasAccepted() {
        preview();
        var second = new AdaptivePlanningEngine.Review(AdaptivePlanningEngine.selectiveEnabled(), false);
        assertEquals(PREVIEW, second.preview(base, context).status());
        assertNotEquals(review.candidate().id(), second.candidate().id());
        assertEquals(ACCEPTED, review.confirm(review.candidate().id(), base, context).status());
        assertEquals(CONFLICT, second.confirm(second.candidate().id(), base, context).status());
        assertEquals(1, context.writes);
        assertEquals(3, context.reads);
    }

    @Test public void changedStoreDuringRevalidationPreventsAtomicCommit() {
        preview();
        var candidate = review.candidate();
        context.onRead = () -> context.stored = base.editMinimum("55");
        assertEquals(CONFLICT, review.confirm(candidate.id(), base, context).status());
        assertEquals("55", context.stored.minimum());
        assertEquals(base.goalPlan(), context.stored.historicalGoalPlan());
        assertEquals(0, context.writes);
    }

    @Test public void editedInputsAndADifferentGoalInstanceInvalidateTheCandidate() {
        preview();
        assertEquals(CONFLICT, review.confirm(review.candidate().id(), base.editMinimum("55"), context).status());
        preview();
        assertEquals(CONFLICT, review.confirm(review.candidate().id(), firstPlan(), context).status());
        preview();
        assertEquals(CONFLICT, review.confirm(review.candidate().id(), CoreGoalSession.empty(), context).status());
        assertEquals(3, context.reads);
        assertEquals(0, context.writes);
    }

    @Test public void invalidIdAndRestartCannotConfirmAnInMemoryCandidate() {
        preview();
        var candidate = review.candidate();
        assertEquals(INVALID_CANDIDATE, review.confirm(UUID.randomUUID(), base, context).status());
        assertSame(candidate, review.candidate());
        var restored = CoreGoalSession.restore(base.save(), base.saveHistory());
        var reopened = new AdaptivePlanningEngine.Review(AdaptivePlanningEngine.selectiveEnabled(), false);
        assertEquals(INVALID_CANDIDATE, reopened.confirm(candidate.id(), restored, context).status());
        assertEquals(base.goalPlan(), restored.historicalGoalPlan());
        assertEquals(0, context.writes);
    }

    @Test public void cancellationDuringPreviewOrConfirmNeverPublishesAPlan() {
        context.onRead = review::cancel;
        assertEquals(CANCELLED, review.preview(base, context).status());
        assertNull(review.candidate());
        context.onRead = () -> {};
        preview();
        UUID id = review.candidate().id();
        review.cancel();
        assertEquals(INVALID_CANDIDATE, review.confirm(id, base, context).status());
        preview();
        context.onRead = review::cancel;
        assertEquals(CANCELLED, review.confirm(review.candidate().id(), base, context).status());
        assertSame(base, context.stored);
        assertEquals(0, context.writes);
    }

    @Test public void expiredCandidateAndClockRollbackFailBeforeReadingBattery() {
        preview();
        context.tick += 60_000;
        var stale = review.confirm(review.candidate().id(), base, context);
        assertEquals(STALE, stale.status());
        assertSame(base, stale.session());
        if (BuildConfig.CORE_SELECTIVE_REPLANNING) {
            assertEquals(SelectiveReplanning.Kind.SNAPSHOT_STALE, stale.contextChange().kind());
            assertEquals(SelectiveReplanning.Freshness.STALE, stale.contextChange().freshness());
            assertEquals(SelectiveReplanning.Source.DEVICE_CLOCK, stale.contextChange().source());
            assertEquals(context.now, stale.contextChange().observedAt());
        } else {
            assertNull(stale.contextChange());
        }
        preview();
        context.now = NOW.minusSeconds(1);
        assertEquals(STALE, review.confirm(review.candidate().id(), base, context).status());
        assertEquals(2, context.reads);
        assertEquals(0, context.writes);
    }

    @Test public void expirationWhileRecheckingRejectsWithoutSaving() {
        preview();
        context.onRead = () -> context.tick += 60_000;
        assertEquals(STALE, review.confirm(review.candidate().id(), base, context).status());
        assertEquals(2, context.reads);
        assertEquals(0, context.writes);
    }

    @Test public void changedChargeBlocksConfirmationEvenWithinTheSameThreshold() {
        preview();
        context.charge = OptionalInt.of(41);
        assertEquals(CONTEXT_CHANGED, review.confirm(review.candidate().id(), base, context).status());
        assertEquals(2, context.reads);
        assertEquals(0, context.writes);
        assertSame(base, context.stored);
    }

    @Test public void unknownChargeAndLateDeadlineCanBeReviewedButNotAccepted() {
        context.charge = OptionalInt.empty();
        preview();
        assertEquals(NEEDS_CHARGE, review.candidate().blocker());
        assertEquals(2, review.candidate().analysis().scenarios().size());
        assertEquals(NEEDS_CHARGE, review.confirm(review.candidate().id(), base, context).status());
        context.charge = OptionalInt.of(75);
        context.now = NOW.plusMinutes(56);
        preview();
        assertEquals(NEEDS_DEADLINE, review.candidate().blocker());
        assertEquals(NEEDS_DEADLINE, review.confirm(review.candidate().id(), base, context).status());
        assertEquals(2, context.reads);
        assertEquals(0, context.writes);
    }

    @Test public void storageFailureConsumesTheTokenAndKeepsOldVersionVisible() {
        preview();
        UUID id = review.candidate().id();
        context.storageFails = true;
        var outcome = review.confirm(id, base, context);
        assertEquals(STORAGE_UNAVAILABLE, outcome.status());
        assertSame(base, outcome.session());
        assertSame(base, context.stored);
        assertEquals(INVALID_CANDIDATE, review.confirm(id, base, context).status());
    }

    @Test public void strategyCommitRequiresTheCurrentSelectionAndWritesItOnlyAfterConfirmation() {
        var review = new AdaptivePlanningEngine.Review(true, true);
        context.charge = OptionalInt.of(75);
        var preview = review.preview(base, context);
        assertSame(base, preview.session());
        var candidate = review.candidate();
        assertEquals(2, candidate.strategies().options().size());
        assertEquals(STRATEGY_SELECTION_REQUIRED, review.confirm(candidate.id(), base, context).status());
        var earlier = review.select(candidate.id(), StrategyEvaluationEngine.Route.REQUIRED);
        var selected = review.select(candidate.id(), StrategyEvaluationEngine.Route.WITH_CHECK);
        assertEquals(STRATEGY_SELECTION_REQUIRED, review.confirm(candidate.id(), earlier.id(), base, context).status());
        assertEquals(0, context.writes);
        var accepted = review.confirm(candidate.id(), selected.id(), base, context);
        assertEquals(ACCEPTED, accepted.status());
        assertEquals(StrategyEvaluationEngine.Route.WITH_CHECK, accepted.session().latestStrategy().route());
        assertSame(base.goalPlan(), accepted.session().previousGoalPlan());
        assertEquals(1, context.writes);
        assertEquals(INVALID_CANDIDATE, review.confirm(candidate.id(), selected.id(), base, context).status());
    }

    @Test public void strategyConfirmationRefusesCancellationExpiryAndCompetingVersions() {
        var review = new AdaptivePlanningEngine.Review(true, true);
        context.charge = OptionalInt.of(75);
        review.preview(base, context);
        var candidate = review.candidate().id();
        var selected = review.select(candidate, StrategyEvaluationEngine.Route.REQUIRED);
        review.cancel();
        assertEquals(INVALID_CANDIDATE, review.confirm(candidate, selected.id(), base, context).status());

        review.preview(base, context);
        candidate = review.candidate().id();
        selected = review.select(candidate, StrategyEvaluationEngine.Route.REQUIRED);
        context.tick += 60_000;
        assertEquals(STALE, review.confirm(candidate, selected.id(), base, context).status());

        review.preview(base, context);
        candidate = review.candidate().id();
        selected = review.select(candidate, StrategyEvaluationEngine.Route.REQUIRED);
        context.stored = base.editMinimum("65");
        assertEquals(CONFLICT, review.confirm(candidate, selected.id(), base, context).status());
        assertEquals(0, context.writes);
    }

    @Test public void strategyConfirmationRefusesChangedReadingsAndUnavailableChargingRoutes() {
        var review = new AdaptivePlanningEngine.Review(true, true);
        context.charge = OptionalInt.of(75);
        review.preview(base, context);
        var candidate = review.candidate().id();
        var selected = review.select(candidate, StrategyEvaluationEngine.Route.REQUIRED);
        context.charge = OptionalInt.of(74);
        assertEquals(CONTEXT_CHANGED, review.confirm(candidate, selected.id(), base, context).status());
        context.charge = OptionalInt.of(40);
        review.preview(base, context);
        assertNull(review.select(review.candidate().id(), StrategyEvaluationEngine.Route.REQUIRED));
        assertEquals(STRATEGY_UNAVAILABLE, review.confirm(review.candidate().id(), base, context).status());
        assertEquals(0, context.writes);
    }

    private AdaptivePlanningEngine.Outcome preview() {
        var result = review.preview(base, context);
        assertEquals(PREVIEW, result.status());
        return result;
    }

    private static CoreGoalSession firstPlan() {
        return CoreGoalSession.start(PREPARE_PHONE).editDeparture("2030-02-09 11:00").editMinimum("60")
                .requestPlan((departure, minimum) -> capture(departure, minimum, NOW, OptionalInt.of(75)), 1, true);
    }

    private static CorePhonePlanning.Result capture(String departure, String minimum, ZonedDateTime now, OptionalInt charge) {
        return CorePhonePlanning.capture(departure, minimum, Clock.fixed(now.toInstant(), now.getZone()),
                () -> true, () -> charge);
    }

    private static final class TestContext implements AdaptivePlanningEngine.Context {
        private CoreGoalSession stored;
        private OptionalInt charge = OptionalInt.of(42);
        private long tick = 1_000;
        private ZonedDateTime now = NOW;
        private int reads;
        private int writes;
        private boolean storageFails;
        private Runnable onRead = () -> {};

        private TestContext(CoreGoalSession stored) { this.stored = stored; }
        @Override public boolean permitted() { return true; }
        @Override public long elapsed() { return tick; }
        @Override public ZonedDateTime now() { return now; }
        @Override public CorePhonePlanning.Result read(CoreGoalSession session) {
            reads++;
            var result = capture(session.departure(), session.minimum(), now, charge);
            onRead.run();
            return result;
        }
        @Override public Status verifyStored(CoreGoalSession expected) {
            return stored == expected ? ACCEPTED : CONFLICT;
        }
        @Override public Status store(CoreGoalSession expected, CoreGoalSession next) {
            if (verifyStored(expected) != ACCEPTED) return CONFLICT;
            if (storageFails) return STORAGE_UNAVAILABLE;
            stored = next;
            writes++;
            return ACCEPTED;
        }
    }
}
