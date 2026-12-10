package com.desmond.gptwake;

import com.desmond.gptwake.GoalStep.Dependency;
import com.desmond.gptwake.GoalStep.Id;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.GoalStep.Id.*;
import static org.junit.Assert.*;

public class GoalPlanAnalysisTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2030-02-09T10:00:00Z");

    @Test public void criticalPathFollowsDependenciesRatherThanDisplayOrderOrOptionalWork() {
        var plan = request(draft("2030-02-09 11:00"), OptionalInt.of(25), NOW, 1).goalPlan();
        var scenario = GoalDependencyEngine.analyze(plan).get(0);
        assertEquals(List.of(REVIEW_DEADLINE, CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), scenario.criticalPath());
        assertEquals(scenario.criticalPath(), scenario.recommended());
        assertEquals(List.of(CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), scenario.steps().get(REVIEW_DEADLINE).blockedSteps());
        assertEquals(List.of(CONFIRM_MANUALLY), scenario.steps().get(RECHECK_CHARGE).blockedSteps());
        assertTrue(scenario.steps().get(CHARGE).independentSteps().isEmpty());
    }

    @Test public void optionalVariantAddsAnIndependentCheckAndKeepsTheSameGoal() {
        var session = request(draft("2030-02-09 11:00"), OptionalInt.of(75), NOW, 1);
        var analysis = GoalPlanAnalysis.forSession(session, true);
        var scenario = analysis.scenarios().get(0);
        assertSame(session.goalPlan(), analysis.plan());
        assertEquals(PREPARE_PHONE, analysis.plan().goalId());
        assertEquals(List.of(REVIEW_DEADLINE, CONFIRM_MANUALLY), scenario.recommended());
        assertEquals(List.of(VERIFY_INDICATOR, REVIEW_DEADLINE, CONFIRM_MANUALLY), scenario.withOptionalCheck());
        assertEquals(scenario.recommended(), scenario.criticalPath());
        assertEquals(scenario.recommended(), scenario.steps().get(VERIFY_INDICATOR).independentSteps());
        assertTrue(scenario.steps().get(VERIFY_INDICATOR).blockedSteps().isEmpty());
        assertEquals(scenario, GoalDependencyEngine.analyze(session.goalPlan()).get(0));
        assertThrows(UnsupportedOperationException.class, () -> session.goalPlan().steps().clear());
    }

    @Test public void missingChargeBranchesWithoutAssumingTheManualResult() {
        var plan = request(draft("2030-02-09 11:00"), OptionalInt.empty(), NOW, 1).goalPlan();
        var branches = GoalDependencyEngine.analyze(plan);
        var enough = branches.get(0);
        var low = branches.get(1);
        assertEquals(GoalDependencyEngine.Observation.MANUAL_AT_LEAST_MINIMUM, enough.observation());
        assertEquals(List.of(REVIEW_DEADLINE, CHECK_CHARGE, CONFIRM_MANUALLY), enough.recommended());
        assertEquals(GoalDependencyEngine.State.INACTIVE, enough.steps().get(RECHECK_CHARGE).state());
        assertEquals(List.of(CHECK_CHARGE), enough.steps().get(CONFIRM_MANUALLY).prerequisites());
        assertEquals(GoalDependencyEngine.Observation.MANUAL_BELOW_MINIMUM, low.observation());
        assertEquals(List.of(REVIEW_DEADLINE, CHECK_CHARGE, CHARGE_IF_BELOW, RECHECK_CHARGE, CONFIRM_MANUALLY),
                low.criticalPath());
        assertEquals(low.criticalPath(), low.recommended());
        assertEquals(List.of(CHECK_CHARGE, RECHECK_CHARGE), low.steps().get(CONFIRM_MANUALLY).prerequisites());
        assertTrue(plan.sourceSnapshot().observedCharge().isEmpty());
    }

    @Test public void stableTopologyAndInvalidEdgesUseTheSameValidatorAsGoalPlan() {
        var plan = request(draft("2030-02-09 11:00"), OptionalInt.of(85), NOW, 1).goalPlan();
        var review = step(plan, REVIEW_DEADLINE);
        var confirm = step(plan, CONFIRM_MANUALLY);
        var optional = step(plan, VERIFY_INDICATOR);
        assertEquals(List.of(optional, review, confirm), GoalDependencyEngine.order(PREPARE_PHONE,
                List.of(confirm, optional, review)));
        assertThrows(IllegalArgumentException.class, () -> GoalDependencyEngine.order(PREPARE_PHONE,
                List.of(depend(review, CONFIRM_MANUALLY), confirm)));
        assertThrows(IllegalArgumentException.class, () -> GoalDependencyEngine.order(PREPARE_PHONE,
                List.of(review, depend(confirm, VERIFY_INDICATOR), optional)));
        assertThrows(IllegalArgumentException.class, () -> GoalDependencyEngine.order(PREPARE_PHONE, List.of(confirm)));
    }

    @Test public void contradictoryChargeGateBlocksTheStepAndItsDependents() {
        var low = request(draft("2030-02-09 11:00"), OptionalInt.of(25), NOW, 1).goalPlan();
        var high = request(draft("2030-02-09 11:00"), OptionalInt.of(75), NOW, 1).goalPlan();
        var plan = withSteps(low, List.of(step(high, REVIEW_DEADLINE), step(high, CONFIRM_MANUALLY),
                depend(step(high, VERIFY_INDICATOR), CONFIRM_MANUALLY)));
        var scenario = GoalDependencyEngine.analyze(plan).get(0);
        assertEquals(GoalDependencyEngine.State.UNREACHABLE, scenario.steps().get(CONFIRM_MANUALLY).state());
        assertEquals(GoalDependencyEngine.Block.CHARGE_WITHOUT_RECHECK, scenario.steps().get(CONFIRM_MANUALLY).block());
        assertEquals(GoalDependencyEngine.Block.UNREACHABLE_PREREQUISITE, scenario.steps().get(VERIFY_INDICATOR).block());
        assertTrue(scenario.recommended().isEmpty());
        assertTrue(scenario.withOptionalCheck().isEmpty());
        var unknown = request(draft("2030-02-09 11:00"), OptionalInt.empty(), NOW, 1).goalPlan();
        var missing = GoalDependencyEngine.analyze(withSteps(unknown, high.steps())).get(0);
        assertEquals(GoalDependencyEngine.Block.CHARGE_WITHOUT_MEASUREMENT, missing.steps().get(CONFIRM_MANUALLY).block());
    }

    @Test public void contradictoryReadinessAndInactivePrerequisitesAreReportedSeparately() {
        var high = request(draft("2030-02-09 11:00"), OptionalInt.of(75), NOW, 1).goalPlan();
        var review = step(high, REVIEW_DEADLINE);
        var confirm = step(high, CONFIRM_MANUALLY);
        var impossible = new GoalStep(confirm.goalId(), confirm.stepId(), confirm.type(), confirm.dependencies(),
                confirm.inputs(), confirm.activationCondition(), GoalStep.Condition.MANUAL_CHECK_BELOW_MINIMUM,
                confirm.rationale());
        var conflict = GoalDependencyEngine.analyze(withSteps(high, List.of(review, impossible))).get(0);
        assertEquals(GoalDependencyEngine.Block.CONDITION_NOT_MET, conflict.steps().get(CONFIRM_MANUALLY).block());
        assertTrue(conflict.recommended().isEmpty());

        var unknown = request(draft("2030-02-09 11:00"), OptionalInt.empty(), NOW, 1).goalPlan();
        var steps = new java.util.ArrayList<>(unknown.steps());
        steps.add(depend(step(high, VERIFY_INDICATOR), RECHECK_CHARGE));
        var branches = GoalDependencyEngine.analyze(withSteps(unknown, steps));
        assertEquals(GoalDependencyEngine.Block.INACTIVE_PREREQUISITE,
                branches.get(0).steps().get(VERIFY_INDICATOR).block());
        assertTrue(branches.get(0).withOptionalCheck().isEmpty());
        var low = branches.get(1);
        assertTrue(low.withOptionalCheck().indexOf(VERIFY_INDICATOR) > low.withOptionalCheck().indexOf(RECHECK_CHARGE));
    }

    @Test public void elapsedDeadlineOffersRevisionAndCannotBeBypassedByAValidGraphFromAnotherSnapshot() {
        var expired = request(draft("2030-02-09 10:00"), OptionalInt.of(75), NOW, 1).goalPlan();
        var scenario = GoalDependencyEngine.analyze(expired).get(0);
        assertTrue(scenario.deadlineRevisionRequired());
        assertEquals(List.of(REVIEW_DEADLINE, REVISE_DEADLINE), scenario.recommended());
        assertFalse(scenario.steps().containsKey(CONFIRM_MANUALLY));
        var high = request(draft("2030-02-09 11:00"), OptionalInt.of(75), NOW, 1).goalPlan();
        var wrong = GoalDependencyEngine.analyze(withSteps(expired, high.steps())).get(0);
        assertEquals(GoalDependencyEngine.Block.DEADLINE, wrong.steps().get(CONFIRM_MANUALLY).block());
        assertTrue(wrong.recommended().isEmpty());
    }

    @Test public void risksDistinguishEvidenceAndDoNotInventProbabilities() {
        var draft = draft("2030-02-09 11:00");
        var low = GoalRiskEngine.assess(request(draft, OptionalInt.of(25), NOW, 1).goalPlan());
        assertEquals(GoalRiskEngine.Hazard.LOW_CHARGE, low.get(CHARGE).hazard());
        assertEquals(GoalRiskEngine.Severity.HIGH, low.get(CHARGE).hazard().severity());
        assertEquals(GoalRiskEngine.Evidence.CONFIRMED, low.get(CHARGE).evidence());
        assertEquals(GoalRiskEngine.Evidence.UNKNOWN, low.get(RECHECK_CHARGE).evidence());
        var unknown = GoalRiskEngine.assess(request(draft, OptionalInt.empty(), NOW, 1).goalPlan());
        assertEquals(GoalRiskEngine.Evidence.UNKNOWN, unknown.get(CHECK_CHARGE).evidence());
        assertEquals(GoalRiskEngine.Evidence.POSSIBLE, unknown.get(CHARGE_IF_BELOW).evidence());
        assertEquals(GoalRiskEngine.Category.BATTERY, unknown.get(CHARGE_IF_BELOW).hazard().category());
        assertTrue(unknown.values().stream().allMatch(risk -> risk.probability().isEmpty()));
        assertTrue(low.values().stream().allMatch(risk -> risk.probability().isEmpty()));
    }

    @Test public void onlyLiveRevisionsAreAnalyzedAndRestoringHistoryDoesNotTakeNewReadings() {
        var first = request(draft("2030-02-09 11:00"), OptionalInt.empty(), NOW, 1);
        var second = request(first, OptionalInt.of(25), NOW.plusSeconds(1), 2);
        var reopened = CoreGoalSession.restore(second.save(), second.saveHistory());
        assertEquals(second.goalPlan(), reopened.historicalGoalPlan());
        assertEquals(first.goalPlan(), reopened.previousGoalPlan());
        assertNull(GoalPlanAnalysis.forSession(reopened, true));
        assertNull(GoalPlanAnalysis.forSession(second.expire(70_000, NOW.plusMinutes(2)), true));
        assertNull(GoalPlanAnalysis.forSession(second.suspend(), true));
        assertNull(GoalPlanAnalysis.forSession(second.editMinimum("55"), true));
        var revised = request(reopened, OptionalInt.of(85), NOW.plusSeconds(2), 3);
        var analysis = GoalPlanAnalysis.forSession(revised, true);
        assertEquals(first.goalPlan().planId(), analysis.plan().planId());
        assertEquals(PREPARE_PHONE, analysis.plan().goalId());
        assertEquals(3, analysis.plan().version());
        assertEquals(second.goalPlan(), revised.previousGoalPlan());
        assertEquals(List.of(REVIEW_DEADLINE, CONFIRM_MANUALLY), analysis.scenarios().get(0).recommended());
        var cancelled = CoreGoalSession.empty();
        assertNull(GoalPlanAnalysis.forSession(cancelled, true));
        assertNull(cancelled.saveHistory());
    }

    @Test public void featureFlagControlsProjectionWithoutReadingInputsOrChangingThePlan() {
        var reads = new AtomicInteger();
        var session = draft("2030-02-09 11:00").requestPlan((departure, minimum) -> {
            reads.incrementAndGet();
            return CorePhonePlanning.capture(departure, minimum, Clock.fixed(NOW.toInstant(), NOW.getZone()),
                    () -> true, () -> OptionalInt.of(75));
        }, 1, true);
        var plan = session.goalPlan();
        assertNull(GoalPlanAnalysis.forSession(session, false));
        assertSame(plan, GoalPlanAnalysis.forSession(session, true).plan());
        assertEquals(BuildConfig.CORE_GOAL_DEPENDENCY_RISK, GoalPlanAnalysis.forSession(session) != null);
        assertSame(plan, session.goalPlan());
        assertEquals(1, reads.get());
    }

    private static CoreGoalSession draft(String date) {
        return CoreGoalSession.start(PREPARE_PHONE).editDeparture(date).editMinimum("60");
    }

    private static CoreGoalSession request(CoreGoalSession session, OptionalInt charge, ZonedDateTime at, long tick) {
        return session.requestPlan((departure, minimum) -> CorePhonePlanning.capture(departure, minimum,
                Clock.fixed(at.toInstant(), at.getZone()), () -> true, () -> charge), tick, true);
    }

    private static GoalStep step(GoalPlan plan, Id id) {
        return plan.steps().stream().filter(step -> step.stepId() == id).findFirst().orElseThrow();
    }

    private static GoalStep depend(GoalStep step, Id prerequisite) {
        return new GoalStep(step.goalId(), step.stepId(), step.type(), List.of(new Dependency(prerequisite, false)),
                step.inputs(), step.activationCondition(), step.readinessCondition(), step.rationale());
    }

    private static GoalPlan withSteps(GoalPlan plan, List<GoalStep> steps) {
        return new GoalPlan(plan.planId(), plan.goalId(), plan.version(), plan.createdAt(), plan.updatedAt(),
                plan.sourceSnapshot(), steps, plan.overallStatus());
    }
}
