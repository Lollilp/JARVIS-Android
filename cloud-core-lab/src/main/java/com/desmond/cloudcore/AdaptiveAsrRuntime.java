package com.desmond.cloudcore;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;

/** Native handles, operations and idle eviction all belong to the same worker. */
final class AdaptiveAsrRuntime {
    static final long IDLE_MS = 45_000;
    enum State { UNLOADED, LOADING, READY, DECODING, IDLE, RELEASING, FAILED, SUSPENDED }
    enum Release { IDLE_TIMEOUT, MODE_CHANGED, BACKGROUND, SCREEN_OFF, MEMORY, CANCELLED, TECHNICAL, RESOURCE_LIMIT, RESET, DESTROYED }
    enum Outcome { ZIPFORMER, VOSK_FALLBACK, FAILED, CANCELLED, RESOURCE_LIMIT }

    interface Factory { DualAsr.Session open(BooleanSupplier stopped) throws Exception; }
    record Result(String text, Outcome outcome) {
        @Override public String toString() { return "AdaptiveAsrResult[" + outcome + "]"; }
    }
    record Snapshot(State state, long openAttempts, long loads, long loadFailures, long decodeFailures, long preloadLoads,
                    long recognitions, long reuses, long reuseGapMsTotal, long residentMsTotal, long residentMsMax,
                    long loadMsTotal, Map<Release, Long> releases, Map<Release, Long> signals) {}

    private final ScheduledExecutorService queue;
    private final LongSupplier clock;
    private final Factory factory;
    private final Runnable changed;
    private final EnumMap<Release, Long> releases = new EnumMap<>(Release.class);
    private final EnumMap<Release, Long> signals = new EnumMap<>(Release.class);
    private DualAsr.Session model;
    private ScheduledFuture<?> eviction;
    private boolean failed, suspended, uncertainRelease;
    private long opened, previousUse = -1;
    private long openAttempts, loads, loadFailures, decodeFailures, preloadLoads, recognitions, reuses;
    private long reuseGapMsTotal, residentMsTotal, residentMsMax, loadMsTotal;
    private volatile Snapshot snapshot = build(State.UNLOADED);

    AdaptiveAsrRuntime(ScheduledExecutorService queue, LongSupplier clock, Factory factory, Runnable changed) {
        this.queue = queue;
        this.clock = clock;
        this.factory = factory;
        this.changed = changed;
    }

    Snapshot snapshot() { return snapshot; }

    void preload(BooleanSupplier stopped, BooleanSupplier limited, boolean retry) {
        if (stopped.getAsBoolean() || limited.getAsBoolean()) return;
        if (retry && !uncertainRelease) {
            failed = false;
            suspended = false;
        }
        if (ensureLoaded(stopped, limited, true)) park();
    }

    Result decode(PcmClip pcm, TrialRunner.Local fallback, BooleanSupplier stopped, BooleanSupplier limited) {
        if (stopped.getAsBoolean()) return outcome(Outcome.CANCELLED);
        if (limited.getAsBoolean()) return resourceLimit();
        if (!ensureLoaded(stopped, limited, false)) return recover(pcm, fallback, stopped, limited);

        cancelEviction();
        long began = clock.getAsLong();
        publish(State.DECODING);
        String text;
        try {
            text = java.util.Objects.requireNonNull(model.decode(pcm, () -> stopped.getAsBoolean() || limited.getAsBoolean()));
        } catch (OutOfMemoryError memory) {
            release(Release.MEMORY);
            return outcome(Outcome.RESOURCE_LIMIT);
        } catch (Exception | LinkageError technical) {
            if (stopped.getAsBoolean()) return cancelled();
            if (limited.getAsBoolean()) return resourceLimit();
            decodeFailures++;
            failed = true;
            release(Release.TECHNICAL);
            return recover(pcm, fallback, stopped, limited);
        }
        if (stopped.getAsBoolean()) return cancelled();
        if (limited.getAsBoolean()) return resourceLimit();

        if (previousUse >= 0) {
            reuses++;
            reuseGapMsTotal += Math.max(0, began - previousUse);
        }
        recognitions++;
        previousUse = clock.getAsLong();
        park();
        return new Result(text, Outcome.ZIPFORMER);
    }

