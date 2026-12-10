package com.desmond.gptwake;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Objects;

/** One interactive goal. Restored snapshots are historical and require a fresh request. */
public final class CoreGoalSession {
    public enum Goal { PREPARE_PHONE }
    public enum Question { GOAL, DEPARTURE, MINIMUM, NONE }

    private static final String STORAGE_VERSION = "1";
    static final long MAX_AGE_MS = 60_000;
    private static final Duration MAX_WALL_AGE = Duration.ofMillis(MAX_AGE_MS);

    @FunctionalInterface
    interface SnapshotReader {
        CorePhonePlanning.Result read(String departure, String minimum);
    }

    private final Goal goal;
    private final String departure;
    private final String minimum;
    private final boolean refreshRequired;
    private final CorePhonePlanning.Result result;
    private final long capturedElapsedMs;
    private final GoalPlan latestPlan;
    private final GoalPlan previousPlan;
    private final StrategyDecision.History decisions;

    private CoreGoalSession(Goal goal, String departure, String minimum, boolean refreshRequired,
                            CorePhonePlanning.Result result, long capturedElapsedMs,
                            GoalPlan latestPlan, GoalPlan previousPlan, StrategyDecision.History decisions) {
        this.goal = goal;
        this.departure = departure;
        this.minimum = minimum;
        this.refreshRequired = refreshRequired;
        this.result = result;
        this.capturedElapsedMs = capturedElapsedMs;
        this.latestPlan = latestPlan;
        this.previousPlan = previousPlan;
        this.decisions = decisions;
    }

    public static CoreGoalSession empty() {
        return new CoreGoalSession(null, "", "", false, null, 0, null, null, StrategyDecision.History.EMPTY);
    }

    public static CoreGoalSession start(Goal goal) {
        return new CoreGoalSession(Objects.requireNonNull(goal), "", "", false, null, 0, null, null, StrategyDecision.History.EMPTY);
    }

    public Question question() {
        if (goal == null) return Question.GOAL;
        if (departure.isBlank()) return Question.DEPARTURE;
        if (minimum.isEmpty()) return Question.MINIMUM;
        return Question.NONE;
    }

    public Goal goal() { return goal; }
    public String departure() { return departure; }
    public String minimum() { return minimum; }
    public boolean refreshRequired() { return refreshRequired; }
    public CorePhonePlanning.Result result() { return result; }
    public GoalPlan goalPlan() {
        return hasPlan() && latestPlan != null && latestPlan.sourceSnapshot() == result.plan() ? latestPlan : null;
    }
    GoalPlan latestPlan() { return latestPlan; }
    public GoalPlan previousGoalPlan() { return previousPlan; }
    public StrategyDecision latestStrategy() { return decisions.latest(); }
    public StrategyDecision previousStrategy() { return decisions.previous(); }
    public GoalPlan historicalGoalPlan() { return goalPlan() == null ? latestPlan : null; }

    public CoreGoalSession editDeparture(String text) {
        if (goal == null || departure.equals(text) || !validDepartureInput(text)) return this;
        return revised(text, minimum);
    }

    public CoreGoalSession editMinimum(String text) {
        if (goal == null || minimum.equals(text) || !validMinimumInput(text)) return this;
        return revised(departure, text);
    }

    private CoreGoalSession revised(String departure, String minimum) {
        return new CoreGoalSession(goal, departure, minimum, refreshRequired || hasPlan(), null, 0,
                latestPlan, previousPlan, decisions);
    }

    /** Only an explicit UI request may obtain a new battery/time snapshot. */
    CoreGoalSession requestPlan(SnapshotReader reader, long elapsedMs) {
        return requestPlan(reader, elapsedMs, GoalDecompositionEngine.enabled());
    }

    CoreGoalSession requestPlan(SnapshotReader reader, long elapsedMs, boolean decompose) {
        if (question() != Question.NONE) return this;
        CorePhonePlanning.Result next = reader.read(departure, minimum);
        GoalPlan plan = latestPlan;
        GoalPlan previous = previousPlan;
        if (decompose && next.plan() != null) {
            try {
                plan = GoalDecompositionEngine.decompose(goal, next.plan(), latestPlan);
                previous = latestPlan;
            } catch (IllegalArgumentException invalidGraph) {
                next = new CorePhonePlanning.Result(null, DeparturePlanner.InputError.UNAVAILABLE);
            }
        }
        boolean needsRefresh = next.plan() == null && (refreshRequired || hasPlan());
        var history = plan == latestPlan ? decisions : new StrategyDecision.History(null, decisions.latest());
        return new CoreGoalSession(goal, departure, minimum, needsRefresh, next, elapsedMs, plan, previous, history);
    }

