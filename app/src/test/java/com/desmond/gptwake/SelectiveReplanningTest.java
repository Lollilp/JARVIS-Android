package com.desmond.gptwake;

import com.desmond.gptwake.GoalDependencyEngine.Observation;
import com.desmond.gptwake.GoalStep.Id;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import org.junit.Test;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.GoalStep.Condition.ALWAYS;
import static com.desmond.gptwake.GoalStep.Id.*;
import static com.desmond.gptwake.GoalStep.Type.REQUIRED;
import static com.desmond.gptwake.SelectiveReplanning.Kind.ACTIVATION;
import static com.desmond.gptwake.SelectiveReplanning.Kind.AVAILABILITY;
import static com.desmond.gptwake.SelectiveReplanning.Kind.CHARGE_CONSTRAINT;
import static com.desmond.gptwake.SelectiveReplanning.Kind.DEPARTURE;
import static com.desmond.gptwake.SelectiveReplanning.Kind.DEPENDENCY;
import static com.desmond.gptwake.SelectiveReplanning.Kind.MINIMUM;
import static com.desmond.gptwake.SelectiveReplanning.Kind.RISK;
import static com.desmond.gptwake.SelectiveReplanning.Kind.STEP_ADDED;
import static com.desmond.gptwake.SelectiveReplanning.Kind.STEP_REMOVED;
import static org.junit.Assert.*;

