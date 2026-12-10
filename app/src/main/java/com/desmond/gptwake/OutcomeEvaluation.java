package com.desmond.gptwake;

import com.desmond.gptwake.LocalExecutionEngine.Operation;
import com.desmond.gptwake.LocalExecutionEngine.Receipt;
import com.desmond.gptwake.LocalExecutionEngine.Source;
import com.desmond.gptwake.LocalExecutionEngine.Status;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.Objects;
import java.util.UUID;

/** Evaluates the observed conditions of one pre-departure check. */
public final class OutcomeEvaluation {
    public enum State { CONFIRMED, NOT_MET, UNKNOWN }

    public record Criteria(CoreGoalSession.Goal goal, UUID planId, long version, UUID sessionId,
                           StrategyEvaluationEngine.Route route, ZonedDateTime departure,
                           int minimum, int reviewMinutes, long capturedAtMs) {
        public Criteria {
            Objects.requireNonNull(planId);
            Objects.requireNonNull(sessionId);
            Objects.requireNonNull(departure);
            if (goal != CoreGoalSession.Goal.PREPARE_PHONE || route != StrategyEvaluationEngine.Route.REQUIRED
                    || version < 1 || !validCharge(minimum) || reviewMinutes < 1 || reviewMinutes > 1440
                    || capturedAtMs <= 0 || !Instant.ofEpochMilli(capturedAtMs).isBefore(departure.toInstant())) {
                throw new IllegalArgumentException("Invalid outcome criteria");
            }
        }

        static Criteria from(CoreGoalSession session, UUID run) {
            var plan = session.goalPlan();
            var source = plan.sourceSnapshot();
            return new Criteria(plan.goalId(), plan.planId(), plan.version(), run, session.latestStrategy().route(),
                    source.departure(), source.minimum(), DeparturePlanner.REVIEW_MINUTES,
                    source.capturedAt().toInstant().toEpochMilli());
        }

        public boolean matches(CoreGoalSession session) {
            return LocalExecutionEngine.eligible(session) && equals(from(session, sessionId));
        }

        private boolean matches(Receipt receipt) {
            return receipt.orchestrated() && sessionId.equals(receipt.sessionId())
                    && planId.equals(receipt.planId()) && version == receipt.version();
        }
    }

    public record Measurement(Source source, long receivedAtMs, long value) {
        public Measurement {
            if (receivedAtMs <= 0 || source != Source.DEVICE_CLOCK
                    && (source != Source.BATTERY_MANAGER || !validCharge(value))) {
                throw new IllegalArgumentException("Invalid outcome measurement");
            }
        }
    }

    public record Finding(State state, Measurement measurement, boolean awaiting) {}

    public record Evaluation(Criteria criteria, Status status, long evaluatedAtMs, Measurement time,
                             Measurement battery, boolean timeAwaiting, boolean batteryAwaiting) {
        public Evaluation {
            Objects.requireNonNull(criteria);
            Objects.requireNonNull(status);
            if (evaluatedAtMs < criteria.capturedAtMs()
                    || !valid(time, Source.DEVICE_CLOCK, criteria.capturedAtMs(), evaluatedAtMs)
                    || !valid(battery, Source.BATTERY_MANAGER, criteria.capturedAtMs(), evaluatedAtMs)
                    || battery != null && (time == null || battery.receivedAtMs() < time.receivedAtMs())
                    || timeAwaiting && time != null || batteryAwaiting && battery != null
                    || status != Status.RUNNING && (timeAwaiting || batteryAwaiting)) {
                throw new IllegalArgumentException("Invalid outcome evidence");
            }
        }

        public Finding timeCondition() {
            return finding(time, criteria.reviewMinutes() * 60L, timeAwaiting);
        }

        public Finding batteryCondition() {
            return finding(battery, criteria.minimum(), batteryAwaiting);
        }

        public boolean beforeDeparture() {
            long observedAt = battery != null ? battery.receivedAtMs() : evaluatedAtMs;
            return Instant.ofEpochMilli(observedAt).isBefore(criteria.departure().toInstant());
        }

        public boolean saveable() {
            return time != null && switch (status) {
                case CHECKS_PASSED, DEADLINE_BLOCKED, CHARGE_BLOCKED, CANCELLED, STALE,
                        PLAN_CHANGED, ANDROID_UNAVAILABLE, CHARGE_UNAVAILABLE, CLOCK_UNAVAILABLE -> true;
                default -> false;
            };
        }

        private static Finding finding(Measurement observed, long minimum, boolean awaiting) {
            return new Finding(observed == null ? State.UNKNOWN
                    : observed.value() >= minimum ? State.CONFIRMED : State.NOT_MET, observed, awaiting);
        }
    }

    private OutcomeEvaluation() {}

    public static Evaluation evaluate(Criteria criteria, Receipt receipt, Instant now, boolean interrupted) {
        if (criteria == null || receipt == null || now == null || !criteria.matches(receipt)) return null;
        long at = now.toEpochMilli();
        if (at < criteria.capturedAtMs()) return null;
        var clock = receipt.operations().get(0);
        var charge = receipt.operations().get(1);
        var time = measure(clock, Source.DEVICE_CLOCK, criteria.capturedAtMs(), at);
        var battery = time == null ? null : measure(charge, Source.BATTERY_MANAGER, time.receivedAtMs(), at);
        Status status = interrupted ? Status.INTERRUPTED : receipt.status();
        boolean waiting = status == Status.RUNNING;
        return new Evaluation(criteria, status, at, time, battery,
                waiting && time == null && awaiting(clock), waiting && battery == null && awaiting(charge));
    }

    private static Measurement measure(Operation operation, Source source, long after, long now) {
        var o = operation.observation();
        boolean observed = switch (operation.state()) {
            case COMPLETED -> o.result() == LocalExecutionEngine.Result.VERIFIED;
            case BLOCKED -> o.result() == LocalExecutionEngine.Result.BLOCKED;
            default -> false;
        };
        if (!observed || operation.startedAtMs() < after || o.source() != source
                || o.receivedAtMs() < operation.startedAtMs() || o.receivedAtMs() > now
                || source == Source.BATTERY_MANAGER && !validCharge(o.value())) return null;
        return new Measurement(source, o.receivedAtMs(), o.value());
    }

    private static boolean awaiting(Operation operation) {
        return switch (operation.state()) {
            case READY, PENDING, RUNNING -> true;
            default -> false;
        };
    }

    private static boolean valid(Measurement value, Source source, long after, long now) {
        return value == null || value.source() == source && value.receivedAtMs() >= after && value.receivedAtMs() <= now;
    }

    private static boolean validCharge(long value) {
        return value >= 0 && value <= 100;
    }
}
