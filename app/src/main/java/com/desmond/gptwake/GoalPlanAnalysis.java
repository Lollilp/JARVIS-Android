package com.desmond.gptwake;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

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

    record Prepared(GoalPlanAnalysis analysis, GoalDependencyEngine.Analysis dependencies, GoalRiskEngine.Assessment risks) {}

    static Prepared prepare(GoalPlan plan, Prepared previous,
                            BiConsumer<GoalDependencyEngine.Observation, GoalStep.Id> evaluatedDependency,
                            Consumer<GoalStep.Id> evaluatedRisk) {
        if (previous != null && (!previous.analysis.plan().planId().equals(plan.planId())
                || previous.analysis.plan().goalId() != plan.goalId()
                || previous.analysis.plan().version() != plan.version() - 1)) previous = null;
        var dependencies = GoalDependencyEngine.analyze(plan, previous == null ? null : previous.dependencies, evaluatedDependency);
        var risks = GoalRiskEngine.assess(plan, previous == null ? null : previous.risks, evaluatedRisk);
        return new Prepared(new GoalPlanAnalysis(plan, dependencies.scenarios, risks.risks), dependencies, risks);
    }

    static GoalPlanAnalysis analyze(GoalPlan plan) {
        return new GoalPlanAnalysis(plan, GoalDependencyEngine.analyze(plan), GoalRiskEngine.assess(plan));
    }
}
