package com.desmond.gptwake;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Read-only projection of a live Goal Session revision. No new snapshot or persisted preference. */
public record GoalPlanAnalysis(GoalPlan plan, List<GoalDependencyEngine.Scenario> scenarios,
                               Map<GoalStep.Id, GoalRiskEngine.Risk> risks) {
    public GoalPlanAnalysis {
        Objects.requireNonNull(plan);
        scenarios = List.copyOf(scenarios);
        risks = Map.copyOf(risks);
    }

    public static GoalPlanAnalysis forSession(CoreGoalSession session) {
        return forSession(session, BuildConfig.CORE_GOAL_DEPENDENCY_RISK);
    }

    static GoalPlanAnalysis forSession(CoreGoalSession session, boolean enabled) {
        if (!enabled) return null;
        var plan = session.goalPlan();
        if (plan == null) return null;
        return analyze(plan);
    }

    static GoalPlanAnalysis analyze(GoalPlan plan) {
        return new GoalPlanAnalysis(plan, GoalDependencyEngine.analyze(plan), GoalRiskEngine.assess(plan));
    }
}
