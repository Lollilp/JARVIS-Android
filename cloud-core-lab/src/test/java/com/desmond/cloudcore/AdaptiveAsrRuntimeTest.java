package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.After;
import org.junit.Test;

public class AdaptiveAsrRuntimeTest {
    private static final class Queue extends ScheduledThreadPoolExecutor {
        private Runnable pending;
        private ScheduledFuture<?> pendingFuture;
        private long requestedDelayMs;

        Queue() { super(1); }

        @Override public ScheduledFuture<?> schedule(Runnable command, long delay, TimeUnit unit) {
            requestedDelayMs = unit.toMillis(delay);
            pending = command;
            pendingFuture = super.schedule(() -> {}, 1, TimeUnit.DAYS);
            return pendingFuture;
        }

        void idle() {
            assertFalse(pendingFuture.isCancelled());
            pending.run();
        }
    }

    private final Queue queue = new Queue();
    private final AtomicLong clock = new AtomicLong();
    private final AtomicInteger closes = new AtomicInteger();
    private final AtomicInteger fallbacks = new AtomicInteger();
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final AtomicBoolean limited = new AtomicBoolean();

    @After public void shutdown() { queue.shutdownNow(); }

    @Test public void preloadReusesOneHandleAndEvictsItOnceAfterIdle() {
        var transitions = new ArrayList<AdaptiveAsrRuntime.State>();
        var ref = new java.util.concurrent.atomic.AtomicReference<AdaptiveAsrRuntime>();
        var runtime = new AdaptiveAsrRuntime(queue, clock::get, stopped -> session("джарвис сообщения"),
                () -> transitions.add(ref.get().snapshot().state()));
        ref.set(runtime);
        runtime.preload(cancelled::get, limited::get, false);
        assertEquals(AdaptiveAsrRuntime.State.IDLE, runtime.snapshot().state());
        assertEquals(AdaptiveAsrRuntime.Outcome.ZIPFORMER, decode(runtime).outcome());
        var oldEviction = queue.pendingFuture;
        clock.set(2000);
        assertEquals(AdaptiveAsrRuntime.Outcome.ZIPFORMER, decode(runtime).outcome());
        assertTrue(oldEviction.isCancelled());
        assertEquals(AdaptiveAsrRuntime.IDLE_MS, queue.requestedDelayMs);
        assertEquals(1, runtime.snapshot().loads());
        assertEquals(1, runtime.snapshot().preloadLoads());
        assertEquals(1, runtime.snapshot().reuses());
        assertEquals(2000, runtime.snapshot().reuseGapMsTotal());
        assertEquals(0, fallbacks.get());
        clock.set(47_000);
        queue.idle();
        runtime.release(AdaptiveAsrRuntime.Release.BACKGROUND);
        assertEquals(1, closes.get());
        assertEquals(47_000, runtime.snapshot().residentMsTotal());
        assertEquals(1L, runtime.snapshot().releases().get(AdaptiveAsrRuntime.Release.IDLE_TIMEOUT).longValue());
        assertEquals(List.of(AdaptiveAsrRuntime.State.LOADING, AdaptiveAsrRuntime.State.READY,
                AdaptiveAsrRuntime.State.IDLE, AdaptiveAsrRuntime.State.DECODING, AdaptiveAsrRuntime.State.IDLE,
                AdaptiveAsrRuntime.State.DECODING, AdaptiveAsrRuntime.State.IDLE, AdaptiveAsrRuntime.State.RELEASING,
                AdaptiveAsrRuntime.State.UNLOADED, AdaptiveAsrRuntime.State.UNLOADED), transitions);
    }

    @Test public void emptyAndRejectedTextDoNotEnableFallback() {
        var replies = new java.util.ArrayDeque<>(List.of("", "дарвис сообщения", "джарвис без сообщений"));
        var runtime = new AdaptiveAsrRuntime(queue, clock::get, stopped -> new DualAsr.Session() {
            @Override public String decode(PcmClip sample, java.util.function.BooleanSupplier stop) { return replies.remove(); }
            @Override public void close() { closes.incrementAndGet(); }
        }, () -> {});
        for (int i = 0; i < 3; i++) {
            var recognized = decode(runtime);
            assertEquals(AdaptiveAsrRuntime.Outcome.ZIPFORMER, recognized.outcome());
            var guard = HybridIntelligenceRouter.standalone(EngineTestLibrary.ENGINE.evaluate(recognized.text(), 85));
            assertEquals(HybridIntelligenceRouter.Disposition.REJECT, guard.disposition());
        }
        assertEquals(0, fallbacks.get());
    }