    public DeparturePlanner.Step nextStep() {
        if (!hasPlan()) return null;
        // The plan summary already displays the deadline.
        return result.plan().steps().stream()
                .filter(step -> step != DeparturePlanner.Step.REVIEW_DEADLINE)
                .findFirst().orElse(null);
    }

    public CoreGoalSession suspend() {
        return result == null ? this : revised(departure, minimum);
    }

    /** Invalidate the displayed snapshot without refreshing it. */
    public CoreGoalSession expire(long elapsedMs, ZonedDateTime now) {
        if (!hasPlan()) return this;
        return snapshotFresh(result.plan(), capturedElapsedMs, elapsedMs, now) ? this : suspend();
    }

    static boolean snapshotFresh(DeparturePlanner.Plan plan, long capturedElapsedMs, long elapsedMs,
                                 ZonedDateTime now) {
        var wallAge = Duration.between(plan.capturedAt(), now);
        return elapsedMs >= capturedElapsedMs && elapsedMs - capturedElapsedMs < MAX_AGE_MS
                && !wallAge.isNegative() && wallAge.compareTo(MAX_WALL_AGE) < 0
                && plan.capturedAt().getZone().equals(now.getZone()) && !crossedPlanningBoundary(plan, now);
    }

    CoreGoalSession acceptRevision(GoalPlan revision, long elapsedMs, StrategyDecision decision) {
        return new CoreGoalSession(goal, departure, minimum, false,
                new CorePhonePlanning.Result(revision.sourceSnapshot(), null), elapsedMs, revision, latestPlan,
                new StrategyDecision.History(decision, decisions.latest()));
    }

    private static boolean crossedPlanningBoundary(DeparturePlanner.Plan plan, ZonedDateTime now) {
        return crossedPlanningBoundary(plan.capturedAt().toInstant(), plan.departure().toInstant(), now.toInstant());
    }

    static boolean crossedPlanningBoundary(long capturedAtMs, ZonedDateTime departure, long nowMs) {
        return crossedPlanningBoundary(Instant.ofEpochMilli(capturedAtMs),
                departure.toInstant(), Instant.ofEpochMilli(nowMs));
    }

    private static boolean crossedPlanningBoundary(Instant captured, Instant deadline, Instant current) {
        if (captured.isBefore(deadline) && !current.isBefore(deadline)) return true;
        var review = deadline.minus(Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES));
        return !captured.isAfter(review) && current.isAfter(review);
    }

    String save() {
        if (goal == null) return null;
        return String.join("|", STORAGE_VERSION, goal.name(), departure, minimum,
                refreshRequired || hasPlan() ? "1" : "0");
    }

    String saveHistory() {
        return latestPlan == null ? null : new GoalPlanHistory(latestPlan, previousPlan).encode(save());
    }

    String saveStrategyHistory() { return decisions.encode(latestPlan, previousPlan); }

    StrategyDecision.History strategyHistory() { return decisions; }

    static CoreGoalSession restore(String draft, String encodedHistory) {
        return restore(draft, encodedHistory, null);
    }

    static CoreGoalSession restore(String draft, String encodedHistory, String encodedStrategies) {
        var session = restore(draft);
        if (!session.refreshRequired()) return session;
        var history = GoalPlanHistory.decode(encodedHistory, draft, session.goal);
        if (history == null) return session;
        return new CoreGoalSession(session.goal, session.departure, session.minimum, true, null, 0,
                history.latest(), history.previous(),
                StrategyDecision.History.restore(encodedStrategies, history.latest(), history.previous()));
    }

    static CoreGoalSession restore(String encoded) {
        if (encoded == null || encoded.length() > 64) return empty();
        String[] fields = encoded.split("\\|", -1);
        if (fields.length != 5 || !STORAGE_VERSION.equals(fields[0])
                || !Goal.PREPARE_PHONE.name().equals(fields[1])
                || !validDepartureInput(fields[2]) || !validMinimumInput(fields[3])
                || !("0".equals(fields[4]) || "1".equals(fields[4]))) return empty();
        return new CoreGoalSession(Goal.PREPARE_PHONE, fields[2], fields[3], "1".equals(fields[4]), null, 0,
                null, null, StrategyDecision.History.EMPTY);
    }

    private boolean hasPlan() {
        return result != null && result.plan() != null;
    }

    private static boolean validDepartureInput(String text) {
        return text != null && text.length() <= 16 && text.matches("[0-9 :.-]*");
    }

    private static boolean validMinimumInput(String text) {
        return text != null && text.length() <= 3 && text.matches("[0-9]*");
    }
}
