package com.desmond.gptwake;

import com.desmond.gptwake.GoalDependencyEngine.Observation;
import com.desmond.gptwake.GoalDependencyEngine.StepAnalysis;
import com.desmond.gptwake.GoalStep.Id;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Explains the differences between two plans using typed local evidence. */
public final class SelectiveReplanning {
    public enum Kind {
        DEPARTURE, MINIMUM, CHARGE, DEADLINE_CONSTRAINT, CHARGE_CONSTRAINT, SNAPSHOT_STALE,
        STEP_ADDED, STEP_REMOVED, STEP_CHANGED, ACTIVATION, AVAILABILITY, DEPENDENCY, RISK
    }

    public enum Source { GOAL_SESSION, DEVICE_CLOCK, DEVICE_BATTERY, DECOMPOSITION, DEPENDENCY_ENGINE, RISK_ENGINE }
    public enum Freshness { CURRENT, STALE, UNAVAILABLE }
    public record Change(Kind kind, Source source, ZonedDateTime observedAt, Freshness freshness,
                         Id step, Observation observation) {}
    public record Comparison(List<Change> changes, List<Id> retained, List<Id> modified) {
        public Comparison {
            changes = List.copyOf(changes);
            retained = List.copyOf(retained);
            modified = List.copyOf(modified);
        }
    }

    private record Availability(GoalDependencyEngine.State state, GoalDependencyEngine.Block block) {}

    private SelectiveReplanning() {}

    static Change stale(ZonedDateTime now) {
        return new Change(Kind.SNAPSHOT_STALE, Source.DEVICE_CLOCK, now, Freshness.STALE, null, null);
    }

    static Comparison compare(GoalPlanAnalysis before, GoalPlanAnalysis after) {
        var oldPlan = before.plan();
        var newPlan = after.plan();
        var oldSnapshot = oldPlan.sourceSnapshot();
        var newSnapshot = newPlan.sourceSnapshot();
        var time = newSnapshot.capturedAt();
        var changes = new ArrayList<Change>();
        if (!oldSnapshot.departure().toLocalDateTime().equals(newSnapshot.departure().toLocalDateTime())) {
            changes.add(change(Kind.DEPARTURE, Source.GOAL_SESSION, time, null));
        }
        if (oldSnapshot.minimum() != newSnapshot.minimum()) {
            changes.add(change(Kind.MINIMUM, Source.GOAL_SESSION, time, null));
        }
        if (!oldSnapshot.observedCharge().equals(newSnapshot.observedCharge())) {
            changes.add(new Change(Kind.CHARGE, Source.DEVICE_BATTERY, time,
                    newSnapshot.observedCharge().isEmpty() ? Freshness.UNAVAILABLE : Freshness.CURRENT, null, null));
        }
        if (!oldSnapshot.departure().getZone().equals(newSnapshot.departure().getZone())
                || !oldSnapshot.departure().getOffset().equals(newSnapshot.departure().getOffset())
                || deadline(oldSnapshot) != deadline(newSnapshot)) {
            changes.add(change(Kind.DEADLINE_CONSTRAINT, Source.DEVICE_CLOCK, time, null));
        }
        if (chargeConstraint(oldSnapshot) != chargeConstraint(newSnapshot)) {
            changes.add(new Change(Kind.CHARGE_CONSTRAINT, Source.DEVICE_BATTERY, time,
                    newSnapshot.observedCharge().isEmpty() ? Freshness.UNAVAILABLE : Freshness.CURRENT, null, null));
        }

        var oldSteps = index(oldPlan.steps());
        var newSteps = index(newPlan.steps());
        var retained = new ArrayList<Id>();
        var modified = new ArrayList<Id>();
        for (var id : Id.values()) {
            var old = oldSteps.get(id);
            var next = newSteps.get(id);
            if (old == null && next == null) continue;
            int start = changes.size();
            if (old == null) changes.add(change(Kind.STEP_ADDED, Source.DECOMPOSITION, time, id));
            else if (next == null) changes.add(change(Kind.STEP_REMOVED, Source.DECOMPOSITION, time, id));
            else {
                if (old.type() != next.type() || old.activationCondition() != next.activationCondition()
                        || old.readinessCondition() != next.readinessCondition()) {
                    changes.add(change(Kind.ACTIVATION, Source.DECOMPOSITION, time, id));
                }
                if (old.rationale() != next.rationale() || !old.inputs().equals(next.inputs())) {
                    changes.add(change(Kind.STEP_CHANGED, Source.DECOMPOSITION, time, id));
                }
                if (!old.dependencies().equals(next.dependencies())) {
                    changes.add(change(Kind.DEPENDENCY, Source.DECOMPOSITION, time, id));
                }
                compareScenarios(changes, before, after, id, time);
            }
            if (!Objects.equals(before.risks().get(id), after.risks().get(id))) {
                changes.add(change(Kind.RISK, Source.RISK_ENGINE, time, id));
            }
            if (old != null && next != null) (changes.size() == start ? retained : modified).add(id);
        }
        return new Comparison(changes, retained, modified);
    }

