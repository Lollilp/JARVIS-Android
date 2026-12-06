package com.desmond.cloudcore;

import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

final class TrialRunner {
    enum Mode { LOCAL, CLOUD, COMPARE }
    enum Variant {
        NONE("none", "Без подсказок"),
        RUSSIAN("ru", "Язык ru"),
        VOCABULARY("ru-vocabulary", "Язык ru и имя");
        final String wire, title;
        Variant(String wire, String title) { this.wire = wire; this.title = title; }
    }

    enum Error {
        CONFIG, OFFLINE, TIMEOUT, AUTH, BUDGET, RATE, API, RESPONSE, PROTOCOL_UNAVAILABLE, DUPLICATE, LOCAL, ASR_RESOURCE
    }

    static final class CloudFailure extends Exception {
        final Error error;
        CloudFailure(Error error) { this.error = error; }
    }

    record CloudReply(String text, boolean mock, long providerMs, long gatewayMs,
                      long estimatedMicros, boolean fromProviderDuration, long reservedMicros) {
        @Override public String toString() { return "CloudReply[redacted]"; }
    }

    record Result(Variant variant, LabScore.Recognition recognition, IntentEngine.Outcome[] intents,
                  Error error, long totalMs, CloudReplyTimes cloud) {
        static Result recognized(Variant variant, String transcript, long totalMs, CloudReplyTimes cloud, IntentEngine engine,
                                 int threshold, LabScore.Scenario scenario) {
            var outcomes = engine.evaluate(transcript, threshold);
            return new Result(variant, LabScore.evaluate(scenario, transcript), outcomes, null, totalMs, cloud);
        }

        static Result failed(Variant variant, Error error, long totalMs) {
            return new Result(variant, null, null, error, totalMs, null);
        }
    }
    record CloudReplyTimes(boolean mock, long providerMs, long gatewayMs,
                           long estimatedMicros, boolean fromProviderDuration, long reservedMicros) {
        CloudReplyTimes(CloudReply reply) {
            this(reply.mock(), reply.providerMs(), reply.gatewayMs(),
                    reply.estimatedMicros(), reply.fromProviderDuration(), reply.reservedMicros());
        }
    }

    interface Local { String recognize(PcmClip clip) throws Exception; }
    interface Cloud { CloudReply recognize(PcmClip clip, Variant variant) throws CloudFailure; }

    static void run(Mode mode, Variant[] variants, LabScore.Scenario scenario, PcmClip clip,
                    Local local, Cloud cloud, IntentEngine engine, int threshold,
                    BooleanSupplier cancelled, Consumer<Result> result) {
        try (clip) {
            if (!cancelled.getAsBoolean() && mode != Mode.CLOUD) {
                long start = System.nanoTime();
                Result localResult;
                try {
                    String transcript = local.recognize(clip);
                    localResult = Result.recognized(null, transcript, elapsed(start), null, engine, threshold, scenario);
                } catch (Exception | LinkageError failure) {
                    localResult = Result.failed(null, Error.LOCAL, elapsed(start));
                }
                if (!cancelled.getAsBoolean()) result.accept(localResult);
            }
            if (mode == Mode.LOCAL) return;
            for (Variant variant : variants) {
                if (cancelled.getAsBoolean()) return;
                long start = System.nanoTime();
                try {
                    CloudReply reply = cloud.recognize(clip, variant);
                    if (!cancelled.getAsBoolean()) {
                        result.accept(Result.recognized(variant, reply.text(), elapsed(start),
                                new CloudReplyTimes(reply), engine, threshold, scenario));
                    }
                } catch (CloudFailure failure) {
                    if (!cancelled.getAsBoolean()) {
                        result.accept(Result.failed(variant, failure.error, elapsed(start)));
                    }
                    // Further requests after a failure need a new user decision.
                    return;
                }
            }
        }
    }

    private static long elapsed(long start) {
        return (System.nanoTime() - start) / 1_000_000L;
    }
}
