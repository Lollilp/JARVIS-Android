package com.desmond.gptwake;

import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.Objects;

/** One interactive goal. Only the user's inputs and the refresh marker survive a lifecycle boundary. */
public final class CoreGoalSession {
    public enum Goal { PREPARE_PHONE }
    public enum Question { GOAL, DEPARTURE, MINIMUM, NONE }

    private static final String STORAGE_VERSION = "1";
    private static final long MAX_AGE_MS = 60_000;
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

    private CoreGoalSession(Goal goal, String departure, String minimum, boolean refreshRequired,
                            CorePhonePlanning.Result result, long capturedElapsedMs) {
        this.goal = goal;
        this.departure = departure;
        this.minimum = minimum;
        this.refreshRequired = refreshRequired;
        this.result = result;
        this.capturedElapsedMs = capturedElapsedMs;
    }

    public static CoreGoalSession empty() {
        return new CoreGoalSession(null, "", "", false, null, 0);
    }

    public static CoreGoalSession start(Goal goal) {
        return new CoreGoalSession(Objects.requireNonNull(goal), "", "", false, null, 0);
    }

    public Question question() {
        if (goal == null) return Question.GOAL;
        if (departure.isBlank()) return Question.DEPARTURE;
        if (minimum.isEmpty()) return Question.MINIMUM;
        return Question.NONE;
    }

    public String departure() { return departure; }
    public String minimum() { return minimum; }
    public boolean refreshRequired() { return refreshRequired; }
    public CorePhonePlanning.Result result() { return result; }

    public CoreGoalSession editDeparture(String text) {
        if (goal == null || departure.equals(text) || !validDepartureInput(text)) return this;
        return revised(text, minimum);
    }

    public CoreGoalSession editMinimum(String text) {
        if (goal == null || minimum.equals(text) || !validMinimumInput(text)) return this;
        return revised(departure, text);
    }

    private CoreGoalSession revised(String departure, String minimum) {
        return new CoreGoalSession(goal, departure, minimum, refreshRequired || hasPlan(), null, 0);
    }

    /** Only an explicit UI request may obtain a new battery/time snapshot. */
    CoreGoalSession requestPlan(SnapshotReader reader, long elapsedMs) {
        if (question() != Question.NONE) return this;
        CorePhonePlanning.Result next = reader.read(departure, minimum);
        boolean needsRefresh = next.plan() == null && (refreshRequired || hasPlan());
        return new CoreGoalSession(goal, departure, minimum, needsRefresh, next, elapsedMs);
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
        var plan = result.plan();
        var wallAge = Duration.between(plan.capturedAt(), now);
        if (elapsedMs < capturedElapsedMs || elapsedMs - capturedElapsedMs >= MAX_AGE_MS
                || wallAge.isNegative() || wallAge.compareTo(MAX_WALL_AGE) >= 0
                || !plan.capturedAt().getZone().equals(now.getZone())
                || crossedPlanningBoundary(plan, now)) {
            return suspend();
        }
        return this;
    }

    private static boolean crossedPlanningBoundary(DeparturePlanner.Plan plan, ZonedDateTime now) {
        var deadline = plan.departure().toInstant();
        var captured = plan.capturedAt().toInstant();
        var current = now.toInstant();
        if (captured.isBefore(deadline) && !current.isBefore(deadline)) return true;
        var review = deadline.minus(Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES));
        return !captured.isAfter(review) && current.isAfter(review);
    }

    String save() {
        if (goal == null) return null;
        return String.join("|", STORAGE_VERSION, goal.name(), departure, minimum,
                refreshRequired || hasPlan() ? "1" : "0");
    }

    static CoreGoalSession restore(String encoded) {
        if (encoded == null || encoded.length() > 64) return empty();
        String[] fields = encoded.split("\\|", -1);
        if (fields.length != 5 || !STORAGE_VERSION.equals(fields[0])
                || !Goal.PREPARE_PHONE.name().equals(fields[1])
                || !validDepartureInput(fields[2]) || !validMinimumInput(fields[3])
                || !("0".equals(fields[4]) || "1".equals(fields[4]))) return empty();
        return new CoreGoalSession(Goal.PREPARE_PHONE, fields[2], fields[3], "1".equals(fields[4]), null, 0);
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
