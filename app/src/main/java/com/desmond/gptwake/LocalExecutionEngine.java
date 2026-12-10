package com.desmond.gptwake;

import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;

/** One user-authorized run of the two read-only departure checks. */
public final class LocalExecutionEngine {
    public enum Status {
        RUNNING, CHECKS_PASSED, DISABLED, NO_GRANT, BUSY, CANCELLED,
        PLAN_CHANGED, STALE, ANDROID_UNAVAILABLE, CLOCK_UNAVAILABLE, CHARGE_UNAVAILABLE,
        DEADLINE_BLOCKED, CHARGE_BLOCKED, JOURNAL_UNAVAILABLE, INTERRUPTED
    }

    public enum Check { DEPARTURE_TIME, BATTERY }
    public enum Result { PENDING, IN_PROGRESS, VERIFIED, BLOCKED, UNCONFIRMED }
    public enum Source { DEVICE_CLOCK, BATTERY_MANAGER }

    public record Observation(Result result, Source source, long receivedAtMs, long value) {
        static Observation pending() { return new Observation(Result.PENDING, null, 0, 0); }

        static Observation started() { return new Observation(Result.IN_PROGRESS, null, 0, 0); }

        static Observation unknown() { return new Observation(Result.UNCONFIRMED, null, 0, 0); }

        static Observation measured(Source source, ZonedDateTime received, long value, boolean passed) {
            return new Observation(passed ? Result.VERIFIED : Result.BLOCKED, source,
                    received.toInstant().toEpochMilli(), value);
        }
    }

    public record Receipt(UUID sessionId, UUID planId, long version, Status status,
                          Observation departure, Observation battery, boolean cancelled) {
        Receipt with(Check check, Observation observation, Status nextStatus) {
            return new Receipt(sessionId, planId, version, nextStatus,
                    check == Check.DEPARTURE_TIME ? observation : departure,
                    check == Check.BATTERY ? observation : battery,
                    nextStatus == Status.CANCELLED);
        }

        Receipt stop(Status reason) {
            return new Receipt(sessionId, planId, version, reason,
                    stopped(departure), stopped(battery), reason == Status.CANCELLED);
        }

        private static Observation stopped(Observation value) {
            return value.result() == Result.IN_PROGRESS ? Observation.unknown() : value;
        }
    }

    /** The proposal and resulting grant are bound to this exact immutable in-memory session. */
    public static final class Offer {
        private final CoreGoalSession session;
        private Offer(CoreGoalSession session) { this.session = session; }
    }

    public record Outcome(Status status, UUID sessionId) {}

    interface Context {
        boolean androidAvailable();
        boolean isCurrent(CoreGoalSession expected);
        long elapsed();
        ZonedDateTime now();
        OptionalInt battery();
    }

    interface Journal {
        boolean begin(Receipt receipt) throws IOException;
        void replace(Receipt expected, Receipt next) throws IOException;
        void release(UUID id);
    }

    private static final class Run {
        final CoreGoalSession session;
        Receipt receipt;
        boolean advancing;
        Snapshot last;

        Run(CoreGoalSession session, Receipt receipt, Snapshot last) {
            this.session = session;
            this.receipt = receipt;
            this.last = last;
        }
    }

    private final boolean enabled;
    private final Context context;
    private final Journal journal;
    private Offer offer;
    private Run run;

    LocalExecutionEngine(boolean enabled, Context context, Journal journal) {
        this.enabled = enabled;
        this.context = context;
        this.journal = journal;
    }

    public static boolean enabled() {
        return BuildConfig.CORE_CONTROLLED_EXECUTION && StrategyEvaluationEngine.enabled()
                && CorePhonePlanning.goalSessionEnabled();
    }

    public static boolean eligible(CoreGoalSession session) {
        var plan = session.goalPlan();
        var decision = session.latestStrategy();
        return plan != null && plan.goalId() == CoreGoalSession.Goal.PREPARE_PHONE
                && decision != null && decision.route() == StrategyEvaluationEngine.Route.REQUIRED
                && decision.steps().equals(List.of(GoalStep.Id.REVIEW_DEADLINE, GoalStep.Id.CONFIRM_MANUALLY));
    }

    public synchronized Offer propose(CoreGoalSession session) {
        if (!enabled || run != null || !eligible(session)) return null;
        offer = new Offer(session);
        return offer;
    }

