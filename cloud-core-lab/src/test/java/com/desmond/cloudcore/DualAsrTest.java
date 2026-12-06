package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;

public class DualAsrTest {
    private static final class Monitor implements DualAsr.Monitor {
        boolean hot;
        @Override public boolean tooHot() { return hot; }
        @Override public DualAsr.Measurement start() {
            return new DualAsr.Measurement() {
                @Override public void sample() {}
                @Override public DualAsr.Load finish() { return new DualAsr.Load(12, 40, 65, 0, 2, 6); }
            };
        }
    }

    @Test public void serialAlternationUsesIdenticalPcmAndNeverSelectsTheWarmResult() {
        for (boolean reverse : List.of(false, true)) {
            byte[] bytes = new byte[PcmClip.MIN_BYTES];
            bytes[0] = 77;
            var clip = new PcmClip(bytes, bytes.length);
            var active = new AtomicBoolean();
            var time = new AtomicLong();
            var order = new ArrayList<DualAsr.Engine>();
            var progress = new ArrayList<Integer>();
            var scenario = LabScore.Scenario.INBOX;
            var comparison = DualAsr.run(clip, reverse, scenario, EngineTestLibrary.ENGINE, 85, (engine, stopped) -> {
                assertTrue(active.compareAndSet(false, true));
                order.add(engine);
                time.addAndGet(51);
                return new DualAsr.Session() {
                    private int passes;

                    @Override public String decode(PcmClip same, java.util.function.BooleanSupplier cancelled) {
                        assertSame(clip, same);
                        assertEquals(77, same.sample(0));
                        time.addAndGet(passes == 0 ? 17 : 8);
                        return passes++ == 0 && engine == DualAsr.Engine.ZIPFORMER
                                ? "джарвис без сообщений" : "джарвис сообщения";
                    }

                    @Override public void close() { assertTrue(active.compareAndSet(true, false)); }
                };
            }, new Monitor(), time::get, () -> false, progress::add);
            assertFalse(active.get());
            assertEquals(0, bytes[0]);
            assertEquals(DualAsr.End.COMPLETE, comparison.end());
            assertEquals(reverse ? List.of(DualAsr.Engine.ZIPFORMER, DualAsr.Engine.VOSK)
                    : List.of(DualAsr.Engine.VOSK, DualAsr.Engine.ZIPFORMER), order);
            assertEquals(List.of(5, 20, 35, 55, 70, 85, 100), progress);
            for (int i = 0; i < 2; i++) {
                var item = comparison.results().get(i);
                assertEquals(i + 1, item.timing().order());
                assertEquals(51, item.timing().openMs());
                assertEquals(17, item.timing().firstMs());
                assertEquals(8, item.timing().warmMs());
                assertEquals(65, item.timing().load().pssPeakKb());
                if (item.row().lane() == VoiceExperiment.Lane.DUAL_ZIPFORMER) {
                    assertEquals(HybridIntelligenceRouter.Disposition.REJECT, item.row().hybrid().disposition());
                    assertEquals(IntentEngine.Reason.NEGATION, item.row().hybrid().detail());
                }
            }
        }
    }

    @Test public void pairedCategoryAffectsOnlyScoringAndNamedSafetyStillApplies() {
        for (String transcript : List.of("дарвис сообщения", "джарвис сообщения или заряд батареи", "джарвис не покажи дату")) {
            var first = compare(LabScore.Scenario.INBOX, transcript);
            var second = compare(LabScore.Scenario.NEGATION, transcript);
            for (int lane = 0; lane < 2; lane++) {
                assertEquals(first.results().get(lane).row().hybrid(), second.results().get(lane).row().hybrid());
                assertEquals(HybridIntelligenceRouter.Disposition.REJECT, first.results().get(lane).row().hybrid().disposition());
            }
        }
        var first = compare(LabScore.Scenario.INBOX, "джарвис сообщения").results().get(0);
        var other = compare(LabScore.Scenario.NEGATION, "джарвис сообщения").results().get(0);
        assertEquals(first.row().hybrid(), other.row().hybrid());
        var baseline = new DualAsrMetrics();
        var negative = new DualAsrMetrics();
        baseline.add(LabScore.Scenario.INBOX, first);
        negative.add(LabScore.Scenario.NEGATION, other);
        assertEquals(1, baseline.correct);
        assertEquals(0, negative.correct);
        assertEquals(1, negative.guardTrials);
        assertEquals(0, negative.guardRejected);
    }

    @Test public void severeHeatStopsBeforeOpeningAndCancellationAndBudgetStopBetweenStages() {
        var monitor = new Monitor();
        monitor.hot = true;
        var skipped = DualAsr.run(clip(), false, LabScore.Scenario.INBOX, EngineTestLibrary.ENGINE, 85,
                (engine, stopped) -> { throw new AssertionError("Should not open a model"); },
                monitor, () -> 0L, () -> false, ignored -> {});
        assertEquals(DualAsr.End.THERMAL_LIMIT, skipped.end());
        for (var expected : List.of(DualAsr.End.CANCELLED, DualAsr.End.TIME_LIMIT, DualAsr.End.THERMAL_LIMIT)) {
            monitor.hot = false;
            var cancel = new AtomicBoolean();
            var time = new AtomicLong();
            var closed = new AtomicBoolean();
            var comparison = DualAsr.run(clip(), false, LabScore.Scenario.INBOX, EngineTestLibrary.ENGINE, 85,
                    (engine, stopped) -> {
                        assertEquals(DualAsr.Engine.VOSK, engine);
                        return new DualAsr.Session() {
                            @Override public String decode(PcmClip pcm, java.util.function.BooleanSupplier cancelled) {
                                if (expected == DualAsr.End.CANCELLED) cancel.set(true);
                                if (expected == DualAsr.End.TIME_LIMIT) time.set(DualAsr.LIMIT_MS);
                                if (expected == DualAsr.End.THERMAL_LIMIT) monitor.hot = true;
                                assertTrue(cancelled.getAsBoolean());
                                return "джарвис сообщения";
                            }
                            @Override public void close() { closed.set(true); }
                        };
                    }, monitor, time::get, cancel::get, ignored -> {});
            assertTrue(closed.get());
            assertEquals(expected, comparison.end());
            if (expected == DualAsr.End.CANCELLED) assertTrue(comparison.results().isEmpty());
            else assertEquals(TrialRunner.Error.LOCAL, comparison.results().get(0).row().result().error());
        }
    }

    private static DualAsr.Comparison compare(LabScore.Scenario scenario, String response) {
        return DualAsr.run(clip(), false, scenario, EngineTestLibrary.ENGINE, 85,
                (engine, stopped) -> new DualAsr.Session() {
                    @Override public String decode(PcmClip pcm, java.util.function.BooleanSupplier cancelled) { return response; }
                    @Override public void close() {}
                }, new Monitor(), () -> 0L, () -> false, ignored -> {});
    }

    private static PcmClip clip() { return new PcmClip(new byte[PcmClip.MIN_BYTES], PcmClip.MIN_BYTES); }
}
