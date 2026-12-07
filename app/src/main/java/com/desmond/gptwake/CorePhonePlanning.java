package com.desmond.gptwake;

import android.app.Activity;
import android.os.Looper;
import android.os.PowerManager;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.OptionalInt;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** UI-only entry point for one local snapshot. No scheduler, storage or executor. */
public final class CorePhonePlanning {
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

    private static boolean mayCapture(Activity activity) {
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
