package com.desmond.gptwake;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.io.IOException;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

import com.desmond.gptwake.AdaptivePlanningEngine.Status;

/** UI-only access to local planning snapshots and the optional saved goal draft. */
public final class CorePhonePlanning {
    private static final String GOAL_STORE = "core_goal_session";
    private static final String GOAL_DRAFT = "draft";
    private static final String GOAL_HISTORY = "plan_history_v1";
    private static final String STRATEGY_HISTORY = "strategy_decisions_v1";
    private static final WeakHashMap<SharedPreferences, GoalPreferences> PENDING_RECOVERY = new WeakHashMap<>();

    private record GoalPreferences(String draft, String history, String strategies) {
        static GoalPreferences read(SharedPreferences store) {
            var pending = pendingRecovery(store);
            return pending != null ? pending : new GoalPreferences(store.getString(GOAL_DRAFT, null),
                    store.getString(GOAL_HISTORY, null), readStrategies(store));
        }

        static GoalPreferences from(CoreGoalSession session) {
            return new GoalPreferences(session.save(), session.saveHistory(), session.saveStrategyHistory());
        }

        boolean matches(CoreGoalSession expected) {
            var encoded = from(expected);
            return Objects.equals(draft, encoded.draft) && Objects.equals(history, encoded.history)
                    && (Objects.equals(strategies, encoded.strategies) || expected.strategyHistory().equals(
                    StrategyDecision.History.restore(strategies, expected.latestPlan(), expected.previousGoalPlan())));
        }

        boolean commit(SharedPreferences store) {
            return store.edit().putString(GOAL_DRAFT, draft).putString(GOAL_HISTORY, history)
                    .putString(STRATEGY_HISTORY, strategies).commit();
        }
    }

    private static String readStrategies(SharedPreferences store) {
        try {
            return store.getString(STRATEGY_HISTORY, null);
        } catch (ClassCastException invalidStrategies) {
            return null;
        }
    }

    public record Result(DeparturePlanner.Plan plan, DeparturePlanner.InputError error) {}
    public record Draft(String departure, String minimum, Result result) {
        public static Draft empty() { return new Draft("", "", null); }
        public Draft editDeparture(String value) { return new Draft(value, minimum, null); }
        public Draft editMinimum(String value) { return new Draft(departure, value, null); }
        public Draft generate(Activity activity) {
            return new Draft(departure, minimum, CorePhonePlanning.generate(activity, departure, minimum));
        }
    }

    private CorePhonePlanning() {}

    public static boolean enabled() {
        return BuildConfig.CORE_PLANNING && !BuildConfig.TELEGRAM_ENABLED;
    }

    public static boolean goalSessionEnabled() {
        return BuildConfig.CORE_GOAL_SESSION && enabled();
    }

    public static boolean goalSessionAvailable(Activity activity) {
        return goalSessionEnabled() && mayCapture(activity);
    }

    public static CoreGoalSession restoreGoalSession(Activity activity) {
        if (!goalSessionAvailable(activity)) return CoreGoalSession.empty();
        try {
            var store = activity.getSharedPreferences(GOAL_STORE, Context.MODE_PRIVATE);
            var recovery = pendingRecovery(store);
            if (recovery != null) return CoreGoalSession.restore(recovery.draft(), recovery.history(), recovery.strategies());
            String draft = store.getString(GOAL_DRAFT, null);
            if (GoalDecompositionEngine.enabled()) {
                try {
                    return CoreGoalSession.restore(draft, store.getString(GOAL_HISTORY, null), readStrategies(store));
                } catch (ClassCastException invalidHistory) {
                    return CoreGoalSession.restore(draft);
                }
            }
            return CoreGoalSession.restore(draft);
        } catch (RuntimeException unavailable) {
            return CoreGoalSession.empty();
        }
    }

