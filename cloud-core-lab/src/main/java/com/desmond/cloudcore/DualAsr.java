package com.desmond.cloudcore;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import java.util.function.LongSupplier;

/** Owns one PCM clip and one model at a time. The first decode is the scored result. */
final class DualAsr {
    static final long LIMIT_MS = 30_000;
    enum Engine {
        VOSK(VoiceExperiment.Lane.DUAL_VOSK), ZIPFORMER(VoiceExperiment.Lane.DUAL_ZIPFORMER);
        final VoiceExperiment.Lane lane;
        Engine(VoiceExperiment.Lane lane) { this.lane = lane; }
    }
    enum End { COMPLETE, CANCELLED, THERMAL_LIMIT, TIME_LIMIT, FAILED }

    interface Session extends AutoCloseable {
        String decode(PcmClip clip, BooleanSupplier stopped) throws Exception;
        @Override void close();
    }

    interface Factory {
        Session open(Engine engine, BooleanSupplier stopped) throws Exception;
    }

    interface Monitor {
        boolean tooHot();
        Measurement start();
    }

    interface Measurement {
        void sample();
        Load finish();
    }

    record Load(long cpuMs, long pssBeforeKb, long pssPeakKb, int thermalBefore, int thermalPeak, int samples) {}
    record Timing(int order, long openMs, long firstMs, long warmMs, Load load) {}
    record Result(VoiceExperiment.Observation row, Timing timing) {}
    record Comparison(End end, List<Result> results) {}

    static Comparison run(PcmClip clip, boolean zipformerFirst, LabScore.Scenario scenario, IntentEngine intents,
                          int fuzzyThreshold, Factory factory, Monitor monitor, LongSupplier clockMs,
                          BooleanSupplier cancelled, IntConsumer progress) {
        var results = new ArrayList<Result>(2);
        long start = clockMs.getAsLong();
        var order = zipformerFirst ? List.of(Engine.ZIPFORMER, Engine.VOSK) : List.of(Engine.VOSK, Engine.ZIPFORMER);
        try (clip) {
            var signal = PcmDiagnostics.measure(clip);
            End end = stopReason(monitor, clockMs, start, cancelled);
            for (int index = 0; end == null && index < order.size(); index++) {
                var engine = order.get(index);
                var measured = monitor.start();
                var stages = new StageTimes();
                String first = null;
                boolean failed = false;
                Load load;
                int percent = index * 50;
                BooleanSupplier stopped = () -> stopReason(monitor, clockMs, start, cancelled) != null;
                try {
                    progress.accept(percent + 5);
                    long beforeOpen = clockMs.getAsLong();
                    try (Session session = factory.open(engine, stopped)) {
                        stages.open = clockMs.getAsLong() - beforeOpen;
                        measured.sample();
                        if (!stopped.getAsBoolean()) {
                            progress.accept(percent + 20);
                            long beforeDecode = clockMs.getAsLong();
                            first = session.decode(clip, stopped);
                            stages.first = clockMs.getAsLong() - beforeDecode;
                            measured.sample();
                        }
                        if (!stopped.getAsBoolean()) {
                            progress.accept(percent + 35);
                            long beforeWarm = clockMs.getAsLong();
                            session.decode(clip, stopped);
                            stages.warm = clockMs.getAsLong() - beforeWarm;
                            measured.sample();
                        }
                    }
                } catch (Exception | LinkageError failure) {
                    failed = true;
                } finally {
                    load = measured.finish();
                }
                end = stopReason(monitor, clockMs, start, cancelled);
                if (end == End.CANCELLED) break;
                var score = end != null || first == null ? TrialRunner.Result.failed(null, TrialRunner.Error.LOCAL, 0)
                        : TrialRunner.Result.recognized(null, first, stages.first, null, intents, fuzzyThreshold, scenario);
                var verdict = score.error() == null ? HybridIntelligenceRouter.standalone(score.intents())
                        : HybridIntelligenceRouter.asrError();
                var row = new VoiceExperiment.Observation(engine.lane, score, signal, 0, 0, false, false, false, verdict);
                results.add(new Result(row, new Timing(index + 1, stages.open, stages.first, stages.warm, load)));
                if (end == null && (failed || first == null)) end = End.FAILED;
            }
            if (end == null) {
                progress.accept(100);
                end = End.COMPLETE;
            }
            return new Comparison(end, List.copyOf(results));
        }
    }

    private static End stopReason(Monitor monitor, LongSupplier clockMs, long start, BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) return End.CANCELLED;
        if (clockMs.getAsLong() - start >= LIMIT_MS) return End.TIME_LIMIT;
        return monitor.tooHot() ? End.THERMAL_LIMIT : null;
    }

    private static final class StageTimes {
        long open = -1, first = -1, warm = -1;
    }
}
