package com.desmond.gptwake;

import com.desmond.gptwake.ExecutionErrorClassifier.Failure;
import com.desmond.gptwake.ExecutionErrorClassifier.Phase;
import com.desmond.gptwake.ExecutionErrorClassifier.Reason;
import java.io.IOException;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;

/** One user-authorized run of the local departure checks. */
public final class LocalExecutionEngine {
    public enum Status {
        RUNNING, AWAITING_APPROVAL, CHECKS_PASSED, DISABLED, NO_GRANT, BUSY, CANCELLED,
        PLAN_CHANGED, STALE, ANDROID_UNAVAILABLE, CLOCK_UNAVAILABLE, CHARGE_UNAVAILABLE,
        DEADLINE_BLOCKED, CHARGE_BLOCKED, JOURNAL_UNAVAILABLE, INTERRUPTED
    }

    public enum Check { DEPARTURE_TIME, BATTERY, VERIFY_LOCAL_EVIDENCE }
    public enum OperationState { PENDING, READY, RUNNING, COMPLETED, FAILED, BLOCKED, CANCELLED }
    public enum Result { PENDING, IN_PROGRESS, VERIFIED, BLOCKED, UNCONFIRMED }
    public enum Source { DEVICE_CLOCK, BATTERY_MANAGER, LOCAL_JOURNAL }

    public record Observation(Result result, Source source, long receivedAtMs, long value) {
        static Observation pending() { return new Observation(Result.PENDING, null, 0, 0); }

        static Observation started() { return new Observation(Result.IN_PROGRESS, null, 0, 0); }

        static Observation unknown() { return new Observation(Result.UNCONFIRMED, null, 0, 0); }

        static Observation measured(Source source, ZonedDateTime received, long value, boolean passed) {
            return new Observation(passed ? Result.VERIFIED : Result.BLOCKED, source,
                    received.toInstant().toEpochMilli(), value);
        }
    }

    public record Operation(Check check, OperationState state, long startedAtMs, Observation observation) {
        Operation withState(OperationState next, Observation observed) {
            return new Operation(check, next, startedAtMs, observed);
        }

        static Operation legacy(Check check, Observation observation) {
            var state = switch (observation.result()) {
                case PENDING -> OperationState.PENDING;
                case IN_PROGRESS -> OperationState.RUNNING;
                case VERIFIED -> OperationState.COMPLETED;
                case BLOCKED -> OperationState.BLOCKED;
                case UNCONFIRMED -> OperationState.FAILED;
            };
            return new Operation(check, state, 0, observation);
        }
    }

    public record Receipt(UUID sessionId, UUID planId, long version, Status status,
                          List<Operation> operations, boolean cancelled) {
        public Receipt {
            operations = List.copyOf(operations);
        }

        Receipt(UUID sessionId, UUID planId, long version, Status status,
                Observation departure, Observation battery, boolean cancelled) {
            this(sessionId, planId, version, status, List.of(Operation.legacy(Check.DEPARTURE_TIME, departure),
                    Operation.legacy(Check.BATTERY, battery)), cancelled);
        }

        static Receipt orchestrated(GoalPlan plan) {
            return new Receipt(UUID.randomUUID(), plan.planId(), plan.version(), Status.RUNNING, List.of(
                    new Operation(Check.DEPARTURE_TIME, OperationState.READY, 0, Observation.pending()),
                    new Operation(Check.BATTERY, OperationState.PENDING, 0, Observation.pending()),
                    new Operation(Check.VERIFY_LOCAL_EVIDENCE, OperationState.PENDING, 0, Observation.pending())), false);
        }

        public Observation departure() { return operations.get(0).observation(); }
        public Observation battery() { return operations.get(1).observation(); }
        public boolean orchestrated() { return operations.size() == 3; }

        Check ready() {
            for (var operation : operations) {
                if (operation.state() == OperationState.READY) return operation.check();
            }
            return null;
        }

        Receipt start(Check check, ZonedDateTime now) {
            if (!orchestrated()) return with(check, Observation.started(), Status.RUNNING);
            var updated = new ArrayList<>(operations);
            updated.set(check.ordinal(), new Operation(check, OperationState.RUNNING,
                    now.toInstant().toEpochMilli(), Observation.started()));
            return new Receipt(sessionId, planId, version, Status.RUNNING, updated, false);
        }

        Receipt with(Check check, Observation observation, Status nextStatus) {
            if (!orchestrated()) {
                return new Receipt(sessionId, planId, version, nextStatus,
                        check == Check.DEPARTURE_TIME ? observation : departure(),
                        check == Check.BATTERY ? observation : battery(), false);
            }
            var updated = new ArrayList<>(operations);
            int index = check.ordinal();
            var state = observation.result() == Result.VERIFIED ? OperationState.COMPLETED : OperationState.BLOCKED;
            updated.set(index, updated.get(index).withState(state, observation));
            if (nextStatus == Status.RUNNING) {
                var next = updated.get(index + 1);
                updated.set(index + 1, next.withState(OperationState.READY, next.observation()));
            }
            return new Receipt(sessionId, planId, version, nextStatus, updated, false);
        }

        Receipt stop(Status reason) {
            if (!orchestrated()) {
                return new Receipt(sessionId, planId, version, reason,
                        stopped(departure()), stopped(battery()), reason == Status.CANCELLED);
            }
            var updated = new ArrayList<>(operations);
            for (int i = 0; i < updated.size(); i++) {
                var operation = updated.get(i);
                if (operation.state() != OperationState.READY && operation.state() != OperationState.RUNNING) continue;
                var state = switch (reason) {
                    case CANCELLED -> OperationState.CANCELLED;
                    case PLAN_CHANGED, STALE, ANDROID_UNAVAILABLE -> OperationState.BLOCKED;
                    default -> OperationState.FAILED;
                };
                updated.set(i, operation.withState(state, stopped(operation.observation())));
                break;
            }
            return new Receipt(sessionId, planId, version, reason, updated, reason == Status.CANCELLED);
        }

        private static Observation stopped(Observation value) {
            return value.result() == Result.IN_PROGRESS ? Observation.unknown() : value;
        }
    }

