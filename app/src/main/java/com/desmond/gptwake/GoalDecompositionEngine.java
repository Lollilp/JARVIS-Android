package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import com.desmond.gptwake.CoreGoalSession.Question;
import com.desmond.gptwake.GoalStep.Dependency;
import com.desmond.gptwake.GoalStep.Id;
import com.desmond.gptwake.GoalStep.Input;
import com.desmond.gptwake.GoalStep.Rationale;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

import static com.desmond.gptwake.GoalStep.Condition.ALWAYS;
import static com.desmond.gptwake.GoalStep.Condition.MANUAL_CHECK_BELOW_MINIMUM;
import static com.desmond.gptwake.GoalStep.Condition.VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE;
import static com.desmond.gptwake.GoalStep.Type.CONDITIONAL;
import static com.desmond.gptwake.GoalStep.Type.OPTIONAL;
import static com.desmond.gptwake.GoalStep.Type.REQUIRED;

/** Projects the existing departure advice into an ordered, explainable DAG. */
public final class GoalDecompositionEngine {
    private GoalDecompositionEngine() {}

    public static boolean enabled() {
        return BuildConfig.CORE_GOAL_DECOMPOSITION;
    }

    public static List<Question> missingParameters(CoreGoalSession session) {
        if (session.goal() == null) return List.of(Question.GOAL);
        var missing = new ArrayList<Question>(2);
        if (session.departure().isBlank()) missing.add(Question.DEPARTURE);
        if (session.minimum().isEmpty()) missing.add(Question.MINIMUM);
        return List.copyOf(missing);
    }

    static GoalPlan decompose(Goal goal, DeparturePlanner.Plan snapshot, GoalPlan previous) {
        if (goal != Goal.PREPARE_PHONE || (previous != null && previous.goalId() != goal)) {
            throw new IllegalArgumentException("Plan revision must retain the supported goal");
        }
        return revision(goal, snapshot, previous == null ? UUID.randomUUID() : previous.planId(),
                previous == null ? 1 : previous.version() + 1,
                previous == null ? snapshot.capturedAt().toInstant() : previous.createdAt());
    }

    /** Reuse immutable steps when DeparturePlanner selected the same structural template. */
    static GoalPlan replan(Goal goal, DeparturePlanner.Plan snapshot, GoalPlan previous) {
        if (previous == null || goal != previous.goalId() || goal != Goal.PREPARE_PHONE
                || !previous.sourceSnapshot().steps().equals(snapshot.steps())) {
            if (previous == null || goal != previous.goalId() || goal != Goal.PREPARE_PHONE) {
                return decompose(goal, snapshot, previous);
            }
            return revision(goal, snapshot, previous.planId(), previous.version() + 1, previous.createdAt(), previous);
        }
        return new GoalPlan(previous.planId(), goal, previous.version() + 1, previous.createdAt(),
                snapshot.capturedAt().toInstant(), snapshot, previous.steps(), previous.overallStatus());
    }

    static GoalPlan revision(Goal goal, DeparturePlanner.Plan snapshot, UUID planId, long version, Instant createdAt) {
        return revision(goal, snapshot, planId, version, createdAt, null);
    }

