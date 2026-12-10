package com.desmond.gptwake;

import com.desmond.gptwake.LocalExecutionEngine.Check;
import com.desmond.gptwake.LocalExecutionEngine.Receipt;
import com.desmond.gptwake.LocalExecutionEngine.Status;

/** Describes observed failures. Recovery actions still have to pass the execution engine's gates. */
public final class ExecutionErrorClassifier {
    public enum Category { SOURCE_UNAVAILABLE, PERMISSION_REVOKED, PLAN_STALE, JOURNAL_WRITE_FAILED, UNKNOWN }
    public enum Phase { BEFORE_OPERATION, AFTER_OBSERVATION, SAVE_RESULT, SAVE_STOP, READ_HISTORY }
    public enum Reason {
        CLOCK_UNAVAILABLE, BATTERY_UNAVAILABLE, ANDROID_ACCESS_LOST, USER_CANCELLED,
        PLAN_CHANGED, SNAPSHOT_STALE, DEADLINE_CHANGED, BATTERY_CHANGED,
        JOURNAL_STAGE_FAILED, JOURNAL_REPLACEMENT_UNCERTAIN, JOURNAL_READBACK_FAILED,
        JOURNAL_UNREADABLE, JOURNAL_CONFLICT, EVIDENCE_INVALID, VALIDATION_UNAVAILABLE, UNSPECIFIED
    }
    public enum Advice { START_NEW, RESTORE_ACCESS, REVIEW_PLAN, VERIFY_JOURNAL, STOP }

    public record Failure(Category category, Reason reason, Check operation, Phase phase,
                          Status status, Receipt lastConfirmed, Reason precedingReason) {
        public Advice advice() {
            return switch (category) {
                case SOURCE_UNAVAILABLE -> Advice.START_NEW;
                case PERMISSION_REVOKED -> reason == Reason.USER_CANCELLED ? Advice.START_NEW : Advice.RESTORE_ACCESS;
                case PLAN_STALE -> Advice.REVIEW_PLAN;
                case JOURNAL_WRITE_FAILED -> Advice.VERIFY_JOURNAL;
                case UNKNOWN -> switch (reason) {
                    case JOURNAL_UNREADABLE, JOURNAL_CONFLICT -> Advice.VERIFY_JOURNAL;
                    default -> status == Status.JOURNAL_UNAVAILABLE ? Advice.VERIFY_JOURNAL : Advice.STOP;
                };
            };
        }

        public boolean outcomeUnknown() {
            if (phase == Phase.SAVE_RESULT) return true;
            if (phase == Phase.AFTER_OBSERVATION) {
                return reason != Reason.BATTERY_CHANGED && reason != Reason.DEADLINE_CHANGED;
            }
            if (phase != Phase.SAVE_STOP && phase != Phase.READ_HISTORY || lastConfirmed == null) return false;
            for (var op : lastConfirmed.operations()) {
                if (op.check() == operation && op.observation().result() == LocalExecutionEngine.Result.IN_PROGRESS) {
                    return true;
                }
            }
            return false;
        }
    }

    private ExecutionErrorClassifier() {}

    static Failure classify(Status status, Reason reason, Check operation, Phase phase,
                            Receipt lastConfirmed, Reason precedingReason) {
        var category = switch (reason) {
            case CLOCK_UNAVAILABLE, BATTERY_UNAVAILABLE -> Category.SOURCE_UNAVAILABLE;
            case ANDROID_ACCESS_LOST, USER_CANCELLED -> Category.PERMISSION_REVOKED;
            case PLAN_CHANGED, SNAPSHOT_STALE, DEADLINE_CHANGED, BATTERY_CHANGED -> Category.PLAN_STALE;
            case JOURNAL_STAGE_FAILED, JOURNAL_REPLACEMENT_UNCERTAIN, JOURNAL_READBACK_FAILED ->
                    Category.JOURNAL_WRITE_FAILED;
            default -> Category.UNKNOWN;
        };
        return new Failure(category, reason, operation, phase, status, lastConfirmed, precedingReason);
    }
}
