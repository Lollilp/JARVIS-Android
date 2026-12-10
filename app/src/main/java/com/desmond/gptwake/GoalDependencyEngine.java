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
import java.util.function.BiConsumer;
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

    private record Parent(Id id, State state, List<Id> ancestors) {}
    private record Inputs(GoalStep step, boolean active, boolean conditionUnmet,
                          boolean deadline, boolean unknown, boolean below, List<Parent> parents) {}
    private record Local(State state, Block block, List<Id> prerequisites, List<Id> ancestors) {}
    private record Evaluation(Inputs inputs, Local result) {}

    static final class Analysis {
        private final Map<Observation, Map<Id, Evaluation>> evaluations = new EnumMap<>(Observation.class);
        final List<Scenario> scenarios;

        private Analysis(GoalPlan plan, Analysis previous, BiConsumer<Observation, Id> evaluated) {
            boolean conditional = plan.steps().stream().anyMatch(step -> step.type() == CONDITIONAL);
            var observations = conditional && plan.sourceSnapshot().observedCharge().isEmpty()
                    ? List.of(Observation.MANUAL_AT_LEAST_MINIMUM, Observation.MANUAL_BELOW_MINIMUM)
                    : List.of(Observation.CAPTURED);
            scenarios = observations.stream().map(observation -> {
                var prior = previous == null ? null : previous.evaluations.get(observation);
                var current = new LinkedHashMap<Id, Evaluation>();
                evaluations.put(observation, current);
                var snapshot = plan.sourceSnapshot();
                boolean below = switch (observation) {
                    case CAPTURED -> snapshot.observedCharge().orElse(snapshot.minimum()) < snapshot.minimum();
                    case MANUAL_AT_LEAST_MINIMUM -> false;
                    case MANUAL_BELOW_MINIMUM -> true;
                };
                boolean deadline = snapshot.warnings().contains(DeparturePlanner.Warning.EXPIRED)
                        || snapshot.warnings().contains(DeparturePlanner.Warning.SHORT_REVIEW_WINDOW);
                for (var step : plan.steps()) {
                    var id = step.stepId();
                    var inputs = inputs(step, current, below, deadline, snapshot.observedCharge().isEmpty());
                    var cached = prior == null ? null : prior.get(id);
                    if (cached == null || !cached.inputs().equals(inputs)) {
                        if (evaluated != null) evaluated.accept(observation, id);
                        cached = new Evaluation(inputs, evaluate(inputs));
                    }
                    current.put(id, cached);
                }
                if (prior != null && List.copyOf(prior.keySet()).equals(List.copyOf(current.keySet()))
                        && current.entrySet().stream().allMatch(entry ->
                            entry.getValue().result().equals(prior.get(entry.getKey()).result())
                            && entry.getValue().inputs().step().type() == prior.get(entry.getKey()).inputs().step().type())) {
                    for (var old : previous.scenarios) {
                        if (old.observation() == observation && old.deadlineRevisionRequired() == deadline) return old;
                    }
                }
                return summarize(plan, observation, deadline, current);
            }).collect(Collectors.toUnmodifiableList());
        }
    }

    public static List<Scenario> analyze(GoalPlan plan) {
        return analyze(plan, null, null).scenarios;
    }

    static Analysis analyze(GoalPlan plan, Analysis previous, BiConsumer<Observation, Id> evaluated) {
        return new Analysis(plan, previous, evaluated);
    }

    private static Inputs inputs(GoalStep step, Map<Id, Evaluation> completed, boolean below,
                                 boolean deadline, boolean unknown) {
        boolean active = step.type() != CONDITIONAL || below;
        boolean readyGate = step.readinessCondition() == GoalStep.Condition.VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE;
        var parents = new ArrayList<Parent>();
        if (active) {
            for (var dependency : step.dependencies()) {
                var parent = completed.get(dependency.stepId()).result();
                if (!dependency.onlyIfActive() || parent.state() != State.INACTIVE) {
                    parents.add(new Parent(dependency.stepId(), parent.state(), parent.ancestors()));
                }
            }
        }
        return new Inputs(step, active,
                step.readinessCondition() == GoalStep.Condition.MANUAL_CHECK_BELOW_MINIMUM && !below,
                readyGate && deadline, readyGate && unknown, readyGate && below, List.copyOf(parents));
    }

    private static Local evaluate(Inputs inputs) {
        if (!inputs.active()) return new Local(State.INACTIVE, Block.NONE, List.of(), List.of());
        var prerequisites = new ArrayList<Id>();
        var ancestors = EnumSet.noneOf(Id.class);
        var block = Block.NONE;
        for (var parent : inputs.parents()) {
            prerequisites.add(parent.id());
            if (parent.state() == State.INACTIVE) block = Block.INACTIVE_PREREQUISITE;
            else if (parent.state() == State.UNREACHABLE && block == Block.NONE) block = Block.UNREACHABLE_PREREQUISITE;
            else if (parent.state() == State.REACHABLE) {
                ancestors.add(parent.id());
                ancestors.addAll(parent.ancestors());
            }
        }
        if (block == Block.NONE) {
            if (inputs.conditionUnmet()) block = Block.CONDITION_NOT_MET;
            else if (inputs.deadline()) block = Block.DEADLINE;
            else if (inputs.unknown() && !ancestors.contains(Id.CHECK_CHARGE)) block = Block.CHARGE_WITHOUT_MEASUREMENT;
            else if (inputs.below() && !ancestors.contains(Id.RECHECK_CHARGE)) block = Block.CHARGE_WITHOUT_RECHECK;
        }
        return new Local(block == Block.NONE ? State.REACHABLE : State.UNREACHABLE, block,
                List.copyOf(prerequisites), block == Block.NONE ? List.copyOf(ancestors) : List.of());
    }

    private static Scenario summarize(GoalPlan plan, Observation observation, boolean deadline,
                                      Map<Id, Evaluation> evaluations) {
        Map<Id, StepAnalysis> analyses = new LinkedHashMap<>();
        Map<Id, List<Id>> reachable = new LinkedHashMap<>();
        Map<Id, List<Id>> ancestors = new EnumMap<>(Id.class);
        boolean requiredUnavailable = false;
        for (var step : plan.steps()) {
            var id = step.stepId();
            var local = evaluations.get(id).result();
            if (local.state() == State.REACHABLE) {
                reachable.put(id, local.prerequisites());
                ancestors.put(id, local.ancestors());
            } else if (local.state() == State.UNREACHABLE && step.type() != OPTIONAL) {
                requiredUnavailable = true;
            }
            analyses.put(id, new StepAnalysis(local.state(), local.block(), local.prerequisites(), List.of(), List.of()));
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