    public static boolean saveGoalSession(Activity activity, CoreGoalSession session) {
        if (!goalSessionAvailable(activity)) return false;
        try {
            var edit = activity.getSharedPreferences(GOAL_STORE, Context.MODE_PRIVATE).edit();
            String encoded = session.save();
            if (encoded == null) edit.remove(GOAL_DRAFT);
            else edit.putString(GOAL_DRAFT, encoded);
            if (GoalDecompositionEngine.enabled()) {
                String history = session.saveHistory();
                if (history == null) edit.remove(GOAL_HISTORY);
                else edit.putString(GOAL_HISTORY, history);
                edit.putString(STRATEGY_HISTORY, session.saveStrategyHistory());
                // A successful explicit build or clear must survive process exit as one write.
                if (session.goalPlan() != null || encoded == null) return edit.commit();
            }
            edit.apply();
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public static boolean canPreviewRevision(CoreGoalSession session) {
        return AdaptivePlanningEngine.enabled() && session.latestPlan() != null;
    }

    public static AdaptivePlanningEngine.Outcome previewGoalRevision(Activity activity,
            AdaptivePlanningEngine.Review review, CoreGoalSession session) {
        return review.preview(session, revisionContext(activity));
    }

    public static AdaptivePlanningEngine.Outcome confirmGoalRevision(Activity activity,
            AdaptivePlanningEngine.Review review, UUID candidate, CoreGoalSession session) {
        return review.confirm(candidate, session, revisionContext(activity));
    }

    public static AdaptivePlanningEngine.Selection selectGoalStrategy(Activity activity,
            AdaptivePlanningEngine.Review review, UUID candidate, StrategyEvaluationEngine.Route route) {
        if (!StrategyEvaluationEngine.enabled() || !goalSessionAvailable(activity)) return null;
        return review.select(candidate, route);
    }

    public static AdaptivePlanningEngine.Outcome confirmGoalRevision(Activity activity,
            AdaptivePlanningEngine.Review review, UUID candidate, UUID selection, CoreGoalSession session) {
        return review.confirm(candidate, selection, session, revisionContext(activity));
    }

    public static Status saveAdaptiveDraft(Activity activity, CoreGoalSession expected, CoreGoalSession next) {
        if (expected.latestPlan() != null && next.goal() != null
                && !expected.latestPlan().equals(next.latestPlan())) return Status.CONFLICT;
        return revisionContext(activity).store(expected, next);
    }

    private static AdaptivePlanningEngine.Context revisionContext(Activity activity) {
        return new AdaptivePlanningEngine.Context() {
            @Override public boolean permitted() {
                return AdaptivePlanningEngine.enabled() && goalSessionAvailable(activity);
            }
            @Override public long elapsed() { return SystemClock.elapsedRealtime(); }
            @Override public ZonedDateTime now() { return ZonedDateTime.now(); }
            @Override public Result read(CoreGoalSession session) {
                return generate(activity, session.departure(), session.minimum());
            }
            @Override public Status verifyStored(CoreGoalSession expected) {
                if (!permitted()) return Status.UNAVAILABLE;
                try {
                    var store = activity.getSharedPreferences(GOAL_STORE, Context.MODE_PRIVATE);
                    return GoalPreferences.read(store).matches(expected)
                            ? Status.ACCEPTED : Status.CONFLICT;
                } catch (RuntimeException unavailable) {
                    return Status.STORAGE_UNAVAILABLE;
                }
            }
            @Override public Status store(CoreGoalSession expected, CoreGoalSession next) {
                if (!permitted()) return Status.UNAVAILABLE;
                try {
                    return replaceAdaptiveState(activity.getSharedPreferences(GOAL_STORE, Context.MODE_PRIVATE),
                            expected, next, this::permitted);
                } catch (RuntimeException unavailable) {
                    return Status.STORAGE_UNAVAILABLE;
                }
            }
        };
    }

    private static synchronized GoalPreferences pendingRecovery(SharedPreferences store) {
        return PENDING_RECOVERY.get(store);
    }

    /** Only the foreground main-thread adapter can publish a new pair of revisions. */
    static synchronized Status replaceAdaptiveState(SharedPreferences store, CoreGoalSession expected,
                                                     CoreGoalSession next, BooleanSupplier permitted) {
        try {
            var before = GoalPreferences.read(store);
            if (!before.matches(expected)) return Status.CONFLICT;
            if (!permitted.getAsBoolean()) return Status.UNAVAILABLE;
            if (PENDING_RECOVERY.containsKey(store) && !recover(store, before)) return Status.STORAGE_UNAVAILABLE;
            if (!permitted.getAsBoolean()) return Status.UNAVAILABLE;
            try {
                if (GoalPreferences.from(next).commit(store)) return Status.ACCEPTED;
            } catch (RuntimeException unavailable) {
                // A throwing editor can also have changed the in-process view.
            }
            recover(store, before);
        } catch (RuntimeException unavailable) {
            return Status.STORAGE_UNAVAILABLE;
        }
        return Status.STORAGE_UNAVAILABLE;
    }

    private static boolean recover(SharedPreferences store, GoalPreferences before) {
        // Keep reading the last accepted pair even if writing it back fails. Only a subsequent
        // explicit write can retry recovery. Preview and screen restoration stay read-only.
        PENDING_RECOVERY.put(store, before);
        try {
            if (!before.commit(store)) return false;
            PENDING_RECOVERY.remove(store);
            return true;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    public static CoreGoalSession requestGoalPlan(Activity activity, CoreGoalSession session) {
        if (!goalSessionAvailable(activity)) return session.suspend();
        return session.requestPlan((departure, minimum) -> generate(activity, departure, minimum),
                SystemClock.elapsedRealtime());
    }

    static Result generate(Activity activity, String departure, String minimum) {
        if (!enabled()) return unavailable();
        return capture(departure, minimum, Clock.systemDefaultZone(),
                () -> mayCapture(activity), () -> CoreBatteryReader.read(activity));
    }

    static Result capture(String departure, String minimum, Clock clock, BooleanSupplier permitted,
                          Supplier<OptionalInt> readBattery) {
        if (!permitted.getAsBoolean()) return unavailable();
        var now = ZonedDateTime.now(clock);
        var request = DeparturePlanner.validate(departure, minimum, now.getZone());
        if (request.error() != null) return new Result(null, request.error());
        if (!permitted.getAsBoolean()) return unavailable();
        var charge = readBattery.get();
        if (!permitted.getAsBoolean()) return unavailable();
        return new Result(DeparturePlanner.plan(request, now, charge), null);
    }

    public static LocalExecutionEngine localExecution(Activity activity) {
        return localExecution(activity, () -> 0);
    }

    public static LocalExecutionEngine localExecution(Activity activity, LongSupplier revision) {
        boolean enabled = LocalExecutionEngine.enabled();
        boolean orchestrated = LocalExecutionEngine.orchestrationEnabled();
        return new LocalExecutionEngine(enabled, orchestrated, LocalExecutionEngine.recoveryEnabled(),
                new LocalExecutionEngine.Context() {
            @Override public boolean androidAvailable() { return mayCapture(activity); }

            @Override public boolean isCurrent(CoreGoalSession expected) {
                var store = activity.getSharedPreferences(GOAL_STORE, Context.MODE_PRIVATE);
                return pendingRecovery(store) == null
                        && expected.latestStrategy() != null && GoalPreferences.read(store).matches(expected);
            }

            @Override public long revision() { return revision.getAsLong(); }
            @Override public long elapsed() { return SystemClock.elapsedRealtime(); }
            @Override public ZonedDateTime now() { return ZonedDateTime.now(); }
            @Override public OptionalInt battery() { return CoreBatteryReader.read(activity); }
        }, enabled ? executionJournal(activity, orchestrated) : null);
    }

    /** History is observational. Opening it does not grant a run or read the battery. */
    public static List<LocalExecutionEngine.Receipt> localExecutionHistory(Activity activity) throws IOException {
        if (!LocalExecutionEngine.enabled() || !mayCapture(activity)) return List.of();
        boolean orchestrated = LocalExecutionEngine.orchestrationEnabled();
        var history = new ArrayList<>(executionJournal(activity, false).readHistory());
        if (orchestrated) history.addAll(executionJournal(activity, true).readHistory());
        return mayCapture(activity) ? List.copyOf(history) : List.of();
    }

    /** Reread canonical evidence only for an explicit save of the same live, still-current plan. */
    public static OutcomeEvaluation.Evaluation experienceEvidence(Activity activity, CoreGoalSession session,
                                                                  OutcomeEvaluation.Criteria criteria) {
        if (!CoreGoalMemory.experienceEnabled() || !mayCapture(activity) || criteria == null) return null;
        try {
            var store = activity.getSharedPreferences(GOAL_STORE, Context.MODE_PRIVATE);
            if (!criteria.matches(session) || pendingRecovery(store) != null
                    || !GoalPreferences.read(store).matches(session)
                    || session.expire(SystemClock.elapsedRealtime(), ZonedDateTime.now()) != session) return null;
            var receipts = executionJournal(activity, true).readHistory();
            var now = ZonedDateTime.now();
            if (!mayCapture(activity) || pendingRecovery(store) != null || !GoalPreferences.read(store).matches(session)
                    || session.expire(SystemClock.elapsedRealtime(), now) != session) return null;
            for (var receipt : receipts) {
                if (!receipt.sessionId().equals(criteria.sessionId())) continue;
                var evaluation = OutcomeEvaluation.evaluate(criteria, receipt, now.toInstant(), false);
                return evaluation != null && evaluation.saveable() ? evaluation : null;
            }
        } catch (IOException | RuntimeException unavailable) {
            // A failed read supplies no evidence for a new saved case.
        }
        return null;
    }

    public record RecoveryHistory(List<LocalExecutionEngine.Receipt> entries, boolean activeUnavailable,
                                  boolean legacyUnavailable) {}

    public static RecoveryHistory localRecoveryHistory(Activity activity) {
        if (!LocalExecutionEngine.recoveryEnabled() || !mayCapture(activity)) {
            return new RecoveryHistory(List.of(), false, false);
        }
        var legacy = readHistory(activity, false);
        var active = readHistory(activity, true);
        if (!mayCapture(activity)) return new RecoveryHistory(List.of(), false, false);
        var entries = new ArrayList<LocalExecutionEngine.Receipt>();
        if (legacy != null) entries.addAll(legacy);
        if (active != null) entries.addAll(active);
        return new RecoveryHistory(List.copyOf(entries), active == null, legacy == null);
    }

    private static List<LocalExecutionEngine.Receipt> readHistory(Activity activity, boolean orchestrated) {
        try {
            return executionJournal(activity, orchestrated).readHistory();
        } catch (IOException | RuntimeException unavailable) {
            return null;
        }
    }

    private static LocalExecutionJournal executionJournal(Activity activity, boolean orchestrated) {
        var path = activity.getNoBackupFilesDir().toPath().resolve(
                orchestrated ? "predeparture-v2.bin" : "predeparture-v1.bin");
        return new LocalExecutionJournal(path, orchestrated);
    }

    static boolean mayCapture(Activity activity) {
        if (Looper.myLooper() != Looper.getMainLooper() || !(activity instanceof LifecycleOwner owner)) return false;
        try {
            if (activity.isFinishing() || activity.isDestroyed() || !activity.hasWindowFocus()
                    || owner.getLifecycle().getCurrentState() != Lifecycle.State.RESUMED
                    || DeviceActions.locked(activity)) return false;
            var power = activity.getSystemService(PowerManager.class);
            return power != null && power.isInteractive();
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private static Result unavailable() { return new Result(null, DeparturePlanner.InputError.UNAVAILABLE); }
}
