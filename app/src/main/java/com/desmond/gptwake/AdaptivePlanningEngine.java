package com.desmond.gptwake;

import com.desmond.gptwake.GoalDependencyEngine.Observation;
import com.desmond.gptwake.GoalDependencyEngine.Scenario;
import com.desmond.gptwake.GoalStep.Id;
import com.desmond.gptwake.GoalStep.Input;
import java.time.ZonedDateTime;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** A temporary, read-only review until an explicit, validated commit. */
public final class AdaptivePlanningEngine {
    public enum Status {
        PREVIEW, ACCEPTED, CANCELLED, UNAVAILABLE, INVALID_INPUT, INVALID_CANDIDATE,
        STALE, CONTEXT_CHANGED, CONFLICT, NEEDS_CHARGE, NEEDS_DEADLINE, STORAGE_UNAVAILABLE,
        STRATEGY_UNAVAILABLE, STRATEGY_SELECTION_REQUIRED
    }

    public record Difference(GoalPlan.Changes changes, List<Id> affected, List<Id> dependenciesChanged,
                             List<Id> risksChanged, boolean criticalPathChanged, boolean alternativesChanged) {
        public Difference {
            affected = List.copyOf(affected);
            dependenciesChanged = List.copyOf(dependenciesChanged);
            risksChanged = List.copyOf(risksChanged);
        }
    }

    public static final class Candidate {
        private final UUID id = UUID.randomUUID();
        private final GoalPlan base;
        private final String departure;
        private final String minimum;
        private final long capturedElapsedMs;
        private final GoalPlanAnalysis analysis;
        private final Difference difference;

        private final SelectiveReplanning.Comparison selectiveComparison;
        private final GoalPlanAnalysis.Prepared prepared;
        private final StrategyEvaluationEngine.Comparison strategies;

        private Candidate(CoreGoalSession session, GoalPlan revision, long elapsedMs,
                          GoalPlanAnalysis.Prepared baseline, boolean compareStrategies) {
            base = session.latestPlan();
            departure = session.departure();
            minimum = session.minimum();
            capturedElapsedMs = elapsedMs;
            prepared = baseline == null ? null : GoalPlanAnalysis.prepare(revision, baseline, null, null);
            analysis = prepared == null ? GoalPlanAnalysis.analyze(revision) : prepared.analysis();
            var before = baseline == null ? GoalPlanAnalysis.analyze(base) : baseline.analysis();
            difference = compare(before, analysis);
            selectiveComparison = baseline == null ? null : SelectiveReplanning.compare(before, analysis);
            strategies = compareStrategies ? StrategyEvaluationEngine.evaluate(analysis) : null;
        }

        public StrategyEvaluationEngine.Comparison strategies() { return strategies; }

        public SelectiveReplanning.Comparison selectiveComparison() { return selectiveComparison; }

        public UUID id() { return id; }
        public GoalPlan base() { return base; }
        public GoalPlanAnalysis analysis() { return analysis; }
        public Difference difference() { return difference; }
        public Status blocker() {
            var blocker = AdaptivePlanningEngine.blocker(analysis.plan().sourceSnapshot());
            if (blocker == null && selectiveComparison != null && analysis.scenarios().stream()
                    .noneMatch(scenario -> scenario.recommended().contains(Id.CONFIRM_MANUALLY))) {
                return Status.UNAVAILABLE;
            }
            if (blocker == null && strategies != null && strategies.options().isEmpty()) return Status.STRATEGY_UNAVAILABLE;
            return blocker;
        }

        private boolean matches(CoreGoalSession session) {
            return base.equals(session.latestPlan()) && base.goalId() == session.goal()
                    && departure.equals(session.departure()) && minimum.equals(session.minimum());
        }

        private boolean fresh(long tick, ZonedDateTime now) {
            return CoreGoalSession.snapshotFresh(analysis.plan().sourceSnapshot(), capturedElapsedMs, tick, now);
        }
    }

    public record Selection(UUID id, StrategyEvaluationEngine.Route route) {}

    public record Outcome(Status status, CoreGoalSession session, DeparturePlanner.InputError error,
                          SelectiveReplanning.Change contextChange) {
        public Outcome(Status status, CoreGoalSession session, DeparturePlanner.InputError error) {
            this(status, session, error, null);
        }
    }

    interface Context {
        boolean permitted();
        long elapsed();
        ZonedDateTime now();
        CorePhonePlanning.Result read(CoreGoalSession session);
        Status verifyStored(CoreGoalSession expected);
        Status store(CoreGoalSession expected, CoreGoalSession next);
    }

    private AdaptivePlanningEngine() {}

    public static boolean enabled() { return BuildConfig.CORE_ADAPTIVE_PLANNING; }

    public static boolean selectiveEnabled() { return BuildConfig.CORE_SELECTIVE_REPLANNING && enabled(); }