    void release(Release reason) {
        cancelEviction();
        signals.merge(reason, 1L, Long::sum);
        if (reason == Release.MEMORY) suspended = true;
        if ((reason == Release.MODE_CHANGED || reason == Release.RESET) && !uncertainRelease) {
            failed = suspended = false;
        }
        if (model != null) {
            publish(State.RELEASING);
            boolean released = false;
            try {
                model.close();
                released = true;
            } catch (RuntimeException | LinkageError closeFailure) {
                uncertainRelease = suspended = true;
            } finally {
                model = null;
                previousUse = -1;
                long residency = Math.max(0, clock.getAsLong() - opened);
                residentMsTotal += residency;
                residentMsMax = Math.max(residentMsMax, residency);
                if (released) releases.merge(reason, 1L, Long::sum);
            }
        }
        publish(suspended ? State.SUSPENDED : failed ? State.FAILED : State.UNLOADED);
    }

    void reset() {
        release(Release.RESET);
        openAttempts = loads = loadFailures = decodeFailures = preloadLoads = recognitions = reuses = 0;
        reuseGapMsTotal = residentMsTotal = residentMsMax = loadMsTotal = 0;
        releases.clear();
        signals.clear();
        publish(suspended ? State.SUSPENDED : State.UNLOADED);
    }

    private boolean ensureLoaded(BooleanSupplier stopped, BooleanSupplier limited, boolean preloading) {
        if (model != null) return true;
        if (failed || suspended || stopped.getAsBoolean() || limited.getAsBoolean()) return false;
        openAttempts++;
        long start = clock.getAsLong();
        publish(State.LOADING);
        try {
            model = factory.open(() -> stopped.getAsBoolean() || limited.getAsBoolean());
        } catch (OutOfMemoryError memory) {
            release(Release.MEMORY);
            return false;
        } catch (Exception | LinkageError technical) {
            if (!stopped.getAsBoolean() && !limited.getAsBoolean()) {
                loadFailures++;
                failed = true;
            }
            publish(failed ? State.FAILED : State.UNLOADED);
            return false;
        }
        opened = clock.getAsLong();
        loads++;
        if (preloading) preloadLoads++;
        loadMsTotal += opened - start;
        if (stopped.getAsBoolean()) {
            release(Release.CANCELLED);
            return false;
        }
        if (limited.getAsBoolean()) {
            release(Release.RESOURCE_LIMIT);
            return false;
        }
        publish(State.READY);
        return true;
    }

    private Result recover(PcmClip pcm, TrialRunner.Local fallback, BooleanSupplier stopped, BooleanSupplier limited) {
        if (stopped.getAsBoolean()) return outcome(Outcome.CANCELLED);
        if (suspended || limited.getAsBoolean()) return outcome(Outcome.RESOURCE_LIMIT);
        if (!failed) return outcome(Outcome.FAILED);
        try {
            String text = fallback.recognize(pcm);
            if (stopped.getAsBoolean()) return outcome(Outcome.CANCELLED);
            if (limited.getAsBoolean()) return outcome(Outcome.RESOURCE_LIMIT);
            return new Result(text, Outcome.VOSK_FALLBACK);
        } catch (OutOfMemoryError memory) {
            release(Release.MEMORY);
            return outcome(Outcome.RESOURCE_LIMIT);
        } catch (Exception | LinkageError technical) {
            return outcome(stopped.getAsBoolean() ? Outcome.CANCELLED : Outcome.FAILED);
        }
    }

    private Result cancelled() {
        release(Release.CANCELLED);
        return outcome(Outcome.CANCELLED);
    }

    private Result resourceLimit() {
        release(Release.RESOURCE_LIMIT);
        return outcome(Outcome.RESOURCE_LIMIT);
    }

    private void park() {
        cancelEviction();
        publish(State.IDLE);
        try {
            eviction = queue.schedule(() -> release(Release.IDLE_TIMEOUT), IDLE_MS, TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException shuttingDown) {
            release(Release.DESTROYED);
        }
    }

    private void cancelEviction() {
        if (eviction != null) {
            eviction.cancel(false);
            eviction = null;
        }
    }

    private Snapshot build(State state) {
        return new Snapshot(state, openAttempts, loads, loadFailures, decodeFailures, preloadLoads, recognitions, reuses,
                reuseGapMsTotal, residentMsTotal, residentMsMax, loadMsTotal, Map.copyOf(releases), Map.copyOf(signals));
    }

    private void publish(State state) {
        snapshot = build(state);
        changed.run();
    }

    private static Result outcome(Outcome outcome) { return new Result(null, outcome); }
}
