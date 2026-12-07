package com.desmond.gptwake;

import android.app.Activity;
import android.os.SystemClock;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.OptionalInt;
import java.util.function.IntFunction;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

/** One interactive request for a five-minute charge recheck. No voice or background entry point. */
public final class CoreConfirmedAction {
    public static final int TIMER_MINUTES = 5;
    public static final int MINIMUM_REMAINING_MINUTES = TIMER_MINUTES + DeparturePlanner.REVIEW_MINUTES;
    static final int TIMER_SECONDS = TIMER_MINUTES * 60;
    static final long TTL_MS = 45_000;
    private static final Duration MINIMUM_REMAINING = Duration.ofMinutes(MINIMUM_REMAINING_MINUTES);

    public enum Outcome {
        READY, SENT, DISABLED, INELIGIBLE, TOO_LATE, EXPIRED, STALE, REGENERATE, CANCELLED,
        UI_UNAVAILABLE, LISTENING_REQUIRED, COMMUNICATION, COMMUNICATION_UNAVAILABLE, TIMER_DISABLED, PERMISSION,
        CLOCK_UNAVAILABLE, DUPLICATE, FAILED
    }

    record Scope(Object listeningSession, long communicationEpoch) {}

    record Readiness(Outcome outcome, Scope scope) {
        static Readiness blocked(Outcome outcome) { return new Readiness(outcome, null); }
        static Readiness ready(Object listeningSession, long communicationEpoch) {
            return new Readiness(Outcome.READY, new Scope(listeningSession, communicationEpoch));
        }
    }

    public static final class Proposal {
        private final DeparturePlanner.Plan plan;
        private final Scope scope;
        private final long expiresAt;

        private Proposal(DeparturePlanner.Plan plan, Scope scope, long expiresAt) {
            this.plan = plan;
            this.scope = scope;
            this.expiresAt = expiresAt;
        }
    }

    public record Offer(Outcome outcome, Proposal proposal) {}

    private final Clock wallClock;
    private final LongSupplier elapsedMs;
    private final Supplier<Readiness> readiness;
    private final Supplier<OptionalInt> readBattery;
    private final IntFunction<MediaTimeControl.Result> sendTimer;
    private DeparturePlanner.Plan currentPlan;
    private Proposal pending;
    private boolean dispatched;

    public CoreConfirmedAction(Activity activity) {
        this(Clock.systemUTC(), SystemClock::elapsedRealtime, () -> readiness(activity),
                () -> CoreBatteryReader.read(activity), seconds -> MediaTimeControl.timer(activity, seconds));
    }

    CoreConfirmedAction(Clock wallClock, LongSupplier elapsedMs, Supplier<Readiness> readiness,
                        Supplier<OptionalInt> readBattery, IntFunction<MediaTimeControl.Result> sendTimer) {
        this.wallClock = wallClock;
        this.elapsedMs = elapsedMs;
        this.readiness = readiness;
        this.readBattery = readBattery;
        this.sendTimer = sendTimer;
    }

    public static boolean enabled() {
        return BuildConfig.CORE_CONFIRMED_ACTION && CorePhonePlanning.enabled();
    }

    public static boolean canOffer(DeparturePlanner.Plan plan) {
        return plan != null && plan.observedCharge().isPresent()
                && plan.observedCharge().getAsInt() < plan.minimum()
                && hasTime(plan, plan.capturedAt().toInstant());
    }

    public synchronized boolean canRequest(DeparturePlanner.Plan plan) {
        return plan == currentPlan && !dispatched && canOffer(plan);
    }

    /** Called by the card only after an explicit plan edit, regeneration or discard. */
    public synchronized void replacePlan(DeparturePlanner.Plan plan) {
        pending = null;
        if (currentPlan != plan) {
            currentPlan = plan;
            dispatched = false;
        }
    }

    public synchronized Offer propose(DeparturePlanner.Plan plan) {
        if (plan != currentPlan || dispatched || pending != null) return new Offer(Outcome.STALE, null);
        if (!canOffer(plan)) return new Offer(Outcome.INELIGIBLE, null);
        if (!hasTime(plan, wallClock.instant())) return new Offer(Outcome.TOO_LATE, null);
        try {
            Readiness now = readiness.get();
            if (now.outcome() != Outcome.READY) return new Offer(now.outcome(), null);
            pending = new Proposal(plan, now.scope(), elapsedMs.getAsLong() + TTL_MS);
            return new Offer(Outcome.READY, pending);
        } catch (RuntimeException unavailable) {
            return new Offer(Outcome.FAILED, null);
        }
    }

    public synchronized boolean cancel(Proposal proposal) {
        if (proposal == null || pending != proposal) return false;
        pending = null;
        return true;
    }

