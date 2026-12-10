package com.desmond.gptwake;

import com.desmond.gptwake.GoalDependencyEngine.Observation;
import com.desmond.gptwake.GoalDependencyEngine.Scenario;
import com.desmond.gptwake.GoalDependencyEngine.State;
import com.desmond.gptwake.GoalStep.Id;
import com.desmond.gptwake.GoalStep.Type;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

/** Compares the manual routes of one already analysed plan. */
public final class StrategyEvaluationEngine {
    public enum Route { REQUIRED, WITH_CHECK }
    public enum Verdict { ONLY_ELIGIBLE, TRADE_OFF, EQUIVALENT, NO_ELIGIBLE }
    public enum Constraint { DEADLINE, MEASUREMENT_REQUIRED, CHARGING_REQUIRED, DEPENDENCIES }

    public record Step(Id id, List<Id> prerequisites, GoalRiskEngine.Risk risk) {
        public Step {
            prerequisites = List.copyOf(prerequisites);
        }
    }

    public record Option(Route route, List<Step> steps) {
        public Option {
            steps = List.copyOf(steps);
        }
        public boolean extraCheck() { return steps.stream().anyMatch(step -> step.id() == Id.VERIFY_INDICATOR); }
    }

    public record Comparison(Duration reviewWindow, List<Option> options, Route recommended, Verdict verdict,
                             Constraint blocker) {
        public Comparison {
            options = List.copyOf(options);
        }
        public Option option(Route route) {
            for (var option : options) if (option.route() == route) return option;
            return null;
        }
    }

    private StrategyEvaluationEngine() {}

    public static boolean enabled() {
        return BuildConfig.CORE_STRATEGY_OPTIMIZATION && AdaptivePlanningEngine.selectiveEnabled();
    }

    static Comparison evaluate(GoalPlanAnalysis analysis) {
        var snapshot = analysis.plan().sourceSnapshot();
        var window = Duration.between(snapshot.capturedAt(), snapshot.departure());
        if (window.compareTo(Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES)) < 0) {
            return blocked(window, Constraint.DEADLINE);
        }
        if (snapshot.observedCharge().isEmpty()) return blocked(window, Constraint.MEASUREMENT_REQUIRED);
        if (snapshot.observedCharge().getAsInt() < snapshot.minimum()) return blocked(window, Constraint.CHARGING_REQUIRED);
        var scenario = analysis.scenarios().stream()
                .filter(candidate -> candidate.observation() == Observation.CAPTURED).findFirst().orElse(null);
        if (scenario == null || scenario.deadlineRevisionRequired()) return blocked(window, Constraint.DEPENDENCIES);
        var required = eligible(analysis, scenario, Route.REQUIRED, scenario.recommended());
        var withCheck = eligible(analysis, scenario, Route.WITH_CHECK, scenario.withOptionalCheck());
        if (required != null && scenario.recommended().equals(scenario.withOptionalCheck())) {
            return new Comparison(window, List.of(required), null, Verdict.EQUIVALENT, null);
        }
        if (required == null && withCheck == null) return blocked(window, Constraint.DEPENDENCIES);
        if (required == null || withCheck == null) {
            var option = required == null ? withCheck : required;
            return new Comparison(window, List.of(option), option.route(), Verdict.ONLY_ELIGIBLE, null);
        }
        // The optional check adds one action and a way to detect disagreement. No elapsed duration
        // or change in the probability of a hazard is inferred from either route.
        return new Comparison(window, List.of(required, withCheck), null, Verdict.TRADE_OFF, null);
    }

    private static Comparison blocked(Duration window, Constraint cause) {
        return new Comparison(window, List.of(), null, Verdict.NO_ELIGIBLE, cause);
    }

    private static Option eligible(GoalPlanAnalysis analysis, Scenario scenario, Route route, List<Id> order) {
        if (order.isEmpty()) return null;
        var seen = EnumSet.noneOf(Id.class);
        var ordered = new ArrayList<Step>();
        for (var id : order) {
            var result = scenario.steps().get(id);
            var risk = analysis.risks().get(id);
            if (result == null || risk == null || result.state() != State.REACHABLE
                    || !seen.containsAll(result.prerequisites()) || !seen.add(id)) return null;
            ordered.add(new Step(id, result.prerequisites(), risk));
        }
        if (!seen.contains(Id.CONFIRM_MANUALLY)) return null;
        for (var step : analysis.plan().steps()) {
            var result = scenario.steps().get(step.stepId());
            if (result == null) return null;
            if (step.type() != Type.OPTIONAL && result.state() != State.INACTIVE && !seen.contains(step.stepId())) {
                return null;
            }
            if (step.type() == Type.REQUIRED && result.state() != State.REACHABLE) return null;
            if (step.type() == Type.OPTIONAL && seen.contains(step.stepId())
                    && (route != Route.WITH_CHECK || step.stepId() != Id.VERIFY_INDICATOR)) return null;
        }
        if (route == Route.WITH_CHECK && !seen.contains(Id.VERIFY_INDICATOR)) return null;
        if (order.stream().anyMatch(id -> analysis.plan().steps().stream().noneMatch(step -> step.stepId() == id))) {
            return null;
        }
        return new Option(route, ordered);
    }
}