public class SelectiveReplanningTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2030-02-09T10:00:00Z");

    @Test public void chargeChangeWithinTheSameRangeSkipsAllLocalRulesAndKeepsTheScenario() {
        var base = base(snapshot(NOW.plusHours(1), 60, 75));
        var next = revision(base, snapshot(NOW.plusHours(1), 60, 74));
        var baseline = GoalPlanAnalysis.prepare(base, null, null, null);
        var called = new Calls();
        var actual = called.recalculate(next, baseline);

        assertEquals(GoalPlanAnalysis.analyze(next), actual);
        assertSame(baseline.analysis().scenarios().get(0), actual.scenarios().get(0));
        assertEquals(List.of(), called.dependencies);
        assertEquals(List.of(), called.risks);
        for (int i = 0; i < next.steps().size(); i++) assertSame(base.steps().get(i), next.steps().get(i));
        var changes = SelectiveReplanning.compare(baseline.analysis(), actual);
        assertEquals(List.of(new SelectiveReplanning.Change(SelectiveReplanning.Kind.CHARGE, SelectiveReplanning.Source.DEVICE_BATTERY,
                NOW, SelectiveReplanning.Freshness.CURRENT, null, null)), changes.changes());
        assertEquals(base.steps().size(), changes.retained().size());
        assertEquals(List.of(), changes.modified());
    }

    @Test public void changedThresholdAddsAnExplainedBranchAndKeepsTheDeadlineRule() {
        var base = base(snapshot(NOW.plusHours(1), 60, 75));
        var next = revision(base, snapshot(NOW.plusHours(2), 80, 70));
        var baseline = GoalPlanAnalysis.prepare(base, null, null, null);
        var called = new Calls();
        var actual = called.recalculate(next, baseline);

        assertEquals(GoalPlanAnalysis.analyze(next), actual);
        assertEquals(List.of(Id.CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), called.dependencies);
        assertEquals(List.of(Id.CHARGE, RECHECK_CHARGE), called.risks);
        assertSame(baseline.analysis().risks().get(REVIEW_DEADLINE), actual.risks().get(REVIEW_DEADLINE));
        assertEquals(List.of(REVIEW_DEADLINE, Id.CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY),
                actual.scenarios().get(0).criticalPath());
        var comparison = SelectiveReplanning.compare(baseline.analysis(), actual);
        assertEquals(List.of(REVIEW_DEADLINE), comparison.retained());
        assertEquals(List.of(CONFIRM_MANUALLY), comparison.modified());
        assertTrue(comparison.changes().stream().map(SelectiveReplanning.Change::kind).collect(java.util.stream.Collectors.toSet())
                .containsAll(Set.of(DEPARTURE, MINIMUM, SelectiveReplanning.Kind.CHARGE, CHARGE_CONSTRAINT, STEP_ADDED, STEP_REMOVED, DEPENDENCY, RISK)));
        assertTrue(comparison.changes().stream().allMatch(change -> change.observedAt().equals(NOW)
                && change.freshness() == SelectiveReplanning.Freshness.CURRENT && change.source() != null));
        assertEquals(GoalRiskEngine.Evidence.CONFIRMED, actual.risks().get(Id.CHARGE).evidence());
    }

    @Test public void changedAncestorReevaluatesOnlyItsDescendantsAndUpdatesGlobalRelationships() {
        var snapshot = snapshot(NOW.plusHours(1), 60, 75);
        var id = UUID.randomUUID();
        var independent = step(VERIFY_INDICATOR, GoalStep.Rationale.SECOND_OPINION);
        var review = step(REVIEW_DEADLINE, GoalStep.Rationale.REVIEW_TIME);
        var check = step(CHECK_CHARGE, GoalStep.Rationale.UNKNOWN_CHARGE);
        var recheck = step(RECHECK_CHARGE, GoalStep.Rationale.CHECK_AFTER_CHARGING, Id.CHARGE);
        var finish = step(CONFIRM_MANUALLY, GoalStep.Rationale.CONFIRM_READINESS, RECHECK_CHARGE);
        var old = new GoalPlan(id, PREPARE_PHONE, 1, NOW.toInstant(), NOW.toInstant(), snapshot,
                List.of(review, check, step(Id.CHARGE, GoalStep.Rationale.LOW_CHARGE, CHECK_CHARGE), recheck, finish, independent),
                GoalPlan.Status.MANUAL_CONFIRMATION);
        var next = new GoalPlan(id, PREPARE_PHONE, 2, NOW.toInstant(), NOW.toInstant(), snapshot,
                List.of(review, check, step(Id.CHARGE, GoalStep.Rationale.LOW_CHARGE, REVIEW_DEADLINE), recheck, finish, independent),
                GoalPlan.Status.MANUAL_CONFIRMATION);
        var called = new Calls();
        var baseline = GoalPlanAnalysis.prepare(old, null, null, null);
        var result = called.recalculate(next, baseline);

        assertEquals(List.of(Id.CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), called.dependencies);
        assertEquals(List.of(), called.risks);
        assertEquals(GoalPlanAnalysis.analyze(next), result);
        assertEquals(List.of(REVIEW_DEADLINE, Id.CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY),
                result.scenarios().get(0).criticalPath());
        assertEquals(List.of(), result.scenarios().get(0).steps().get(CHECK_CHARGE).blockedSteps());
        assertTrue(result.scenarios().get(0).steps().get(VERIFY_INDICATOR).independentSteps().contains(RECHECK_CHARGE));
    }

    @Test public void missingChargeChangesEvidenceAndDoesNotBorrowTheMeasuredScenario() {
        var base = base(snapshot(NOW.plusHours(1), 60, 40));
        var next = revision(base, snapshot(NOW.plusHours(1), 60, -1));
        var baseline = GoalPlanAnalysis.prepare(base, null, null, null);
        var called = new Calls();
        var actual = called.recalculate(next, baseline);
        assertEquals(List.of(Observation.MANUAL_AT_LEAST_MINIMUM, Observation.MANUAL_BELOW_MINIMUM),
                actual.scenarios().stream().map(GoalDependencyEngine.Scenario::observation).toList());
        assertEquals(next.steps().size() * 2, called.dependencies.size());
        var changes = SelectiveReplanning.compare(baseline.analysis(), actual).changes();
        assertTrue(changes.stream().anyMatch(event -> event.kind() == SelectiveReplanning.Kind.CHARGE
                && event.source() == SelectiveReplanning.Source.DEVICE_BATTERY
                && event.freshness() == SelectiveReplanning.Freshness.UNAVAILABLE));
        assertTrue(changes.stream().anyMatch(event -> event.kind() == ACTIVATION && event.step() == RECHECK_CHARGE));
        assertTrue(changes.stream().anyMatch(event -> event.kind() == AVAILABILITY && event.step() == RECHECK_CHARGE));
        assertEquals(GoalPlanAnalysis.analyze(next), actual);
    }

    @Test public void selectiveAndFullAgreeOnEveryPairOfRepresentativePhoneSnapshots() {
        var snapshots = new ArrayList<DeparturePlanner.Plan>();
        for (int minutes : new int[]{-1, 4, 5, 60}) {
            for (int minimum : new int[]{55, 60}) {
                for (int charge : new int[]{-1, 40, 60, 75}) {
                    snapshots.add(snapshot(NOW.plusMinutes(minutes), minimum, charge));
                }
            }
        }
        for (var old : snapshots) {
            var base = base(old);
            var prior = GoalPlanAnalysis.prepare(base, null, null, null);
            for (var next : snapshots) {
                var selective = revision(base, next);
                var full = GoalDecompositionEngine.decompose(PREPARE_PHONE, next, base);
                assertEquals(full, selective);
                assertEquals(GoalPlanAnalysis.analyze(full), GoalPlanAnalysis.prepare(selective, prior, null, null).analysis());
            }
        }
    }

    @Test public void incompatibleBaselineRecomputesEvenWhenRuleInputsMatch() {
        var snapshot = snapshot(NOW.plusHours(1), 60, 75);
        var unrelated = GoalPlanAnalysis.prepare(base(snapshot), null, null, null);
        var current = revision(base(snapshot), snapshot);
        var called = new Calls();
        assertEquals(GoalPlanAnalysis.analyze(current), called.recalculate(current, unrelated));
        assertEquals(current.steps().size(), called.dependencies.size());
        assertEquals(current.steps().size(), called.risks.size());
    }

    private static final class Calls {
        final List<Id> dependencies = new ArrayList<>();
        final List<Id> risks = new ArrayList<>();

        GoalPlanAnalysis recalculate(GoalPlan plan, GoalPlanAnalysis.Prepared previous) {
            return GoalPlanAnalysis.prepare(plan, previous, (scenario, id) -> dependencies.add(id), risks::add).analysis();
        }
    }

    private static DeparturePlanner.Plan snapshot(ZonedDateTime departure, int minimum, int charge) {
        return DeparturePlanner.plan(new DeparturePlanner.Request(departure, minimum, null), NOW,
                charge < 0 ? OptionalInt.empty() : OptionalInt.of(charge));
    }

    private static GoalPlan base(DeparturePlanner.Plan snapshot) {
        return GoalDecompositionEngine.decompose(PREPARE_PHONE, snapshot, null);
    }

    private static GoalPlan revision(GoalPlan previous, DeparturePlanner.Plan snapshot) {
        return GoalDecompositionEngine.replan(PREPARE_PHONE, snapshot, previous);
    }

    private static GoalStep step(Id id, GoalStep.Rationale rationale, Id... parents) {
        return new GoalStep(PREPARE_PHONE, id, REQUIRED, java.util.Arrays.stream(parents)
                .map(parent -> new GoalStep.Dependency(parent, false)).toList(), List.of(), ALWAYS, ALWAYS, rationale);
    }
}
