package com.desmond.cloudcore;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Executes local, paired comparisons on a single owned microphone buffer. */
final class VoiceExperiment {
    enum Selection { OFF, PCM, PCM_AND_NBEST, DUAL_ASR, LOCAL_ZIPFORMER }

    enum Lane {
        ORIGINAL("Vosk · исходный PCM"),
        CLOUD_NONE("OpenAI · без подсказок"),
        CLOUD_RUSSIAN("OpenAI · язык ru"),
        CLOUD_NAME("OpenAI · язык ru и имя"),
        PAIRED_ORIGINAL("Vosk · исходный PCM в сравнении"),
        NORMALIZED("Vosk · нормализация"),
        DENOISED("Vosk · шумоподавление"),
        NBEST("Vosk · первая из N-best"),
        EDGE_PADDED("Vosk · тишина по краям"),
        DUAL_VOSK("Dual ASR · Vosk"),
        DUAL_ZIPFORMER("Dual ASR · Zipformer INT8"),
        LOCAL_ZIPFORMER("Local · Zipformer INT8"),
        LOCAL_FALLBACK("Local · Vosk после сбоя Zipformer");

        final String title;
        Lane(String title) { this.title = title; }

        boolean cloud() { return switch (this) {
            case CLOUD_NONE, CLOUD_RUSSIAN, CLOUD_NAME -> true;
            default -> false;
        }; }

        static Lane forVariant(TrialRunner.Variant variant) {
            if (variant == null) return ORIGINAL;
            return switch (variant) {
                case NONE -> CLOUD_NONE;
                case RUSSIAN -> CLOUD_RUSSIAN;
                case VOCABULARY -> CLOUD_NAME;
            };
        }
    }

    interface Decoder {
        VoskAlternatives.Decoded decode(PcmClip pcm, boolean nbest) throws Exception;
    }

    record Observation(Lane lane, TrialRunner.Result result, PcmDiagnostics pcm, long preparationNs,
                       int alternatives, boolean lowerName, boolean lowerNameOnly, boolean lowerCommand,
                       HybridIntelligenceRouter.Decision hybrid) {}

    static void run(Selection selection, LabScore.Scenario scenario, PcmClip original,
                    Decoder decoder, IntentEngine engine, int threshold, BooleanSupplier cancelled,
                    Consumer<Observation> update) {
        try (original) {
            if (cancelled.getAsBoolean()) return;
            Lane baseline = selection == Selection.OFF ? Lane.ORIGINAL : Lane.PAIRED_ORIGINAL;
            decode(baseline, scenario, original, PcmDiagnostics.measure(original), 0, decoder, engine, threshold, cancelled, update);
            if (selection == Selection.OFF || cancelled.getAsBoolean()) return;
            prepare(Lane.NORMALIZED, PcmPreparation.Profile.NORMALIZE, scenario, original, decoder, engine,
                    threshold, cancelled, update);
            if (cancelled.getAsBoolean()) return;
            prepare(Lane.DENOISED, PcmPreparation.Profile.REDUCE_NOISE, scenario, original, decoder, engine,
                    threshold, cancelled, update);
            if (cancelled.getAsBoolean()) return;
            if (original.length < PcmClip.MAX_BYTES) {
                long start = System.nanoTime();
                try (var padded = PcmPreparation.padEdges(original)) {
                    long preparation = System.nanoTime() - start;
                    decode(Lane.EDGE_PADDED, scenario, padded, PcmDiagnostics.measure(padded), preparation,
                            decoder, engine, threshold, cancelled, update);
                }
            }
            if (selection == Selection.PCM_AND_NBEST && !cancelled.getAsBoolean()) {
                decode(Lane.NBEST, scenario, original, PcmDiagnostics.measure(original), 0,
                        decoder, engine, threshold, cancelled, update);
            }
        }
    }

    private static void prepare(Lane lane, PcmPreparation.Profile profile, LabScore.Scenario scenario,
                                PcmClip original, Decoder decoder, IntentEngine engine, int threshold,
                                BooleanSupplier cancelled, Consumer<Observation> update) {
        long start = System.nanoTime();
        try (PcmClip derived = PcmPreparation.apply(original, profile)) {
            long preparation = System.nanoTime() - start;
            if (cancelled.getAsBoolean()) return;
            decode(lane, scenario, derived, PcmDiagnostics.measure(derived), preparation, decoder, engine,
                    threshold, cancelled, update);
        }
    }

    private static void decode(Lane lane, LabScore.Scenario scenario, PcmClip clip, PcmDiagnostics pcm,
                               long preparationNs, Decoder decoder, IntentEngine engine, int threshold,
                               BooleanSupplier cancelled, Consumer<Observation> update) {
        if (cancelled.getAsBoolean()) return;
        long start = System.nanoTime();
        Observation observation;
        try {
            var decoded = decoder.decode(clip, lane == Lane.NBEST);
            long elapsed = (System.nanoTime() - start) / 1_000_000;
            if (cancelled.getAsBoolean()) return;
            var result = TrialRunner.Result.recognized(null, decoded.top(), elapsed, null, engine, threshold, scenario);
            boolean lowerName = false, lowerCommand = false;
            for (String hypothesis : decoded.lower()) {
                lowerName |= LabScore.startsWithExactName(LabScore.normalize(hypothesis));
                var verdict = engine.evaluate(hypothesis, threshold)[IntentEngine.Profile.MORPHOLOGICAL.ordinal()];
                lowerCommand |= !verdict.decision().intent().equals(IntentEngine.Intent.NONE);
            }
            observation = new Observation(lane, result, pcm, preparationNs, decoded.lower().size(), lowerName,
                    lowerName && !LabScore.startsWithExactName(result.recognition().normalized()), lowerCommand,
                    HybridIntelligenceRouter.standalone(result.intents()));
        } catch (Exception | LinkageError failure) {
            observation = new Observation(lane,
                    TrialRunner.Result.failed(null, TrialRunner.Error.LOCAL, (System.nanoTime() - start) / 1_000_000),
                    pcm, preparationNs, 0, false, false, false, HybridIntelligenceRouter.asrError());
        }
        if (!cancelled.getAsBoolean()) update.accept(observation);
    }
}
