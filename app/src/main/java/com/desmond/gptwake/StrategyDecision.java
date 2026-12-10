package com.desmond.gptwake;

import com.desmond.gptwake.GoalStep.Id;
import com.desmond.gptwake.StrategyEvaluationEngine.Route;
import java.util.List;
import java.util.stream.Collectors;

/** A confirmed route bound to an exact historical snapshot. */
public record StrategyDecision(Route route, List<Id> steps) {
    public StrategyDecision {
        steps = List.copyOf(steps);
    }

    static StrategyDecision from(StrategyEvaluationEngine.Option option) {
        return new StrategyDecision(option.route(), option.steps().stream()
                .map(StrategyEvaluationEngine.Step::id).collect(Collectors.toList()));
    }

    record History(StrategyDecision latest, StrategyDecision previous) {
        static final History EMPTY = new History(null, null);

        String encode(GoalPlan latestPlan, GoalPlan previousPlan) {
            if (latest == null && previous == null) return null;
            return "1\n" + encodeDecision(latest, latestPlan) + "\n" + encodeDecision(previous, previousPlan);
        }

        static History restore(String encoded, GoalPlan latestPlan, GoalPlan previousPlan) {
            if (encoded == null || encoded.length() > 1024) return EMPTY;
            var lines = encoded.split("\n", -1);
            if (lines.length != 3 || !lines[0].equals("1")) return EMPTY;
            return new History(restoreDecision(lines, latestPlan), restoreDecision(lines, previousPlan));
        }

        private static String encodeDecision(StrategyDecision decision, GoalPlan plan) {
            if (decision == null) return "";
            return String.join("|", plan.goalId().name(), plan.planId().toString(),
                    GoalPlanHistory.encodeRevision(plan), decision.route().name(),
                    decision.steps().stream().map(Id::name).collect(Collectors.joining(",")));
        }

        private static StrategyDecision restoreDecision(String[] lines, GoalPlan plan) {
            if (plan == null) return null;
            var prefix = plan.goalId().name() + "|" + plan.planId() + "|" + GoalPlanHistory.encodeRevision(plan) + "|";
            String candidate = null;
            for (int i = 1; i < lines.length; i++) {
                if (!lines[i].startsWith(prefix)) continue;
                if (candidate != null) return null;
                candidate = lines[i];
            }
            if (candidate == null) return null;
            var comparison = StrategyEvaluationEngine.evaluate(GoalPlanAnalysis.analyze(plan));
            for (var option : comparison.options()) {
                var strategy = from(option);
                if (candidate.equals(encodeDecision(strategy, plan))) return strategy;
            }
            return null;
        }
    }
}
