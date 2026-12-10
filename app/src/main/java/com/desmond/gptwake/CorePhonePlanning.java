package com.desmond.gptwake;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.OptionalInt;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** UI-only access to local planning snapshots and the optional saved goal draft. */
public final class CorePhonePlanning {
    private static final String GOAL_STORE = "core_goal_session";
    private static final String GOAL_DRAFT = "draft";
    private static final String GOAL_HISTORY = "plan_history_v1";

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
            String draft = store.getString(GOAL_DRAFT, null);
            if (GoalDecompositionEngine.enabled()) {
                try {
                    return CoreGoalSession.restore(draft, store.getString(GOAL_HISTORY, null));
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
                // A successful explicit build or clear must survive process exit as one write.
                if (session.goalPlan() != null || encoded == null) return edit.commit();
            }
            edit.apply();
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
