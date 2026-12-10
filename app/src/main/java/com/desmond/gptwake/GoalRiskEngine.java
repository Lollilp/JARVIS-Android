package com.desmond.gptwake;

import com.desmond.gptwake.DeparturePlanner.Warning;
import com.desmond.gptwake.GoalStep.Id;
import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.OptionalDouble;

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

    public static Map<Id, Risk> assess(GoalPlan plan) {
        var risks = new EnumMap<Id, Risk>(Id.class);
        var warnings = plan.sourceSnapshot().warnings();
        for (var step : plan.steps()) {
            var risk = switch (step.rationale()) {
                case REVIEW_TIME, REVISE_TIME -> {
                    if (warnings.contains(Warning.EXPIRED)) yield risk(Hazard.EXPIRED, Evidence.CONFIRMED);
                    if (warnings.contains(Warning.SHORT_REVIEW_WINDOW)) yield risk(Hazard.SHORT_WINDOW, Evidence.CONFIRMED);
                    yield risk(Hazard.WINDOW_CAN_SHRINK, Evidence.POSSIBLE);
                }
                case UNKNOWN_CHARGE -> risk(Hazard.UNKNOWN_CHARGE, Evidence.UNKNOWN);
                case LOW_CHARGE -> warnings.contains(Warning.LOW_CHARGE)
                        ? risk(Hazard.LOW_CHARGE, Evidence.CONFIRMED)
                        : risk(Hazard.CONDITIONAL_LOW_CHARGE, Evidence.POSSIBLE);
                case CHECK_AFTER_CHARGING -> risk(Hazard.CHARGE_AFTER_CHARGING_UNKNOWN, Evidence.UNKNOWN);
                case CONFIRM_READINESS -> risk(Hazard.PREMATURE_CONFIRMATION, Evidence.POSSIBLE);
                case SECOND_OPINION -> risk(Hazard.INDICATOR_DISAGREEMENT, Evidence.POSSIBLE);
            };
            risks.put(step.stepId(), risk);
        }
        return Collections.unmodifiableMap(risks);
    }

    private static Risk risk(Hazard hazard, Evidence evidence) {
        // One battery/time observation supplies no frequency or forecast for any outcome.
        return new Risk(hazard, evidence, OptionalDouble.empty());
    }
}
