package com.desmond.gptwake;

import com.desmond.gptwake.DeparturePlanner.Warning;
import com.desmond.gptwake.GoalStep.Id;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.function.Consumer;

/** A deterministic assessment of the snapshot and its manual follow-up steps. */
public final class GoalRiskEngine {
    public enum Category { DEADLINE, BATTERY, VERIFICATION }
    public enum Evidence { CONFIRMED, POSSIBLE, UNKNOWN }
    public enum Severity { LOW, MEDIUM, HIGH }

    // Each hazard identifies its cause, consequence, mitigation and explanation for rendering.
    public enum Hazard {
        EXPIRED(Category.DEADLINE, Severity.HIGH), SHORT_WINDOW(Category.DEADLINE, Severity.HIGH),
        WINDOW_CAN_SHRINK(Category.DEADLINE, Severity.MEDIUM), UNKNOWN_CHARGE(Category.BATTERY, Severity.MEDIUM),
        LOW_CHARGE(Category.BATTERY, Severity.HIGH), CONDITIONAL_LOW_CHARGE(Category.BATTERY, Severity.HIGH),
        CHARGE_AFTER_CHARGING_UNKNOWN(Category.VERIFICATION, Severity.MEDIUM),
        PREMATURE_CONFIRMATION(Category.VERIFICATION, Severity.HIGH),
        INDICATOR_DISAGREEMENT(Category.VERIFICATION, Severity.LOW);

        private final Category category;
        private final Severity severity;
        Hazard(Category category, Severity severity) {
            this.category = category;
            this.severity = severity;
        }
        public Category category() { return category; }
        public Severity severity() { return severity; }
    }

    public record Risk(Hazard hazard, Evidence evidence, OptionalDouble probability) {}

    private GoalRiskEngine() {}

    private record Inputs(GoalStep.Rationale rationale, Warning warning) {}
    private record Evaluation(Inputs inputs, Risk risk) {}

    static final class Assessment {
        private final Map<Id, Evaluation> evaluations = new EnumMap<>(Id.class);
        final Map<Id, Risk> risks;

        private Assessment(GoalPlan plan, Assessment previous, Consumer<Id> evaluated) {
            var warnings = plan.sourceSnapshot().warnings();
            var result = new EnumMap<Id, Risk>(Id.class);
            for (var step : plan.steps()) {
                var warning = switch (step.rationale()) {
                    case REVIEW_TIME, REVISE_TIME -> warnings.contains(Warning.EXPIRED) ? Warning.EXPIRED
                            : warnings.contains(Warning.SHORT_REVIEW_WINDOW) ? Warning.SHORT_REVIEW_WINDOW : null;
                    case LOW_CHARGE -> warnings.contains(Warning.LOW_CHARGE) ? Warning.LOW_CHARGE : null;
                    default -> null;
                };
                var inputs = new Inputs(step.rationale(), warning);
                var id = step.stepId();
                var cached = previous == null ? null : previous.evaluations.get(id);
                if (cached == null || !cached.inputs().equals(inputs)) {
                    if (evaluated != null) evaluated.accept(id);
                    cached = new Evaluation(inputs, evaluate(inputs));
                }
                evaluations.put(id, cached);
                result.put(id, cached.risk());
            }
            risks = Collections.unmodifiableMap(result);
        }
    }

    public static Map<Id, Risk> assess(GoalPlan plan) {
        return assess(plan, null, null).risks;
    }

    static Assessment assess(GoalPlan plan, Assessment previous, Consumer<Id> evaluated) {
        return new Assessment(plan, previous, evaluated);
    }

    private static Risk evaluate(Inputs inputs) {
        return switch (inputs.rationale()) {
            case REVIEW_TIME, REVISE_TIME -> {
                if (inputs.warning() == Warning.EXPIRED) yield risk(Hazard.EXPIRED, Evidence.CONFIRMED);
                if (inputs.warning() == Warning.SHORT_REVIEW_WINDOW) yield risk(Hazard.SHORT_WINDOW, Evidence.CONFIRMED);
                yield risk(Hazard.WINDOW_CAN_SHRINK, Evidence.POSSIBLE);
            }
            case UNKNOWN_CHARGE -> risk(Hazard.UNKNOWN_CHARGE, Evidence.UNKNOWN);
            case LOW_CHARGE -> inputs.warning() == Warning.LOW_CHARGE
                    ? risk(Hazard.LOW_CHARGE, Evidence.CONFIRMED)
                    : risk(Hazard.CONDITIONAL_LOW_CHARGE, Evidence.POSSIBLE);
            case CHECK_AFTER_CHARGING -> risk(Hazard.CHARGE_AFTER_CHARGING_UNKNOWN, Evidence.UNKNOWN);
            case CONFIRM_READINESS -> risk(Hazard.PREMATURE_CONFIRMATION, Evidence.POSSIBLE);
            case SECOND_OPINION -> risk(Hazard.INDICATOR_DISAGREEMENT, Evidence.POSSIBLE);
        };
    }

    private static Risk risk(Hazard hazard, Evidence evidence) {
        // One battery/time observation supplies no frequency or forecast for any outcome.
        return new Risk(hazard, evidence, OptionalDouble.empty());
    }
}
