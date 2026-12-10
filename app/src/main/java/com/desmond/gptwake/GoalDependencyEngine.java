package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import com.desmond.gptwake.GoalStep.Id;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.desmond.gptwake.GoalStep.Type.CONDITIONAL;
import static com.desmond.gptwake.GoalStep.Type.OPTIONAL;
import static com.desmond.gptwake.GoalStep.Type.REQUIRED;

/** Validates the existing DAG and evaluates each admissible battery observation independently. */
public final class GoalDependencyEngine {
    public enum Observation { CAPTURED, MANUAL_AT_LEAST_MINIMUM, MANUAL_BELOW_MINIMUM }
    public enum State { REACHABLE, INACTIVE, UNREACHABLE }
    public enum Block { NONE, INACTIVE_PREREQUISITE, UNREACHABLE_PREREQUISITE, CONDITION_NOT_MET, DEADLINE, CHARGE_WITHOUT_MEASUREMENT, CHARGE_WITHOUT_RECHECK }

    public record StepAnalysis(State state, Block block, List<Id> prerequisites, List<Id> blockedSteps,
                               List<Id> independentSteps) {
        public StepAnalysis {
            prerequisites = List.copyOf(prerequisites);
            blockedSteps = List.copyOf(blockedSteps);
            independentSteps = List.copyOf(independentSteps);
        }
    }

    public record Scenario(Observation observation, Map<Id, StepAnalysis> steps, List<Id> recommended,
                           List<Id> withOptionalCheck, List<Id> criticalPath, boolean deadlineRevisionRequired) {
        public Scenario {
            steps = Collections.unmodifiableMap(new LinkedHashMap<>(steps));
            recommended = List.copyOf(recommended);
            withOptionalCheck = List.copyOf(withOptionalCheck);
            criticalPath = List.copyOf(criticalPath);
        }
    }

    private GoalDependencyEngine() {}

    static List<GoalStep> order(Goal goal, List<GoalStep> steps) {
        Map<Id, GoalStep> byId = new LinkedHashMap<>();
        for (var step : steps) {
            if (step.goalId() != goal || byId.putIfAbsent(step.stepId(), step) != null) {
                throw new IllegalArgumentException("Mismatched goal or duplicate step");
            }
        }
        Map<Id, List<Id>> edges = new LinkedHashMap<>();
        for (var step : steps) {
            var dependencies = EnumSet.noneOf(Id.class);
            for (var edge : step.dependencies()) {
                var parent = byId.get(edge.stepId());
                if (parent == null || !dependencies.add(edge.stepId()) || edge.stepId() == step.stepId()
                        || (edge.onlyIfActive() && parent.type() != CONDITIONAL)
                        || (step.type() != OPTIONAL && parent.type() == OPTIONAL)
                        || (step.type() == REQUIRED && parent.type() == CONDITIONAL && !edge.onlyIfActive())) {
                    throw new IllegalArgumentException("Invalid goal dependency");
                }
            }
            edges.put(step.stepId(), step.dependencies().stream().map(GoalStep.Dependency::stepId).collect(Collectors.toList()));
        }
        return List.copyOf(topological(edges).stream().map(byId::get).collect(Collectors.toList()));
    }

    public static List<Scenario> analyze(GoalPlan plan) {
        boolean conditional = plan.steps().stream().anyMatch(step -> step.type() == CONDITIONAL);
        if (conditional && plan.sourceSnapshot().observedCharge().isEmpty()) {
            return List.of(scenario(plan, Observation.MANUAL_AT_LEAST_MINIMUM),
                    scenario(plan, Observation.MANUAL_BELOW_MINIMUM));
        }
        return List.of(scenario(plan, Observation.CAPTURED));
    }