    private static void compareScenarios(List<Change> changes, GoalPlanAnalysis before, GoalPlanAnalysis after,
                                         Id id, ZonedDateTime time) {
        // Compare matching scenarios individually. Across a change in scenario set, compare the outcomes
        // that were possible before and after, without treating a manual observation as a measurement.
        var old = outcomes(before, id);
        var next = outcomes(after, id);
        if (old.keySet().equals(next.keySet())) {
            for (var entry : next.entrySet()) {
                var observation = entry.getKey();
                var right = entry.getValue();
                var left = old.get(observation);
                if (!availability(left).equals(availability(right))) {
                    changes.add(new Change(Kind.AVAILABILITY, Source.DEPENDENCY_ENGINE, time,
                            Freshness.CURRENT, id, observation));
                }
                if (!left.prerequisites().equals(right.prerequisites())) {
                    changes.add(new Change(Kind.DEPENDENCY, Source.DEPENDENCY_ENGINE, time,
                            Freshness.CURRENT, id, observation));
                }
            }
        } else {
            if (!values(old, SelectiveReplanning::availability).equals(values(next, SelectiveReplanning::availability))) {
                changes.add(change(Kind.AVAILABILITY, Source.DEPENDENCY_ENGINE, time, id));
            }
            if (!values(old, StepAnalysis::prerequisites).equals(values(next, StepAnalysis::prerequisites))) {
                changes.add(change(Kind.DEPENDENCY, Source.DEPENDENCY_ENGINE, time, id));
            }
        }
    }

    private static EnumMap<Observation, StepAnalysis> outcomes(GoalPlanAnalysis analysis, Id id) {
        var outcomes = new EnumMap<Observation, StepAnalysis>(Observation.class);
        for (var scenario : analysis.scenarios()) {
            var result = scenario.steps().get(id);
            if (result != null) outcomes.put(scenario.observation(), result);
        }
        return outcomes;
    }

    private static <T> Set<T> values(EnumMap<Observation, StepAnalysis> outcomes, Function<StepAnalysis, T> read) {
        return outcomes.values().stream().map(read).collect(Collectors.toSet());
    }

    private static Availability availability(StepAnalysis result) {
        return new Availability(result.state(), result.block());
    }

    private static EnumMap<Id, GoalStep> index(List<GoalStep> steps) {
        var index = new EnumMap<Id, GoalStep>(Id.class);
        for (var step : steps) index.put(step.stepId(), step);
        return index;
    }

    private static DeparturePlanner.Warning deadline(DeparturePlanner.Plan snapshot) {
        var warnings = snapshot.warnings();
        if (warnings.contains(DeparturePlanner.Warning.EXPIRED)) return DeparturePlanner.Warning.EXPIRED;
        return warnings.contains(DeparturePlanner.Warning.SHORT_REVIEW_WINDOW) ? DeparturePlanner.Warning.SHORT_REVIEW_WINDOW : null;
    }

    private static DeparturePlanner.Warning chargeConstraint(DeparturePlanner.Plan snapshot) {
        var warnings = snapshot.warnings();
        if (warnings.contains(DeparturePlanner.Warning.UNKNOWN_CHARGE)) return DeparturePlanner.Warning.UNKNOWN_CHARGE;
        return warnings.contains(DeparturePlanner.Warning.LOW_CHARGE) ? DeparturePlanner.Warning.LOW_CHARGE : null;
    }

    private static Change change(Kind kind, Source source, ZonedDateTime time, Id id) {
        return new Change(kind, source, time, Freshness.CURRENT, id, null);
    }
}