    /** One candidate per visible card. Tokens never enter the persisted Goal Session. */
    public static final class Review {
        private final boolean selective;
        private final boolean compareStrategies;
        private Selection selection;
        private GoalPlanAnalysis.Prepared baseline;
        private Candidate pending;
        private boolean busy;
        private long generation;

        public Review() { this(selectiveEnabled(), StrategyEvaluationEngine.enabled()); }

        Review(boolean selective, boolean compareStrategies) {
            this.selective = selective;
            this.compareStrategies = compareStrategies && selective;
        }

        synchronized Selection select(UUID candidate, StrategyEvaluationEngine.Route route) {
            if (busy || pending == null || !pending.id().equals(candidate) || pending.strategies() == null
                    || pending.blocker() != null || pending.strategies().option(route) == null) return null;
            selection = new Selection(UUID.randomUUID(), route);
            return selection;
        }

        public synchronized void reset() {
            cancel();
            baseline = null;
        }

        public synchronized Candidate candidate() { return pending; }

        public synchronized void cancel() {
            pending = null;
            selection = null;
            generation++;
        }

        public synchronized boolean expire(long elapsedMs, ZonedDateTime now) {
            if (pending == null || pending.fresh(elapsedMs, now)) return false;
            cancel();
            return true;
        }

        synchronized Outcome preview(CoreGoalSession session, Context context) {
            if (busy) return outcome(Status.CONFLICT, session);
            if (!context.permitted() || session.latestPlan() == null) return fail(Status.UNAVAILABLE, session);
            if (session.question() != CoreGoalSession.Question.NONE) return fail(Status.INVALID_INPUT, session);
            var stored = context.verifyStored(session);
            if (stored != Status.ACCEPTED) return fail(stored, session);
            if (pending != null && pending.matches(session) && pending.fresh(context.elapsed(), context.now())) {
                return outcome(Status.PREVIEW, session);
            }
            cancel();
            long attempt = generation;
            busy = true;
            try {
                long start = context.elapsed();
                var snapshot = context.read(session);
                if (generation != attempt) return outcome(Status.CANCELLED, session);
                if (!context.permitted()) return fail(Status.UNAVAILABLE, session);
                if (snapshot.plan() == null) return new Outcome(
                        snapshot.error() == DeparturePlanner.InputError.UNAVAILABLE ? Status.UNAVAILABLE : Status.INVALID_INPUT,
                        session, snapshot.error());
                var base = session.latestPlan();
                var revision = selective ? GoalDecompositionEngine.replan(session.goal(), snapshot.plan(), base)
                        : GoalDecompositionEngine.decompose(session.goal(), snapshot.plan(), base);
                if (selective && (baseline == null || !baseline.analysis().plan().equals(base))) {
                    baseline = GoalPlanAnalysis.prepare(base, null, null, null);
                }
                var candidate = new Candidate(session, revision, start, baseline, compareStrategies);
                var now = context.now();
                if (!candidate.fresh(context.elapsed(), now)) {
                    cancel();
                    return stale(session, now);
                }
                pending = candidate;
                return outcome(Status.PREVIEW, session);
            } catch (IllegalArgumentException invalid) {
                return fail(Status.INVALID_CANDIDATE, session);
            } finally {
                busy = false;
            }
        }

        synchronized Outcome confirm(UUID id, CoreGoalSession session, Context context) {
            return confirm(id, null, session, context);
        }

        synchronized Outcome confirm(UUID id, UUID selectionId, CoreGoalSession session, Context context) {
            if (busy) return outcome(Status.CONFLICT, session);
            var candidate = pending;
            if (candidate == null || !candidate.id.equals(id)) return outcome(Status.INVALID_CANDIDATE, session);
            var chosen = selection;
            if (candidate.strategies() != null && candidate.blocker() == null
                    && (chosen == null || !chosen.id().equals(selectionId))) {
                return outcome(Status.STRATEGY_SELECTION_REQUIRED, session);
            }
            cancel();
            long attempt = generation;
            if (!context.permitted()) return outcome(Status.UNAVAILABLE, session);
            if (!candidate.matches(session)) return outcome(Status.CONFLICT, session);
            var revision = candidate.analysis.plan();
            if (revision.goalId() != session.goal() || !revision.planId().equals(candidate.base.planId())
                    || revision.version() != candidate.base.version() + 1) {
                return outcome(Status.INVALID_CANDIDATE, session);
            }
            var now = context.now();
            if (!candidate.fresh(context.elapsed(), now)) return stale(session, now);
            if (candidate.blocker() != null) return outcome(candidate.blocker(), session);
            var stored = context.verifyStored(session);
            if (stored != Status.ACCEPTED) return outcome(stored, session);
            busy = true;
            try {
                var checked = context.read(session).plan();
                if (generation != attempt) return outcome(Status.CANCELLED, session);
                if (!context.permitted() || checked == null) return outcome(Status.UNAVAILABLE, session);
                now = context.now();
                if (!candidate.fresh(context.elapsed(), now)) return stale(session, now);
                var blocker = blocker(checked);
                if (blocker != null) return outcome(blocker, session);
                var shown = revision.sourceSnapshot();
                if (!checked.departure().equals(shown.departure()) || checked.minimum() != shown.minimum()
                        || !checked.observedCharge().equals(shown.observedCharge())
                        || (selective && (!checked.warnings().equals(shown.warnings()) || !checked.steps().equals(shown.steps())))) {
                    return outcome(Status.CONTEXT_CHANGED, session);
                }
                var strategy = candidate.strategies() == null ? null
                        : StrategyDecision.from(candidate.strategies().option(chosen.route()));
                var next = session.acceptRevision(revision, candidate.capturedElapsedMs, strategy);
                stored = context.store(session, next);
                if (stored != Status.ACCEPTED) return outcome(stored, session);
                baseline = candidate.prepared;
                var visible = context.permitted() ? next.expire(context.elapsed(), context.now()) : next.suspend();
                return outcome(Status.ACCEPTED, visible);
            } finally {
                busy = false;
            }
        }