    /** Initial confirmation. In orchestration mode this grants just the departure-time operation. */
    public static final class Offer {
        private final CoreGoalSession session;
        private final long revision;
        private Offer(CoreGoalSession session, long revision) {
            this.session = session;
            this.revision = revision;
        }
    }

    /** Bound to the only ready operation of this run and consumed before entering it. */
    public static final class StepOffer {
        private final UUID sessionId;
        private final Check check;
        private StepOffer(UUID sessionId, Check check) {
            this.sessionId = sessionId;
            this.check = check;
        }
        public Check check() { return check; }
    }

    public record Outcome(Status status, UUID sessionId, Failure failure) {
        public Outcome(Status status, UUID sessionId) { this(status, sessionId, null); }
    }

    interface Context {
        boolean androidAvailable();
        boolean isCurrent(CoreGoalSession expected);
        default long revision() { return 0; }
        long elapsed();
        ZonedDateTime now();
        OptionalInt battery();
    }

    interface Journal {
        boolean begin(Receipt receipt) throws IOException;
        void replace(Receipt expected, Receipt next) throws IOException;
        void release(UUID id);
        default void verify(Receipt acknowledged, boolean requireHistory) throws IOException {
            throw new IOException("Journal verification unavailable");
        }
    }

    private static final class Run {
        final CoreGoalSession session;
        final long revision;
        Receipt receipt;
        StepOffer stepOffer;
        boolean advancing;
        Snapshot last;

        Run(CoreGoalSession session, long revision, Receipt receipt, Snapshot last) {
            this.session = session;
            this.revision = revision;
            this.receipt = receipt;
            this.last = last;
        }
    }

    private final boolean enabled;
    private final boolean orchestrated;
    private final boolean recovery;
    private boolean journalBlocked;
    private boolean requireHistory;
    private CoreGoalSession rejectedPlan;
    private Receipt recoveryCheckpoint;
    private final Context context;
    private final Journal journal;
    private Offer offer;
    private Run run;
    private OutcomeEvaluation.Criteria outcomeCriteria;

    LocalExecutionEngine(boolean enabled, Context context, Journal journal) {
        this(enabled, false, context, journal);
    }

    LocalExecutionEngine(boolean enabled, boolean orchestrated, Context context, Journal journal) {
        this(enabled, orchestrated, false, context, journal);
    }

    LocalExecutionEngine(boolean enabled, boolean orchestrated, boolean recovery, Context context, Journal journal) {
        this.recovery = enabled && orchestrated && recovery;
        this.enabled = enabled;
        this.orchestrated = orchestrated;
        this.context = context;
        this.journal = journal;
    }

    public static boolean enabled() {
        return BuildConfig.CORE_CONTROLLED_EXECUTION && StrategyEvaluationEngine.enabled()
                && CorePhonePlanning.goalSessionEnabled();
    }

