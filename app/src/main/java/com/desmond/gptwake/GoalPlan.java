package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;

/** One immutable revision, based on a snapshot already accepted by Goal Session. */
public record GoalPlan(UUID planId, Goal goalId, long version, Instant createdAt, Instant updatedAt,
                       DeparturePlanner.Plan sourceSnapshot, List<GoalStep> steps, Status overallStatus) {
    public enum Status { REVIEW_REQUIRED, CHARGE_UNVERIFIED, CHARGING_RECOMMENDED, MANUAL_CONFIRMATION }
    public record Changes(boolean departure, boolean minimum, boolean observedCharge, boolean warnings,
                          List<GoalStep.Id> added, List<GoalStep.Id> removed, List<GoalStep.Id> changed) {
        public Changes {
            added = List.copyOf(added);
            removed = List.copyOf(removed);
            changed = List.copyOf(changed);
        }
    }

    public GoalPlan {
        Objects.requireNonNull(planId);
        Objects.requireNonNull(goalId);
        Objects.requireNonNull(createdAt);
        Objects.requireNonNull(updatedAt);
        Objects.requireNonNull(sourceSnapshot);
        Objects.requireNonNull(overallStatus);
        if (version < 1 || steps.isEmpty()) throw new IllegalArgumentException("Empty or unversioned plan");
        steps = GoalDecompositionEngine.order(goalId, steps);
    }

    public Changes changesFrom(GoalPlan previous) {
        if (!planId.equals(previous.planId()) || previous.version() >= version) {
            throw new IllegalArgumentException("Expected an earlier revision of this plan");
        }
        var currentIds = steps.stream().map(GoalStep::stepId).collect(Collectors.toList());
        var oldIds = previous.steps().stream().map(GoalStep::stepId).collect(Collectors.toList());
        var added = currentIds.stream().filter(id -> !oldIds.contains(id)).collect(Collectors.toList());
        var removed = oldIds.stream().filter(id -> !currentIds.contains(id)).collect(Collectors.toList());
        var changed = steps.stream().filter(step -> oldIds.contains(step.stepId()))
                .filter(step -> !previous.steps().contains(step)).map(GoalStep::stepId).collect(Collectors.toList());
        var old = previous.sourceSnapshot();
        return new Changes(!sourceSnapshot.departure().equals(old.departure()),
                sourceSnapshot.minimum() != old.minimum(), !sourceSnapshot.observedCharge().equals(old.observedCharge()),
                !sourceSnapshot.warnings().equals(old.warnings()), added, removed, changed);
    }
}