    public long remainingMs(Proposal proposal) {
        return Math.max(0, proposal.expiresAt - elapsedMs.getAsLong());
    }

    public synchronized boolean expire(Proposal proposal) {
        return remainingMs(proposal) == 0 && cancel(proposal);
    }

    public synchronized Outcome confirm(Proposal proposal) {
        if (!cancel(proposal) || proposal.plan != currentPlan || dispatched) return Outcome.STALE;
        try {
            Outcome check = validate(proposal);
            if (check != Outcome.READY) return check;
            if (!proposal.plan.observedCharge().equals(readBattery.get())) return Outcome.REGENERATE;
            check = validate(proposal);
            if (check != Outcome.READY) return check;
            dispatched = true;
            return switch (sendTimer.apply(TIMER_SECONDS)) {
                case REQUESTED -> Outcome.SENT;
                case LOCKED -> Outcome.UI_UNAVAILABLE;
                case PERMISSION -> Outcome.PERMISSION;
                case UNAVAILABLE -> Outcome.CLOCK_UNAVAILABLE;
                case DUPLICATE -> Outcome.DUPLICATE;
                case FAILED -> Outcome.FAILED;
            };
        } catch (RuntimeException unavailable) {
            return Outcome.FAILED;
        }
    }

    private Outcome validate(Proposal proposal) {
        if (proposal.plan != currentPlan || dispatched || pending != null) return Outcome.STALE;
        if (remainingMs(proposal) == 0) return Outcome.EXPIRED;
        if (!hasTime(proposal.plan, wallClock.instant())) return Outcome.TOO_LATE;
        Readiness now = readiness.get();
        if (now.outcome() != Outcome.READY) return now.outcome();
        if (now.scope().listeningSession() != proposal.scope.listeningSession()) return Outcome.STALE;
        if (now.scope().communicationEpoch() != proposal.scope.communicationEpoch()) return Outcome.COMMUNICATION;
        if (remainingMs(proposal) == 0) return Outcome.EXPIRED;
        return hasTime(proposal.plan, wallClock.instant()) ? Outcome.READY : Outcome.TOO_LATE;
    }

    private static boolean hasTime(DeparturePlanner.Plan plan, Instant now) {
        return !now.isBefore(plan.capturedAt().toInstant())
                && Duration.between(now, plan.departure().toInstant()).compareTo(MINIMUM_REMAINING) >= 0;
    }

    private static Readiness readiness(Activity activity) {
        if (!enabled()) return Readiness.blocked(Outcome.DISABLED);
        if (!CorePhonePlanning.mayCapture(activity)) return Readiness.blocked(Outcome.UI_UNAVAILABLE);
        WakeController controller = WakeService.controller();
        if (controller == null || controller.isStopped() || !WakeService.isForegroundNow()
                || !Prefs.listeningEnabled(activity)) return Readiness.blocked(Outcome.LISTENING_REQUIRED);
        Object listeningSession = controller.confirmedActionListeningSession();
        long epoch = AudioStateMonitor.confirmedActionCommunicationEpoch();
        if (epoch < 0) return Readiness.blocked(Outcome.COMMUNICATION_UNAVAILABLE);
        var audio = AudioStateMonitor.confirmedActionAudio(activity);
        if (audio == AudioStateMonitor.ConfirmedActionAudio.COMMUNICATING
                || epoch != AudioStateMonitor.confirmedActionCommunicationEpoch()) {
            return Readiness.blocked(Outcome.COMMUNICATION);
        }
        if (audio != AudioStateMonitor.ConfirmedActionAudio.CLEAR) {
            return Readiness.blocked(Outcome.COMMUNICATION_UNAVAILABLE);
        }
        if (!MediaTimeControl.timerEnabled(activity)) return Readiness.blocked(Outcome.TIMER_DISABLED);
        if (!DirectAppLaunch.hasPermission(activity)) return Readiness.blocked(Outcome.PERMISSION);
        if (!CorePhonePlanning.mayCapture(activity)) return Readiness.blocked(Outcome.UI_UNAVAILABLE);
        if (listeningSession == null || controller != WakeService.controller() || controller.isStopped()
                || listeningSession != controller.confirmedActionListeningSession()
                || !WakeService.isForegroundNow() || !Prefs.listeningEnabled(activity)) {
            return Readiness.blocked(Outcome.LISTENING_REQUIRED);
        }
        if (epoch != AudioStateMonitor.confirmedActionCommunicationEpoch()) {
            return Readiness.blocked(Outcome.COMMUNICATION);
        }
        return Readiness.ready(listeningSession, epoch);
    }
}