    public synchronized Outcome confirm(Offer confirmation) {
        if (!enabled) return outcome(Status.DISABLED, null);
        if (run != null) return outcome(Status.BUSY, null);
        if (confirmation == null || confirmation != offer) return outcome(Status.NO_GRANT, null);
        offer = null;
        var session = confirmation.session;
        var snapshot = inspect(session);
        if (snapshot.error() != null) return outcome(snapshot.error(), null);
        var plan = session.goalPlan();
        var receipt = new Receipt(UUID.randomUUID(), plan.planId(), plan.version(), Status.RUNNING,
                Observation.pending(), Observation.pending(), false);
        try {
            if (!journal.begin(receipt)) return outcome(Status.BUSY, null);
        } catch (IOException | RuntimeException unavailable) {
            return outcome(Status.JOURNAL_UNAVAILABLE, null);
        }
        var active = new Run(session, receipt, snapshot);
        run = active;
        var after = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, receipt.sessionId());
        return after.error() == null ? outcome(Status.RUNNING, receipt.sessionId()) : stop(after.error());
    }

    public synchronized Outcome advance(UUID id) {
        if (!enabled) return outcome(Status.DISABLED, id);
        var active = run;
        if (active == null || !active.receipt.sessionId().equals(id)) return outcome(Status.NO_GRANT, id);
        if (active.advancing) return outcome(Status.BUSY, id);
        active.advancing = true;
        try {
            return advance(active);
        } finally {
            active.advancing = false;
        }
    }

    private Outcome advance(Run active) {
        var id = active.receipt.sessionId();
        var before = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, id);
        if (before.error() != null) return stop(before.error());
        var check = active.receipt.departure().result() == Result.VERIFIED ? Check.BATTERY : Check.DEPARTURE_TIME;
        try {
            persist(active, active.receipt.with(check, Observation.started(), Status.RUNNING));
        } catch (IOException | RuntimeException unavailable) {
            return journalUnavailable(active);
        }

        var start = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, id);
        if (start.error() != null) return stop(start.error());

        OptionalInt reading = OptionalInt.empty();
        if (check == Check.BATTERY) {
            try {
                reading = context.battery();
            } catch (RuntimeException unavailable) {
                // Unknown readings carry no successful observation.
            }
        }
        if (run != active) return outcome(Status.NO_GRANT, id);
        var after = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, id);
        if (after.error() != null) return stop(after.error());
        var plan = active.session.goalPlan().sourceSnapshot();
        Observation observation;
        Status next;
        if (check == Check.DEPARTURE_TIME) {
            var remaining = Duration.between(after.now(), plan.departure());
            boolean passed = remaining.compareTo(Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES)) >= 0;
            observation = Observation.measured(Source.DEVICE_CLOCK, after.now(), remaining.toSeconds(), passed);
            next = passed ? Status.RUNNING : Status.DEADLINE_BLOCKED;
        } else {
            if (reading == null || CoreBatteryStatus.capacity(reading.orElse(-1)).isEmpty()) {
                return stop(Status.CHARGE_UNAVAILABLE);
            }
            int charge = reading.getAsInt();
            boolean passed = charge >= plan.minimum() && charge == plan.observedCharge().orElse(-1);
            observation = Observation.measured(Source.BATTERY_MANAGER, after.now(), charge, passed);
            next = passed ? Status.CHECKS_PASSED : Status.CHARGE_BLOCKED;
        }

        try {
            persist(active, active.receipt.with(check, observation, next));
        } catch (IOException | RuntimeException unavailable) {
            return journalUnavailable(active);
        }
        if (next != Status.RUNNING) release(active);
        return outcome(next, id);
    }

    public synchronized Outcome cancel() {
        offer = null;
        return run == null ? outcome(Status.CANCELLED, null) : stop(Status.CANCELLED);
    }

    private Outcome stop(Status reason) {
        var active = run;
        run = null; // Revoke before any terminal journal write.
        var id = active.receipt.sessionId();
        try {
            persist(active, active.receipt.stop(reason));
            return outcome(reason, id);
        } catch (IOException | RuntimeException unavailable) {
            return outcome(Status.JOURNAL_UNAVAILABLE, id);
        } finally {
            journal.release(id);
        }
    }

    private void persist(Run active, Receipt next) throws IOException {
        journal.replace(active.receipt, next);
        active.receipt = next;
    }

    private Outcome journalUnavailable(Run active) {
        release(active);
        return outcome(Status.JOURNAL_UNAVAILABLE, active.receipt.sessionId());
    }

    private void release(Run active) {
        run = null;
        journal.release(active.receipt.sessionId());
    }

    private record Snapshot(Status error, long elapsed, ZonedDateTime now) {
        static Snapshot error(Status error) { return new Snapshot(error, 0, null); }
    }

    private Snapshot inspect(Run active) {
        var current = inspect(active.session);
        if (current.error() != null) return current;
        if (current.elapsed() < active.last.elapsed() || current.now().isBefore(active.last.now())) {
            return Snapshot.error(Status.STALE);
        }
        active.last = current;
        return current;
    }

    private Snapshot inspect(CoreGoalSession expected) {
        try {
            if (!context.androidAvailable()) return Snapshot.error(Status.ANDROID_UNAVAILABLE);
            if (!eligible(expected) || !context.isCurrent(expected)) return Snapshot.error(Status.PLAN_CHANGED);
        } catch (RuntimeException unavailable) {
            return Snapshot.error(Status.ANDROID_UNAVAILABLE);
        }
        try {
            long elapsed = context.elapsed();
            var now = context.now();
            if (now == null) return Snapshot.error(Status.CLOCK_UNAVAILABLE);
            if (!androidAvailable()) return Snapshot.error(Status.ANDROID_UNAVAILABLE);
            return expected.expire(elapsed, now) == expected
                    ? new Snapshot(null, elapsed, now) : Snapshot.error(Status.STALE);
        } catch (RuntimeException unavailable) {
            return Snapshot.error(Status.CLOCK_UNAVAILABLE);
        }
    }

    private boolean androidAvailable() {
        try {
            return context.androidAvailable();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static Outcome outcome(Status status, UUID id) { return new Outcome(status, id); }
}