        private Outcome stale(CoreGoalSession session, ZonedDateTime now) {
            return new Outcome(Status.STALE, session, null, selective ? SelectiveReplanning.stale(now) : null);
        }

        private Outcome fail(Status status, CoreGoalSession session) {
            cancel();
            return outcome(status, session);
        }
    }

    private static Outcome outcome(Status status, CoreGoalSession session) {
        return new Outcome(status, session, null);
    }

    private static Status blocker(DeparturePlanner.Plan snapshot) {
        if (snapshot.warnings().contains(DeparturePlanner.Warning.EXPIRED)
                || snapshot.warnings().contains(DeparturePlanner.Warning.SHORT_REVIEW_WINDOW)) return Status.NEEDS_DEADLINE;
        return snapshot.observedCharge().isEmpty() ? Status.NEEDS_CHARGE : null;
    }

    private static Difference compare(GoalPlanAnalysis before, GoalPlanAnalysis after) {
        var changes = after.plan().changesFrom(before.plan());
        var affected = EnumSet.noneOf(Id.class);
        affected.addAll(changes.added());
        affected.addAll(changes.removed());
        affected.addAll(changes.changed());
        var fields = EnumSet.noneOf(Input.class);
        if (changes.departure()) fields.add(Input.DEPARTURE);
        if (changes.minimum()) fields.add(Input.MINIMUM);
        if (changes.observedCharge()) fields.add(Input.OBSERVED_CHARGE);
        var edges = new EnumMap<Id, EnumSet<Id>>(Id.class);
        for (var analysis : List.of(before, after)) {
            for (var step : analysis.plan().steps()) {
                if (step.inputs().stream().anyMatch(fields::contains)) affected.add(step.stepId());
            }
            for (var scenario : analysis.scenarios()) {
                scenario.steps().forEach((child, step) -> step.prerequisites().forEach(parent ->
                        edges.computeIfAbsent(parent, unused -> EnumSet.noneOf(Id.class)).add(child)));
            }
        }
        var dependencyChanges = EnumSet.noneOf(Id.class);
        var riskChanges = EnumSet.noneOf(Id.class);
        boolean critical = false;
        boolean alternatives = false;
        for (var observed : Observation.values()) {
            var old = scenario(before, observed);
            var next = scenario(after, observed);
            if (old == null && next == null) continue;
            if (old == null || next == null) {
                var present = old == null ? next : old;
                dependencyChanges.addAll(present.steps().keySet());
                critical |= !present.criticalPath().isEmpty();
                alternatives |= !present.recommended().isEmpty() || !present.withOptionalCheck().isEmpty();
                continue;
            }
            for (var id : Id.values()) {
                var left = old.steps().get(id);
                var right = next.steps().get(id);
                if (left == null ? right != null : right == null || left.state() != right.state()
                        || left.block() != right.block() || !left.prerequisites().equals(right.prerequisites())) {
                    dependencyChanges.add(id);
                }
            }
            critical |= !old.criticalPath().equals(next.criticalPath());
            alternatives |= !old.recommended().equals(next.recommended())
                    || !old.withOptionalCheck().equals(next.withOptionalCheck());
        }
        for (var id : Id.values()) {
            if (!Objects.equals(before.risks().get(id), after.risks().get(id))) riskChanges.add(id);
        }
        affected.addAll(dependencyChanges);
        affected.addAll(riskChanges);
        var queue = new java.util.ArrayList<>(affected);
        for (int i = 0; i < queue.size(); i++) {
            var children = edges.get(queue.get(i));
            if (children == null) continue;
            for (var child : children) if (affected.add(child)) queue.add(child);
        }
        return new Difference(changes, List.copyOf(affected), List.copyOf(dependencyChanges),
                List.copyOf(riskChanges), critical, alternatives);
    }

    private static Scenario scenario(GoalPlanAnalysis analysis, Observation observation) {
        return analysis.scenarios().stream().filter(scenario -> scenario.observation() == observation)
                .findFirst().orElse(null);
    }
}