    private static GoalPlan revision(Goal goal, DeparturePlanner.Plan snapshot, UUID planId, long version,
                                     Instant createdAt, GoalPlan previous) {
        if (goal != Goal.PREPARE_PHONE) throw new IllegalArgumentException("Unsupported goal");
        var baseSteps = snapshot.steps();
        if (!baseSteps.contains(DeparturePlanner.Step.REVIEW_DEADLINE)
                || baseSteps.contains(DeparturePlanner.Step.REVISE_DEADLINE)
                == baseSteps.contains(DeparturePlanner.Step.CONFIRM_MANUALLY)) {
            throw new IllegalArgumentException("Incomplete departure advice");
        }
        var steps = new ArrayList<GoalStep>();
        boolean unknown = baseSteps.contains(DeparturePlanner.Step.CHECK_CHARGE);
        boolean low = baseSteps.contains(DeparturePlanner.Step.CHARGE);
        GoalPlan.Status status = GoalPlan.Status.MANUAL_CONFIRMATION;
        if (baseSteps.contains(DeparturePlanner.Step.REVISE_DEADLINE)) status = GoalPlan.Status.REVIEW_REQUIRED;
        else if (unknown) status = GoalPlan.Status.CHARGE_UNVERIFIED;
        else if (low) status = GoalPlan.Status.CHARGING_RECOMMENDED;

        for (var step : baseSteps) {
            switch (step) {
                case REVIEW_DEADLINE -> steps.add(required(goal, Id.REVIEW_DEADLINE, Rationale.REVIEW_TIME,
                        List.of(Input.DEPARTURE)));
                case REVISE_DEADLINE -> steps.add(required(goal, Id.REVISE_DEADLINE, Rationale.REVISE_TIME,
                        List.of(Input.DEPARTURE), Id.REVIEW_DEADLINE));
                case CHECK_CHARGE -> steps.add(required(goal, Id.CHECK_CHARGE, Rationale.UNKNOWN_CHARGE,
                        List.of(Input.OBSERVED_CHARGE), Id.REVIEW_DEADLINE));
                case CHARGE -> steps.add(required(goal, Id.CHARGE, Rationale.LOW_CHARGE,
                        List.of(Input.MINIMUM, Input.OBSERVED_CHARGE), Id.REVIEW_DEADLINE));
                case RECHECK_CHARGE -> steps.add(required(goal, Id.RECHECK_CHARGE, Rationale.CHECK_AFTER_CHARGING,
                        List.of(Input.MINIMUM, Input.OBSERVED_CHARGE), Id.CHARGE));
                case CHARGE_IF_BELOW -> {
                    steps.add(conditional(goal, Id.CHARGE_IF_BELOW, Id.CHECK_CHARGE, Rationale.LOW_CHARGE));
                    steps.add(conditional(goal, Id.RECHECK_CHARGE, Id.CHARGE_IF_BELOW, Rationale.CHECK_AFTER_CHARGING));
                }
                case CONFIRM_MANUALLY -> {
                    var prerequisites = unknown
                            ? List.of(new Dependency(Id.CHECK_CHARGE, false), new Dependency(Id.RECHECK_CHARGE, true))
                            : List.of(new Dependency(low ? Id.RECHECK_CHARGE : Id.REVIEW_DEADLINE, false));
                    steps.add(new GoalStep(goal, Id.CONFIRM_MANUALLY, REQUIRED, prerequisites,
                            List.of(Input.DEPARTURE, Input.MINIMUM, Input.OBSERVED_CHARGE), ALWAYS,
                            VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE, Rationale.CONFIRM_READINESS));
                }
            }
        }
        if (status == GoalPlan.Status.MANUAL_CONFIRMATION) {
            steps.add(new GoalStep(goal, Id.VERIFY_INDICATOR, OPTIONAL, List.of(),
                    List.of(Input.OBSERVED_CHARGE), ALWAYS, ALWAYS, Rationale.SECOND_OPINION));
        }
        if (previous != null) steps.replaceAll(step -> previous.steps().stream()
                .filter(old -> Objects.equals(old, step)).findFirst().orElse(step));
        return new GoalPlan(planId, goal, version, createdAt, snapshot.capturedAt().toInstant(),
                snapshot, steps, status);
    }

    private static GoalStep required(Goal goal, Id id, Rationale rationale, List<Input> inputs, Id... prerequisites) {
        var edges = new ArrayList<Dependency>();
        for (Id prerequisite : prerequisites) edges.add(new Dependency(prerequisite, false));
        return new GoalStep(goal, id, REQUIRED, edges, inputs, ALWAYS, ALWAYS, rationale);
    }

    private static GoalStep conditional(Goal goal, Id id, Id prerequisite, Rationale rationale) {
        return new GoalStep(goal, id, CONDITIONAL, List.of(new Dependency(prerequisite, false)),
                List.of(Input.MINIMUM, Input.OBSERVED_CHARGE), MANUAL_CHECK_BELOW_MINIMUM, ALWAYS, rationale);
    }

    /** Stable topological ordering. Template order resolves ties between independent steps. */
    static List<GoalStep> order(Goal goal, List<GoalStep> steps) {
        return GoalDependencyEngine.order(goal, steps);
    }
}