    private static Scenario scenario(GoalPlan plan, Observation observation) {
        var snapshot = plan.sourceSnapshot();
        boolean belowMinimum = switch (observation) {
            case CAPTURED -> snapshot.observedCharge().isPresent()
                    && snapshot.observedCharge().getAsInt() < snapshot.minimum();
            case MANUAL_AT_LEAST_MINIMUM -> false;
            case MANUAL_BELOW_MINIMUM -> true;
        };
        boolean deadline = snapshot.warnings().contains(DeparturePlanner.Warning.EXPIRED)
                || snapshot.warnings().contains(DeparturePlanner.Warning.SHORT_REVIEW_WINDOW);
        Map<Id, StepAnalysis> analyses = new LinkedHashMap<>();
        Map<Id, List<Id>> reachable = new LinkedHashMap<>();
        Map<Id, EnumSet<Id>> ancestors = new EnumMap<>(Id.class);
        boolean requiredUnavailable = false;
        for (var step : plan.steps()) {
            var id = step.stepId();
            if (step.type() == CONDITIONAL && !belowMinimum) {
                analyses.put(id, new StepAnalysis(State.INACTIVE, Block.NONE, List.of(), List.of(), List.of()));
                continue;
            }
            var prerequisites = new ArrayList<Id>();
            for (var dependency : step.dependencies()) {
                if (!dependency.onlyIfActive() || analyses.get(dependency.stepId()).state() != State.INACTIVE) {
                    prerequisites.add(dependency.stepId());
                }
            }
            var parents = EnumSet.noneOf(Id.class);
            var block = Block.NONE;
            for (var parent : prerequisites) {
                var state = analyses.get(parent).state();
                if (state == State.INACTIVE) block = Block.INACTIVE_PREREQUISITE;
                else if (state == State.UNREACHABLE && block == Block.NONE) block = Block.UNREACHABLE_PREREQUISITE;
                else if (state == State.REACHABLE) {
                    parents.add(parent);
                    parents.addAll(ancestors.get(parent));
                }
            }
            if (block == Block.NONE && step.readinessCondition() == GoalStep.Condition.MANUAL_CHECK_BELOW_MINIMUM
                    && !belowMinimum) {
                block = Block.CONDITION_NOT_MET;
            }
            if (block == Block.NONE && step.readinessCondition()
                    == GoalStep.Condition.VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE) {
                if (deadline) block = Block.DEADLINE;
                else if (snapshot.observedCharge().isEmpty() && !parents.contains(Id.CHECK_CHARGE)) {
                    block = Block.CHARGE_WITHOUT_MEASUREMENT;
                } else if (belowMinimum && !parents.contains(Id.RECHECK_CHARGE)) block = Block.CHARGE_WITHOUT_RECHECK;
            }
            if (block == Block.NONE) {
                reachable.put(id, prerequisites);
                ancestors.put(id, parents);
            } else if (step.type() != OPTIONAL) {
                requiredUnavailable = true;
            }
            analyses.put(id, new StepAnalysis(block == Block.NONE ? State.REACHABLE : State.UNREACHABLE,
                    block, prerequisites, List.of(), List.of()));
        }
        for (var id : reachable.keySet()) {
            var blocked = reachable.keySet().stream().filter(other -> ancestors.get(other).contains(id)).collect(Collectors.toList());
            var independent = reachable.keySet().stream().filter(other -> other != id
                    && !ancestors.get(other).contains(id) && !ancestors.get(id).contains(other)).collect(Collectors.toList());
            analyses.put(id, new StepAnalysis(State.REACHABLE, Block.NONE, reachable.get(id), blocked, independent));
        }
        var required = new LinkedHashMap<Id, List<Id>>();
        var optionalFirst = new LinkedHashMap<Id, List<Id>>();
        for (var step : plan.steps()) {
            var id = step.stepId();
            if (!reachable.containsKey(id)) continue;
            if (step.type() == OPTIONAL) optionalFirst.put(id, reachable.get(id));
            else required.put(id, reachable.get(id));
        }
        var recommended = requiredUnavailable ? List.<Id>of() : topological(required);
        boolean hasOptional = !optionalFirst.isEmpty();
        optionalFirst.putAll(required);
        var alternative = hasOptional && !requiredUnavailable ? topological(optionalFirst) : List.<Id>of();
        return new Scenario(observation, analyses, recommended, alternative, criticalPath(required), deadline);
    }

    // No per-step duration is available. Length is measured in dependency steps, with stable tie-breaking.
    private static List<Id> criticalPath(Map<Id, List<Id>> graph) {
        var paths = new EnumMap<Id, List<Id>>(Id.class);
        List<Id> longest = List.of();
        for (var id : graph.keySet()) {
            List<Id> prefix = List.of();
            for (var parent : graph.get(id)) {
                var path = paths.get(parent);
                if (path.size() > prefix.size()) prefix = path;
            }
            var path = new ArrayList<>(prefix);
            path.add(id);
            paths.put(id, path);
            if (path.size() > longest.size()) longest = path;
        }
        if (paths.containsKey(Id.CONFIRM_MANUALLY)) return paths.get(Id.CONFIRM_MANUALLY);
        return paths.getOrDefault(Id.REVISE_DEADLINE, longest);
    }

    private static List<Id> topological(Map<Id, List<Id>> graph) {
        var ordered = new ArrayList<Id>(graph.size());
        var emitted = EnumSet.noneOf(Id.class);
        while (ordered.size() < graph.size()) {
            var next = graph.keySet().stream().filter(id -> !emitted.contains(id))
                    .filter(id -> emitted.containsAll(graph.get(id))).findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Cyclic goal dependencies"));
            ordered.add(next);
            emitted.add(next);
        }
        return List.copyOf(ordered);
    }
}
