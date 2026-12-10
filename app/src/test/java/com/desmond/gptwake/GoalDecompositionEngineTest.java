package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import com.desmond.gptwake.CoreGoalSession.Question;
import com.desmond.gptwake.GoalStep.Dependency;
import com.desmond.gptwake.GoalStep.Id;
import com.desmond.gptwake.GoalStep.Input;
import java.time.Clock;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.Test;

import static com.desmond.gptwake.GoalStep.Condition.*;
import static com.desmond.gptwake.GoalStep.Id.*;
import static com.desmond.gptwake.GoalStep.Type.*;
import static org.junit.Assert.*;

public class GoalDecompositionEngineTest {
    private static final Goal GOAL = Goal.PREPARE_PHONE;
    private static final String DEPARTURE = "2026-12-10 18:00";
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 10, 17, 30, 0, 0,
            ZoneId.of("Europe/Moscow"));

    @Test public void reportsEveryMissingParameterAndLeavesTheReaderUntouched() {
        assertEquals(List.of(Question.GOAL), GoalDecompositionEngine.missingParameters(CoreGoalSession.empty()));
        var session = CoreGoalSession.start(GOAL);
        assertEquals(List.of(Question.DEPARTURE, Question.MINIMUM), GoalDecompositionEngine.missingParameters(session));
        assertEquals(List.of(Question.DEPARTURE), GoalDecompositionEngine.missingParameters(session.editMinimum("60")));
        session = session.editDeparture(DEPARTURE);
        assertEquals(List.of(Question.MINIMUM), GoalDecompositionEngine.missingParameters(session));
        assertSame(session, session.requestPlan((departure, minimum) -> {
            throw new AssertionError("Missing input must not cause a snapshot read");
        }, 0, true));
    }

    @Test public void sufficientChargeIncludesAnOptionalNonBlockingCheck() {
        var plan = graph(OptionalInt.of(60));
        assertEquals(GOAL, plan.goalId());
        assertEquals(1L, plan.version());
        assertEquals(NOW.toInstant(), plan.createdAt());
        assertEquals(plan.createdAt(), plan.updatedAt());
        assertEquals(GoalPlan.Status.MANUAL_CONFIRMATION, plan.overallStatus());
        assertEquals(List.of(REVIEW_DEADLINE, CONFIRM_MANUALLY, VERIFY_INDICATOR), ids(plan));
        assertEquals(REQUIRED, step(plan, REVIEW_DEADLINE).type());
        assertEquals(GoalStep.Status.READY, step(plan, REVIEW_DEADLINE).status());
        assertEquals(OPTIONAL, step(plan, VERIFY_INDICATOR).type());
        var confirm = step(plan, CONFIRM_MANUALLY);
        assertEquals(List.of(new Dependency(REVIEW_DEADLINE, false)), confirm.dependencies());
        assertEquals(VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE, confirm.readinessCondition());
        assertEquals(GoalStep.Status.WAITING, confirm.status());
        for (var node : plan.steps()) assertEquals(GOAL, node.goalId());
        assertThrows(UnsupportedOperationException.class, () -> plan.steps().clear());
    }

    @Test public void lowChargeRequiresChargingAndRecheckingBeforeConfirmation() {
        var plan = graph(OptionalInt.of(59));
        assertEquals(GoalPlan.Status.CHARGING_RECOMMENDED, plan.overallStatus());
        assertEquals(List.of(REVIEW_DEADLINE, CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), ids(plan));
        assertEquals(List.of(Input.MINIMUM, Input.OBSERVED_CHARGE), step(plan, CHARGE).inputs());
        assertEquals(List.of(new Dependency(REVIEW_DEADLINE, false)), step(plan, CHARGE).dependencies());
        assertEquals(List.of(new Dependency(CHARGE, false)), step(plan, RECHECK_CHARGE).dependencies());
        assertEquals(List.of(new Dependency(RECHECK_CHARGE, false)), step(plan, CONFIRM_MANUALLY).dependencies());
        assertEquals(GoalStep.Rationale.LOW_CHARGE, step(plan, CHARGE).rationale());
    }

    @Test public void unknownChargeRequiresAManualCheckAndOnlyActivatesChargingBelowTheMinimum() {
        var plan = graph(OptionalInt.empty());
        assertEquals(GoalPlan.Status.CHARGE_UNVERIFIED, plan.overallStatus());
        assertTrue(plan.sourceSnapshot().observedCharge().isEmpty());
        assertEquals(List.of(REVIEW_DEADLINE, CHECK_CHARGE, CHARGE_IF_BELOW, RECHECK_CHARGE, CONFIRM_MANUALLY),
                ids(plan));
        for (Id id : List.of(CHARGE_IF_BELOW, RECHECK_CHARGE)) {
            var step = step(plan, id);
            assertEquals(CONDITIONAL, step.type());
            assertEquals(MANUAL_CHECK_BELOW_MINIMUM, step.activationCondition());
            assertEquals(GoalStep.Status.CONDITIONAL, step.status());
        }
        assertEquals(List.of(new Dependency(CHECK_CHARGE, false), new Dependency(RECHECK_CHARGE, true)),
                step(plan, CONFIRM_MANUALLY).dependencies());
    }

    @Test public void departureBoundariesFollowTheUnchangedPlannerBeforeChargeAdvice() {
        for (int seconds : new int[]{-1, 0, 299}) {
            var plan = GoalDecompositionEngine.decompose(GOAL,
                    snapshot(OptionalInt.of(0), NOW.plusSeconds(seconds), NOW, 60), null);
            assertEquals(GoalPlan.Status.REVIEW_REQUIRED, plan.overallStatus());
            assertEquals(List.of(REVIEW_DEADLINE, REVISE_DEADLINE), ids(plan));
            assertEquals(List.of(new Dependency(REVIEW_DEADLINE, false)), step(plan, REVISE_DEADLINE).dependencies());
        }
        var boundary = GoalDecompositionEngine.decompose(GOAL,
                snapshot(OptionalInt.of(0), NOW.plusMinutes(5), NOW, 60), null);
        assertEquals(GoalPlan.Status.CHARGING_RECOMMENDED, boundary.overallStatus());
    }

    @Test public void validatesDependenciesAndOrdersIndependentStepsDeterministically() {
        var plan = graph(OptionalInt.of(70));
        var review = step(plan, REVIEW_DEADLINE);
        var confirm = step(plan, CONFIRM_MANUALLY);
        var optional = step(plan, VERIFY_INDICATOR);
        assertEquals(List.of(review, confirm, optional),
                GoalDecompositionEngine.order(GOAL, List.of(confirm, review, optional)));
        assertThrows(IllegalArgumentException.class, () -> GoalDecompositionEngine.order(GOAL, List.of(confirm)));
        assertThrows(IllegalArgumentException.class, () -> GoalDecompositionEngine.order(GOAL, List.of(review, review)));
        assertThrows(IllegalArgumentException.class, () -> GoalDecompositionEngine.order(GOAL,
                List.of(withDependencies(review, CONFIRM_MANUALLY), confirm)));
        assertThrows(IllegalArgumentException.class, () -> GoalDecompositionEngine.order(GOAL,
                List.of(withDependencies(review, REVIEW_DEADLINE))));
        assertThrows(IllegalArgumentException.class, () -> GoalDecompositionEngine.order(GOAL,
                List.of(withDependencies(review, VERIFY_INDICATOR), optional)));
        assertThrows(IllegalArgumentException.class, () -> GoalDecompositionEngine.order(GOAL,
                List.of(review, withDependencies(confirm, REVIEW_DEADLINE, REVIEW_DEADLINE))));
    }

    @Test public void revisionRetainsIdentityAndPreviousGraphAndExplainsChanges() {
        var firstSession = request(complete(), OptionalInt.of(24), NOW, 0);
        var first = firstSession.goalPlan();
        var edited = firstSession.editMinimum("65");
        assertNull(edited.goalPlan());
        var second = request(edited, OptionalInt.of(65), NOW.plusSeconds(10), 10_000);
        var revised = second.goalPlan();
        assertSame(first, second.previousGoalPlan());
        assertEquals(first.planId(), revised.planId());
        assertEquals(GOAL, revised.goalId());
        assertEquals(2L, revised.version());
        assertEquals(first.createdAt(), revised.createdAt());
        assertEquals(NOW.plusSeconds(10).toInstant(), revised.updatedAt());
        var diff = revised.changesFrom(first);
        assertFalse(diff.departure());
        assertTrue(diff.minimum());
        assertTrue(diff.observedCharge());
        assertTrue(diff.warnings());
        assertEquals(List.of(VERIFY_INDICATOR), diff.added());
        assertEquals(List.of(CHARGE, RECHECK_CHARGE), diff.removed());
        assertEquals(List.of(CONFIRM_MANUALLY), diff.changed());
        assertThrows(IllegalArgumentException.class, () -> first.changesFrom(revised));

        var third = request(second, OptionalInt.of(65), NOW.plusSeconds(20), 20_000);
        assertSame(revised, third.previousGoalPlan());
        assertEquals(3L, third.goalPlan().version());
        assertTrue(third.goalPlan().changesFrom(revised).changed().isEmpty());
        assertFalse(third.goalPlan().changesFrom(revised).warnings());
    }

    @Test public void revisedWarningsAreVisibleEvenWhenStepsAndInputsStayTheSame() {
        var nearDeadline = NOW.plusMinutes(27);
        var before = request(complete(), OptionalInt.of(80), nearDeadline, 0);
        var after = request(before, OptionalInt.of(80), nearDeadline.plusMinutes(3), 180_000);
        var diff = after.goalPlan().changesFrom(before.goalPlan());
        assertTrue(diff.warnings());
        assertFalse(diff.departure());
        assertFalse(diff.observedCharge());
        assertTrue(diff.added().isEmpty());
        assertTrue(diff.removed().isEmpty());
        assertTrue(diff.changed().isEmpty());
    }

    @Test public void staleAndFailedAttemptsHideAdviceWithoutPublishingARevision() {
        var captured = request(complete(), OptionalInt.of(24), NOW, 0);
        var stale = captured.expire(60_000, NOW.plusMinutes(1));
        assertNull(stale.goalPlan());
        assertNull(stale.previousGoalPlan());
        assertTrue(stale.refreshRequired());
        var draft = CoreGoalSession.restore(stale.save());
        assertNull(draft.goalPlan());
        assertNull(draft.previousGoalPlan());
        var resumed = CoreGoalSession.restore(stale.save(), stale.saveHistory());
        assertEquals(captured.goalPlan(), resumed.historicalGoalPlan());
        var denied = resumed.requestPlan((departure, minimum) ->
                new CorePhonePlanning.Result(null, DeparturePlanner.InputError.UNAVAILABLE), 61_000, true);
        assertNull(denied.goalPlan());
        assertTrue(denied.refreshRequired());
        var recovered = request(denied, OptionalInt.of(70), NOW.plusMinutes(2), 120_000);
        assertEquals(2L, recovered.goalPlan().version());
        assertEquals(captured.goalPlan(), recovered.previousGoalPlan());
        var restarted = request(draft, OptionalInt.of(70), NOW.plusMinutes(2), 120_000);
        assertEquals(1L, restarted.goalPlan().version());
        assertNotEquals(captured.goalPlan().planId(), restarted.goalPlan().planId());
        assertNull(restarted.previousGoalPlan());
        assertNull(CoreGoalSession.restore(null, stale.saveHistory()).goal());
    }

    @Test public void historyRoundTripsTwoVersionsAndRejectsCorruptOrUnrelatedSnapshots() {
        var first = request(complete(), OptionalInt.of(24), NOW, 0);
        var second = request(first, OptionalInt.empty(), NOW.plusSeconds(1), 1_000);
        String draft = second.save();
        String history = second.saveHistory();
        var restored = CoreGoalSession.restore(draft, history);
        assertEquals(draft, restored.save());
        assertNull(restored.goalPlan());
        assertNull(restored.nextStep());
        assertEquals(second.goalPlan(), restored.historicalGoalPlan());
        assertEquals(first.goalPlan(), restored.previousGoalPlan());
        var third = request(restored, OptionalInt.of(90), NOW.plusSeconds(2), 2_000);
        assertEquals(3L, third.goalPlan().version());
        assertEquals(first.goalPlan().planId(), third.goalPlan().planId());
        assertEquals(second.goalPlan(), third.previousGoalPlan());
        for (String invalid : List.of("2" + history.substring(1), history + "\n",
                history.replace("|60|?", "|60|-1"), history.replace("|60|24", "|101|24"))) {
            assertNull(CoreGoalSession.restore(draft, invalid).historicalGoalPlan());
            assertEquals("60", CoreGoalSession.restore(draft, invalid).minimum());
        }
        String editedDraft = draft.replace("|60|", "|65|");
        assertNull(CoreGoalSession.restore(editedDraft, history).historicalGoalPlan());
        assertEquals("65", CoreGoalSession.restore(editedDraft, history).minimum());
    }

    @Test public void explicitRequestReadsOnceAndInvalidOrDisabledPathsKeepTheirContract() {
        var reads = new AtomicInteger();
        CoreGoalSession.SnapshotReader reader = (departure, minimum) -> CorePhonePlanning.capture(
                departure, minimum, Clock.fixed(NOW.toInstant(), NOW.getZone()), () -> true, () -> {
                    reads.incrementAndGet();
                    return OptionalInt.of(60);
                });
        var invalid = complete().editMinimum("101").requestPlan(reader, 0, true);
        assertEquals(DeparturePlanner.InputError.MINIMUM, invalid.result().error());
        assertNull(invalid.goalPlan());
        assertEquals(0, reads.get());
        var off = complete().requestPlan(reader, 0, false);
        assertNotNull(off.result().plan());
        assertNull(off.goalPlan());
        var on = complete().requestPlan(reader, 0, true);
        assertNotNull(on.goalPlan());
        assertEquals(2, reads.get());
        assertEquals(off.save(), on.save());
        assertEquals(off.nextStep(), on.nextStep());
    }

    private static GoalPlan graph(OptionalInt charge) {
        return request(complete(), charge, NOW, 0).goalPlan();
    }

    private static CoreGoalSession complete() {
        return CoreGoalSession.start(GOAL).editDeparture(DEPARTURE).editMinimum("60");
    }

    private static CoreGoalSession request(CoreGoalSession session, OptionalInt charge, ZonedDateTime now, long tick) {
        return session.requestPlan((departure, minimum) -> CorePhonePlanning.capture(departure, minimum,
                Clock.fixed(now.toInstant(), now.getZone()), () -> true, () -> charge), tick, true);
    }

    private static DeparturePlanner.Plan snapshot(OptionalInt charge, ZonedDateTime deadline, ZonedDateTime now,
                                                   int minimum) {
        return DeparturePlanner.plan(new DeparturePlanner.Request(deadline, minimum, null), now, charge);
    }

    private static GoalStep step(GoalPlan plan, Id id) {
        return plan.steps().stream().filter(node -> node.stepId() == id).findFirst().orElseThrow();
    }

    private static List<Id> ids(GoalPlan plan) {
        return plan.steps().stream().map(GoalStep::stepId).collect(Collectors.toList());
    }

    private static GoalStep withDependencies(GoalStep step, Id... dependencies) {
        var edges = new java.util.ArrayList<Dependency>();
        for (var id : dependencies) edges.add(new Dependency(id, false));
        return new GoalStep(step.goalId(), step.stepId(), step.type(), edges, step.inputs(), step.activationCondition(),
                step.readinessCondition(), step.rationale());
    }
}
