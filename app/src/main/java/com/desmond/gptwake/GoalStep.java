package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import com.desmond.gptwake.DeparturePlanner.Step;
import java.util.List;
import java.util.Objects;

/** A manual recommendation and its typed prerequisites. Contains no executable operation. */
public record GoalStep(Goal goalId, Id stepId, Type type, List<Dependency> dependencies,
                       List<Input> inputs, Condition activationCondition, Condition readinessCondition,
                       Rationale rationale) {
    public enum Id {
        REVIEW_DEADLINE(Step.REVIEW_DEADLINE), REVISE_DEADLINE(Step.REVISE_DEADLINE),
        CHECK_CHARGE(Step.CHECK_CHARGE), CHARGE(Step.CHARGE),
        CHARGE_IF_BELOW(Step.CHARGE_IF_BELOW), RECHECK_CHARGE(Step.RECHECK_CHARGE),
        CONFIRM_MANUALLY(Step.CONFIRM_MANUALLY), VERIFY_INDICATOR(Step.CHECK_CHARGE);

        private final Step description;
        Id(Step description) { this.description = description; }
    }

    public enum Type { REQUIRED, CONDITIONAL, OPTIONAL }
    public enum Status { READY, WAITING, CONDITIONAL }
    public enum Input { DEPARTURE, MINIMUM, OBSERVED_CHARGE }
    public enum Condition { ALWAYS, MANUAL_CHECK_BELOW_MINIMUM, VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE }
    public enum Rationale { REVIEW_TIME, REVISE_TIME, UNKNOWN_CHARGE, LOW_CHARGE, CHECK_AFTER_CHARGING,
                            CONFIRM_READINESS, SECOND_OPINION }

    public record Dependency(Id stepId, boolean onlyIfActive) {
        public Dependency { Objects.requireNonNull(stepId); }
    }

    public GoalStep {
        Objects.requireNonNull(goalId);
        Objects.requireNonNull(stepId);
        Objects.requireNonNull(type);
        dependencies = List.copyOf(dependencies);
        inputs = List.copyOf(inputs);
        Objects.requireNonNull(activationCondition);
        Objects.requireNonNull(readinessCondition);
        Objects.requireNonNull(rationale);
        if ((type == Type.CONDITIONAL) != (activationCondition != Condition.ALWAYS)) {
            throw new IllegalArgumentException("Conditional steps require an activation condition");
        }
    }

    /** Localized by the card using the stable identifier. */
    public Id title() { return stepId; }

    public Step description() { return stepId.description; }

    public Status status() {
        if (type == Type.CONDITIONAL) return Status.CONDITIONAL;
        return dependencies.isEmpty() && readinessCondition == Condition.ALWAYS ? Status.READY : Status.WAITING;
    }
}