    public static boolean orchestrationEnabled() {
        return BuildConfig.CORE_EXECUTION_ORCHESTRATION && enabled();
    }

    public static boolean recoveryEnabled() {
        return BuildConfig.CORE_EXECUTION_RECOVERY && orchestrationEnabled();
    }

    public static boolean eligible(CoreGoalSession session) {
        var plan = session.goalPlan();
        var decision = session.latestStrategy();
        return plan != null && plan.goalId() == CoreGoalSession.Goal.PREPARE_PHONE
                && decision != null && decision.route() == StrategyEvaluationEngine.Route.REQUIRED
                && decision.steps().equals(List.of(GoalStep.Id.REVIEW_DEADLINE, GoalStep.Id.CONFIRM_MANUALLY));
    }

    public synchronized boolean canPropose(CoreGoalSession session) {
        return enabled && run == null && !journalBlocked && session != rejectedPlan && eligible(session);
    }

    public synchronized Offer propose(CoreGoalSession session) {
        if (!canPropose(session)) return null;
        offer = new Offer(session, orchestrated ? context.revision() : 0);
        return offer;
    }

    public synchronized Outcome confirm(Offer confirmation) {
        if (!enabled) return outcome(Status.DISABLED, null);
        if (journalBlocked) return outcome(Status.JOURNAL_UNAVAILABLE, null);
        if (run != null) return outcome(Status.BUSY, null);
        if (confirmation == null || confirmation != offer) return outcome(Status.NO_GRANT, null);
        offer = null;
        var session = confirmation.session;
        var snapshot = inspect(session, confirmation.revision);
        if (snapshot.error() != null) {
            return failure(snapshot.error(), null, snapshot.reason(), Check.DEPARTURE_TIME, Phase.BEFORE_OPERATION, null, null);
        }
        var plan = session.goalPlan();
        if (orchestrated) {
            var option = StrategyEvaluationEngine.evaluate(GoalPlanAnalysis.analyze(plan))
                    .option(StrategyEvaluationEngine.Route.REQUIRED);
            if (option == null || !StrategyDecision.from(option).equals(session.latestStrategy())) {
                return failure(Status.PLAN_CHANGED, null, Reason.PLAN_CHANGED, Check.DEPARTURE_TIME,
                        Phase.BEFORE_OPERATION, null, null);
            }
        }
        var receipt = orchestrated ? Receipt.orchestrated(plan) : new Receipt(UUID.randomUUID(), plan.planId(),
                plan.version(), Status.RUNNING, Observation.pending(), Observation.pending(), false);
        try {
            if (!journal.begin(receipt)) return outcome(Status.BUSY, null);
        } catch (IOException | RuntimeException unavailable) {
            return journalFailure(null, Check.DEPARTURE_TIME, Phase.BEFORE_OPERATION, unavailable, null);
        }
        if (recovery && CoreGoalMemory.experienceEnabled()) {
            outcomeCriteria = OutcomeEvaluation.Criteria.from(session, receipt.sessionId());
        }
        var active = new Run(session, confirmation.revision, receipt, snapshot);
        run = active;
        var after = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, receipt.sessionId());
        if (after.error() != null) return stop(after.error(), after.reason(), Check.DEPARTURE_TIME, Phase.BEFORE_OPERATION);
        return orchestrated ? execute(active, Check.DEPARTURE_TIME) : outcome(Status.RUNNING, receipt.sessionId());
    }

    public synchronized OutcomeEvaluation.Criteria outcomeCriteria(UUID id) {
        return outcomeCriteria != null && outcomeCriteria.sessionId().equals(id) ? outcomeCriteria : null;
    }

    public synchronized StepOffer nextApproval(UUID id) {
        var active = run;
        if (!orchestrated || active == null || active.advancing || !active.receipt.sessionId().equals(id)) return null;
        var check = active.receipt.ready();
        if (check == null || check == Check.DEPARTURE_TIME) return null;
        if (active.stepOffer == null) active.stepOffer = new StepOffer(id, check);
        return active.stepOffer;
    }

    public synchronized Outcome confirmStep(StepOffer approval) {
        var active = run;
        if (!orchestrated || active == null || active.advancing || approval == null
                || approval != active.stepOffer || approval.check != active.receipt.ready()) {
            return outcome(Status.NO_GRANT, approval == null ? null : approval.sessionId);
        }
        active.stepOffer = null;
        return execute(active, approval.check);
    }

    public synchronized Outcome advance(UUID id) {
        if (!enabled) return outcome(Status.DISABLED, id);
        var active = run;
        if (orchestrated || active == null || !active.receipt.sessionId().equals(id)) return outcome(Status.NO_GRANT, id);
        if (active.advancing) return outcome(Status.BUSY, id);
        var check = active.receipt.departure().result() == Result.VERIFIED ? Check.BATTERY : Check.DEPARTURE_TIME;
        return execute(active, check);
    }

    private Outcome execute(Run active, Check check) {
        active.advancing = true;
        try {
            return executeCheck(active, check);
        } finally {
            active.advancing = false;
        }
    }

    private Outcome executeCheck(Run active, Check check) {
        var id = active.receipt.sessionId();
        var before = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, id);
        if (before.error() != null) return stop(before.error(), before.reason(), check, Phase.BEFORE_OPERATION);
        if (orchestrated && !ready(active.receipt, check)) {
            return stop(Status.PLAN_CHANGED, Reason.EVIDENCE_INVALID, check, Phase.BEFORE_OPERATION);
        }
        try {
            persist(active, active.receipt.start(check, before.now()));
        } catch (IOException | RuntimeException unavailable) {
            return journalFailure(active, check, Phase.BEFORE_OPERATION, unavailable, null);
        }

        var start = inspect(active);
        if (run != active) return outcome(Status.NO_GRANT, id);
        if (start.error() != null) return stop(start.error(), start.reason(), check, Phase.BEFORE_OPERATION);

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
        if (after.error() != null) return stop(after.error(), after.reason(), check, Phase.AFTER_OBSERVATION);
        var plan = active.session.goalPlan().sourceSnapshot();
        Observation observation;
        Status next;
        if (check == Check.DEPARTURE_TIME) {
            var remaining = Duration.between(after.now(), plan.departure());
            boolean passed = remaining.compareTo(Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES)) >= 0;
            observation = Observation.measured(Source.DEVICE_CLOCK, after.now(), remaining.toSeconds(), passed);
            next = passed ? Status.RUNNING : Status.DEADLINE_BLOCKED;
        } else if (check == Check.BATTERY) {
            if (reading == null || CoreBatteryStatus.capacity(reading.orElse(-1)).isEmpty()) {
                return stop(Status.CHARGE_UNAVAILABLE, Reason.BATTERY_UNAVAILABLE, check, Phase.AFTER_OBSERVATION);
            }
            int charge = reading.getAsInt();
            boolean passed = charge >= plan.minimum() && charge == plan.observedCharge().orElse(-1);
            observation = Observation.measured(Source.BATTERY_MANAGER, after.now(), charge, passed);
            next = passed ? (orchestrated ? Status.RUNNING : Status.CHECKS_PASSED) : Status.CHARGE_BLOCKED;
        } else {
            if (!verifiedEvidence(active.receipt, plan, after.now())) {
                var elapsedWindow = Duration.between(after.now(), plan.departure());
                var reason = elapsedWindow.compareTo(Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES)) < 0
                        ? Reason.DEADLINE_CHANGED : Reason.EVIDENCE_INVALID;
                return stop(Status.STALE, reason, check, Phase.AFTER_OBSERVATION);
            }
            observation = Observation.measured(Source.LOCAL_JOURNAL, after.now(), 0, true);
            next = Status.CHECKS_PASSED;
        }

        try {
            persist(active, active.receipt.with(check, observation, next));
        } catch (IOException | RuntimeException unavailable) {
            return journalFailure(active, check, Phase.SAVE_RESULT, unavailable, null);
        }
        if (run != active) return outcome(Status.NO_GRANT, id);
        if (next != Status.RUNNING) release(active);
        if (next == Status.DEADLINE_BLOCKED || next == Status.CHARGE_BLOCKED) {
            var reason = next == Status.DEADLINE_BLOCKED ? Reason.DEADLINE_CHANGED : Reason.BATTERY_CHANGED;
            rejectPlan(active, reason);
            return failure(next, id, reason, check, Phase.AFTER_OBSERVATION, active.receipt, null);
        }
        return outcome(orchestrated && next == Status.RUNNING ? Status.AWAITING_APPROVAL : next, id);
    }

    private static boolean ready(Receipt receipt, Check check) {
        if (check != receipt.ready()) return false;
        for (int i = 0; i < check.ordinal(); i++) {
            if (receipt.operations().get(i).state() != OperationState.COMPLETED) return false;
        }
        return true;
    }

    private static boolean verifiedEvidence(Receipt receipt, DeparturePlanner.Plan plan, ZonedDateTime now) {
        var time = receipt.departure();
        var battery = receipt.battery();
        long capturedAt = plan.capturedAt().toInstant().toEpochMilli();
        var minimumWindow = Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES);
        return time.result() == Result.VERIFIED && time.source() == Source.DEVICE_CLOCK
                && battery.result() == Result.VERIFIED && battery.source() == Source.BATTERY_MANAGER
                && time.receivedAtMs() >= capturedAt && battery.receivedAtMs() >= time.receivedAtMs()
                && battery.receivedAtMs() <= now.toInstant().toEpochMilli()
                && time.value() >= minimumWindow.toSeconds() && battery.value() >= plan.minimum()
                && battery.value() == plan.observedCharge().orElse(-1)
                && Duration.between(now, plan.departure()).compareTo(minimumWindow) >= 0;
    }

    public synchronized Outcome cancel() {
        return revoke(Status.CANCELLED, Reason.USER_CANCELLED);
    }

    public synchronized Outcome invalidatePlan(boolean expired) {
        var active = run;
        var pending = offer;
        if (active != null || pending != null) {
            if (expired) {
                if (!androidAvailable()) return revokePermission();
            } else {
                // An edit may arrive after expiry but before the card's next timer tick.
                var before = active == null ? inspect(pending.session, pending.revision) : inspect(active);
                if (before.error() == Status.STALE || before.error() == Status.ANDROID_UNAVAILABLE) {
                    return revoke(before.error(), before.reason());
                }
            }
        }
        return expired ? revoke(Status.STALE, Reason.SNAPSHOT_STALE) : revoke(Status.PLAN_CHANGED, Reason.PLAN_CHANGED);
    }

    public synchronized Outcome revokePermission() {
        return revoke(Status.ANDROID_UNAVAILABLE, Reason.ANDROID_ACCESS_LOST);
    }

    private Outcome revoke(Status status, Reason reason) {
        offer = null;
        if (run == null) return outcome(status, null);
        var check = frontier(run.receipt);
        var phase = run.advancing ? Phase.AFTER_OBSERVATION : Phase.BEFORE_OPERATION;
        return stop(status, reason, check, phase);
    }

    private static Check frontier(Receipt receipt) {
        for (var op : receipt.operations()) {
            if (op.state() == OperationState.PENDING || op.state() == OperationState.READY
                    || op.state() == OperationState.RUNNING) return op.check();
        }
        return null;
    }

    private Outcome stop(Status status, Reason reason, Check check, Phase phase) {
        var active = run;
        run = null; // Revoke before any terminal journal write.
        var id = active.receipt.sessionId();
        rejectPlan(active, reason);
        try {
            persist(active, active.receipt.stop(status));
            return failure(status, id, reason, check, phase, active.receipt, null);
        } catch (IOException | RuntimeException unavailable) {
            return journalFailure(active, check, Phase.SAVE_STOP, unavailable, reason);
        } finally {
            journal.release(id);
        }
    }

    private void rejectPlan(Run active, Reason reason) {
        if (!recovery) return;
        switch (reason) {
            case DEADLINE_CHANGED, BATTERY_CHANGED, EVIDENCE_INVALID -> rejectedPlan = active.session;
            default -> { }
        }
    }

    private void persist(Run active, Receipt next) throws IOException {
        journal.replace(active.receipt, next);
        active.receipt = next;
    }

    private Outcome journalFailure(Run active, Check check, Phase phase, Exception unavailable, Reason preceding) {
        UUID id = active == null ? null : active.receipt.sessionId();
        if (active != null && run == active) release(active);
        if (recovery) {
            journalBlocked = true;
            if (active != null) recoveryCheckpoint = active.receipt;
        }
        var reason = unavailable instanceof LocalExecutionJournal.JournalFailure fault ? switch (fault.fault) {
            case READ -> Reason.JOURNAL_UNREADABLE;
            case CONFLICT -> Reason.JOURNAL_CONFLICT;
            case STAGE -> Reason.JOURNAL_STAGE_FAILED;
            case REPLACEMENT -> Reason.JOURNAL_REPLACEMENT_UNCERTAIN;
            case READBACK -> Reason.JOURNAL_READBACK_FAILED;
        } : Reason.UNSPECIFIED;
        if (recovery && (reason == Reason.JOURNAL_UNREADABLE || reason == Reason.JOURNAL_CONFLICT
                || reason == Reason.JOURNAL_READBACK_FAILED)) requireHistory = true;
        return failure(Status.JOURNAL_UNAVAILABLE, id, reason, check, phase, recoveryCheckpoint, preceding);
    }

    public synchronized Outcome historyUnavailable() {
        if (!recovery) return outcome(Status.JOURNAL_UNAVAILABLE, null);
        offer = null;
        if (run != null) {
            recoveryCheckpoint = run.receipt;
            release(run);
        }
        journalBlocked = true;
        requireHistory = true;
        return failure(Status.JOURNAL_UNAVAILABLE, recoveryCheckpoint == null ? null : recoveryCheckpoint.sessionId(),
                Reason.JOURNAL_UNREADABLE, recoveryCheckpoint == null ? null : frontier(recoveryCheckpoint),
                Phase.READ_HISTORY, recoveryCheckpoint, null);
    }

    public synchronized boolean journalBlocked() { return journalBlocked; }

    /** A read-only check. Clearing the storage block creates neither a session nor a confirmation. */
    public synchronized boolean verifyRecoveryJournal() {
        if (!recovery || !journalBlocked || run != null || !androidAvailable()) return false;
        try {
            journal.verify(recoveryCheckpoint, requireHistory);
            if (!androidAvailable()) return false;
            journalBlocked = false;
            requireHistory = false;
            recoveryCheckpoint = null;
            return true;
        } catch (IOException | RuntimeException unavailable) {
            return false;
        }
    }

    private Outcome failure(Status status, UUID id, Reason reason, Check check, Phase phase,
                            Receipt lastConfirmed, Reason preceding) {
        return recovery ? new Outcome(status, id,
                ExecutionErrorClassifier.classify(status, reason, check, phase, lastConfirmed, preceding))
                : outcome(status, id);
    }

    private void release(Run active) {
        if (run == active) run = null;
        journal.release(active.receipt.sessionId());
    }

    private record Snapshot(Status error, Reason reason, long elapsed, ZonedDateTime now) {
        static Snapshot error(Status error, Reason reason) { return new Snapshot(error, reason, 0, null); }
    }

    private Snapshot inspect(Run active) {
        var current = inspect(active.session, active.revision);
        if (current.error() != null) return current;
        if (current.elapsed() < active.last.elapsed() || current.now().isBefore(active.last.now())) {
            return Snapshot.error(Status.STALE, Reason.SNAPSHOT_STALE);
        }
        active.last = current;
        return current;
    }

    private Snapshot inspect(CoreGoalSession expected, long revision) {
        try {
            if (!context.androidAvailable()) {
                return Snapshot.error(Status.ANDROID_UNAVAILABLE, Reason.ANDROID_ACCESS_LOST);
            }
            if (!current(expected, revision)) return Snapshot.error(Status.PLAN_CHANGED, Reason.PLAN_CHANGED);
        } catch (RuntimeException unavailable) {
            return Snapshot.error(Status.ANDROID_UNAVAILABLE, Reason.VALIDATION_UNAVAILABLE);
        }
        long elapsed;
        ZonedDateTime now;
        try {
            elapsed = context.elapsed();
            now = context.now();
        } catch (RuntimeException unavailable) {
            return Snapshot.error(Status.CLOCK_UNAVAILABLE, Reason.CLOCK_UNAVAILABLE);
        }
        if (now == null) return Snapshot.error(Status.CLOCK_UNAVAILABLE, Reason.CLOCK_UNAVAILABLE);
        try {
            if (!context.androidAvailable()) {
                return Snapshot.error(Status.ANDROID_UNAVAILABLE, Reason.ANDROID_ACCESS_LOST);
            }
            if (orchestrated && revision != context.revision()) {
                return Snapshot.error(Status.PLAN_CHANGED, Reason.PLAN_CHANGED);
            }
            return expected.expire(elapsed, now) == expected
                    ? new Snapshot(null, null, elapsed, now) : Snapshot.error(Status.STALE, Reason.SNAPSHOT_STALE);
        } catch (RuntimeException unavailable) {
            return Snapshot.error(recovery ? Status.ANDROID_UNAVAILABLE : Status.CLOCK_UNAVAILABLE,
                    Reason.VALIDATION_UNAVAILABLE);
        }
    }

    private boolean current(CoreGoalSession expected, long revision) {
        return (!orchestrated || revision == context.revision()) && eligible(expected) && context.isCurrent(expected);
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