    @Test public void technicalFaultClosesModelBeforeFallbackAndAnExplicitRetryRestoresIt() {
        var runtime = new AdaptiveAsrRuntime(queue, clock::get, stopped -> {
            if (closes.get() > 0) return session("джарвис который час");
            return new DualAsr.Session() {
                @Override public String decode(PcmClip sample, java.util.function.BooleanSupplier stop) throws IOException {
                    throw new IOException("simulated");
                }
                @Override public void close() { closes.incrementAndGet(); }
            };
        }, () -> {});
        assertEquals(AdaptiveAsrRuntime.Outcome.VOSK_FALLBACK, decode(runtime).outcome());
        assertEquals(1, fallbacks.get());
        assertEquals(1, closes.get());
        assertEquals(1, runtime.snapshot().decodeFailures());
        assertEquals(AdaptiveAsrRuntime.State.FAILED, runtime.snapshot().state());
        assertEquals(AdaptiveAsrRuntime.Outcome.VOSK_FALLBACK, decode(runtime).outcome());
        assertEquals(1, runtime.snapshot().openAttempts());
        runtime.preload(cancelled::get, limited::get, true);
        assertEquals(AdaptiveAsrRuntime.Outcome.ZIPFORMER, decode(runtime).outcome());
        assertEquals(2, runtime.snapshot().loads());
    }

    @Test public void lateLoadAndLateDecodeAreDiscardedAndMemorySuspendsWithoutFallback() {
        var lateLoad = new AdaptiveAsrRuntime(queue, clock::get, stopped -> {
            cancelled.set(true);
            return session("джарвис сообщения");
        }, () -> {});
        assertEquals(AdaptiveAsrRuntime.Outcome.CANCELLED, decode(lateLoad).outcome());
        assertEquals(1, closes.get());
        cancelled.set(false);
        var lateDecode = new AdaptiveAsrRuntime(queue, clock::get, stopped -> new DualAsr.Session() {
            @Override public String decode(PcmClip sample, java.util.function.BooleanSupplier stop) {
                cancelled.set(true);
                return "джарвис сообщения";
            }
            @Override public void close() { closes.incrementAndGet(); }
        }, () -> {});
        assertEquals(AdaptiveAsrRuntime.Outcome.CANCELLED, decode(lateDecode).outcome());
        assertEquals(2, closes.get());
        assertEquals(0, lateDecode.snapshot().recognitions());
        cancelled.set(false);
        lateDecode.release(AdaptiveAsrRuntime.Release.MEMORY);
        assertEquals(AdaptiveAsrRuntime.State.SUSPENDED, lateDecode.snapshot().state());
        assertEquals(AdaptiveAsrRuntime.Outcome.RESOURCE_LIMIT, decode(lateDecode).outcome());
        assertEquals(1, lateDecode.snapshot().openAttempts());
        assertEquals(0, fallbacks.get());
    }

    @Test public void failedPreloadIsNotAutomaticallyRepeatedAndUncertainReleaseBlocksBothPaths() {
        var openFailures = new AdaptiveAsrRuntime(queue, clock::get, stopped -> { throw new LinkageError("test"); }, () -> {});
        openFailures.preload(cancelled::get, limited::get, false);
        assertEquals(AdaptiveAsrRuntime.Outcome.VOSK_FALLBACK, decode(openFailures).outcome());
        assertEquals(1, openFailures.snapshot().openAttempts());
        assertEquals(1, openFailures.snapshot().loadFailures());

        var uncertain = new AdaptiveAsrRuntime(queue, clock::get, stopped -> new DualAsr.Session() {
            @Override public String decode(PcmClip sample, java.util.function.BooleanSupplier stop) throws IOException {
                throw new IOException("test");
            }
            @Override public void close() { throw new LinkageError("test"); }
        }, () -> {});
        assertEquals(AdaptiveAsrRuntime.Outcome.RESOURCE_LIMIT, decode(uncertain).outcome());
        uncertain.preload(cancelled::get, limited::get, true);
        assertEquals(AdaptiveAsrRuntime.State.SUSPENDED, uncertain.snapshot().state());
        assertEquals(1, uncertain.snapshot().openAttempts());
        assertEquals(1, fallbacks.get());
    }

    private AdaptiveAsrRuntime.Result decode(AdaptiveAsrRuntime runtime) {
        try (var sample = new PcmClip(new byte[PcmClip.MIN_BYTES], PcmClip.MIN_BYTES)) {
            return runtime.decode(sample, ignored -> {
                assertNotEquals(AdaptiveAsrRuntime.State.DECODING, runtime.snapshot().state());
                fallbacks.incrementAndGet();
                return "джарвис сообщения";
            }, cancelled::get, limited::get);
        }
    }

    private DualAsr.Session session(String text) {
        return new DualAsr.Session() {
            @Override public String decode(PcmClip sample, java.util.function.BooleanSupplier stop) {
                assertFalse(stop.getAsBoolean());
                return text;
            }
            @Override public void close() { closes.incrementAndGet(); }
        };
    }
}
