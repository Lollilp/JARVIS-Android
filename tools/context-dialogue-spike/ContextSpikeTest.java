package com.desmond.hybridcore;

import static com.desmond.hybridcore.ContextSpike.Choice.*;
import static com.desmond.hybridcore.ContextSpike.Decision.*;
import static com.desmond.hybridcore.ContextSpike.Route.CLEAR;
import static com.desmond.hybridcore.IntentEngine.Disposition.CLARIFICATION_REQUIRED;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;

final class ContextSpikeTest {
    private static final String QUESTION = "Джарвис, подскажи актуальные сведения";
    private static final String ALT_QUESTION = "Джарвис, уточни свежую информацию";
    private static final String PHONE = "Джарвис, подскажи актуальное состояние телефона";
    private static final String DATE = "Джарвис, дату";
    private static final String TIME = "Джарвис, время";
    private static final String CANCEL = "Джарвис, отмена";
    private static final Set<ContextSpike.Choice> AVAILABLE = Set.of(SHOW_TIME, SHOW_DATE);
    private static final String V7_SHA256 = "82ee5cd099126d3b4b77c00f9cfa15cacc652cf300f89ad3c6bc783a84384ee5";

    private final IntentEngine engine;
    private int passed;

    private ContextSpikeTest(IntentEngine engine) { this.engine = engine; }

    private final class Scenario implements LongSupplier {
        long now;
        final ContextSpike spike;

        Scenario() { this(AVAILABLE); }
        Scenario(Set<ContextSpike.Choice> available) { spike = new ContextSpike(engine, available, this); }
        public long getAsLong() { return now; }

        ContextSpike.Result request(String free, String restricted, ContextSpike.Route route) {
            var capture = spike.beginRequest();
            eq(true, spike.captureReady(capture));
            return spike.recognize(capture, free, restricted, route);
        }

        ContextSpike.Result request(String phrase) { return request(phrase, phrase, CLEAR); }

        ContextSpike.Prompt open(String phrase) {
            var result = request(phrase);
            eq(ContextSpike.Decision.CLARIFICATION_REQUIRED, result.decision());
            eq(List.of(SHOW_TIME, SHOW_DATE), result.prompt().choices());
            eq("Время или дату, сэр?", result.prompt().question());
            return result.prompt();
        }

        ContextSpike.Capture readyReply(ContextSpike.Prompt prompt) {
            eq(null, spike.promptFinished(prompt, true));
            var capture = spike.beginReply(prompt);
            eq(true, spike.captureReady(capture));
            return capture;
        }

        ContextSpike.Result answer(ContextSpike.Capture capture, String phrase) {
            return answer(capture, phrase, phrase, CLEAR);
        }

        ContextSpike.Result answer(ContextSpike.Capture capture, String free, String restricted,
                                   ContextSpike.Route route) {
            return spike.recognize(capture, free, restricted, route);
        }
    }

    public static void main(String[] args) throws Exception {
        var assets = Path.of(args[0]);
        var tests = new ContextSpikeTest(ContextSpike.loadV7(assets));
        tests.run(assets);
    }

    private void run(Path assets) throws Exception {
        check("Existing HybridCore.Session and exact signed V7", () -> {
            var data = Files.readAllBytes(assets.resolve(HybridCore.LIBRARY_ASSET));
            eq(V7_SHA256, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data)));
            HybridCore core;
            try (var contract = Files.newInputStream(assets.resolve(HybridCore.CONTRACT_ASSET))) {
                core = HybridCore.open(contract, new ByteArrayInputStream(data));
            }
            var raw = core.newSession();
            eq("OPENED", raw.compare(raw.begin(0), QUESTION, 0).dialogueEvent());
            var date = raw.compare(raw.begin(500), DATE, 620);
            eq("CONTEXT_RESOLVED", date.reason());
            eq("SHOW_DATE", date.intent());
            eq(null, raw.compare(null, DATE, 700));

            data[data.length - 1] ^= 1;
            try (var contract = Files.newInputStream(assets.resolve(HybridCore.CONTRACT_ASSET))) {
                try {
                    HybridCore.open(contract, new ByteArrayInputStream(data));
                    throw new AssertionError("Tampered V7 loaded");
                } catch (GeneralSecurityException expected) {
                    // Existing verifier rejected the modified payload.
                }
            }
        });
        check("Date and time from two existing ambiguities", () -> {
            example(QUESTION, DATE, SHOW_DATE);
            example(ALT_QUESTION, TIME, SHOW_TIME);
        });
        check("Voice cancellation is terminal", () -> {
            var s = new Scenario();
            var capture = s.readyReply(s.open(QUESTION));
            var cancelled = s.answer(capture, CANCEL);
            eq(CANCELLED, cancelled.decision());
            eq(IntentEngine.Reason.CONTEXT_CANCELLED, cancelled.guard());
            eq(REJECTED, s.request(DATE).decision());
            eq(IGNORED, s.answer(capture, DATE).decision());
            printExample(QUESTION, "Время или дату, сэр?", CANCEL, cancelled);
        });
        check("No context, no text-level path to execute a standalone command", () -> {
            var s = new Scenario();
            for (var reply : List.of(DATE, CANCEL, "Джарвис, который час", "Джарвис, сообщения")) {
                var result = s.request(reply);
                eq(REJECTED, result.decision());
                eq(null, result.choice());
                eq(null, result.prompt());
            }
        });
        check("Missing and similar name, negation and conflict retain original guards", () -> {
            var probes = List.of(
                    "подскажи актуальные сведения", "Дарвис, подскажи актуальные сведения",
                    "Джарвис, не подскажи актуальные сведения", "Джарвис, скажи время и назови дату");
            var guards = List.of(IntentEngine.Reason.NAME_REQUIRED, IntentEngine.Reason.NAME_REQUIRED,
                    IntentEngine.Reason.NEGATION, IntentEngine.Reason.CONFLICT);
            for (int index = 0; index < probes.size(); index++) {
                var result = new Scenario().request(probes.get(index));
                eq(REJECTED, result.decision());
                eq(guards.get(index), result.guard());
            }
        });
        check("Pending reply keeps exact name, negation and grammatical gates", () -> {
            var probes = List.of("дату", "Дарвис, дату", "Джарвис, не дату", "Джарвис, дату пожалуйста",
                    "Джарвис, датю");
            for (var phrase : probes) {
                var s = new Scenario();
                var result = s.answer(s.readyReply(s.open(QUESTION)), phrase);
                eq(REJECTED, result.decision());
                eq(null, result.choice());
                eq(REJECTED, s.request(DATE).decision());
            }
        });
        check("Unrelated or competing replies do not switch route or leave pending state", () -> {
            for (var phrase : List.of("Сегодня солнечно", "Джарвис, который час",
                    "Джарвис, открой настройки", "Джарвис, отправь сообщение", QUESTION)) {
                var s = new Scenario();
                eq(REJECTED, s.answer(s.readyReply(s.open(QUESTION)), phrase).decision());
                eq(REJECTED, s.request(DATE).decision());
            }
        });
        check("Exact Telegram and unoffered battery replies never resolve", () -> {
            for (var phrase : List.of("Джарвис, входящие", "Джарвис, заряд")) {
                var s = new Scenario(Set.of(SHOW_TIME, SHOW_DATE, BATTERY_STATUS));
                var result = s.answer(s.readyReply(s.open(QUESTION)), phrase);
                eq(REJECTED, result.decision());
                eq(IntentEngine.Reason.CONTEXT_INVALID_CHOICE, result.guard());
                eq(null, result.choice());
            }
        });
        check("Actual phone ambiguity cannot offer SMART_INBOX or assume battery", () -> {
            var semantic = engine.evaluate(PHONE, IntentEngine.DEFAULT_THRESHOLD)[IntentEngine.Profile.SEMANTIC.ordinal()]
                    .decision();
            eq(CLARIFICATION_REQUIRED, semantic.disposition());
            eq(Set.of(new IntentEngine.Intent("BATTERY_STATUS"), IntentEngine.Intent.SMART_INBOX), semantic.choices());
            for (var available : List.of(AVAILABLE, Set.of(SHOW_TIME, SHOW_DATE, BATTERY_STATUS))) {
                var result = new Scenario(available).request(PHONE);
                eq(REJECTED, result.decision());
                eq(ContextSpike.Reason.TOO_FEW_CHOICES, result.reason());
                eq(null, result.prompt());
                printExample(PHONE, null, null, result);
            }
        });
        check("An unavailable date leaves one choice and fails closed", () -> {
            var result = new Scenario(Set.of(SHOW_TIME)).request(QUESTION);
            eq(REJECTED, result.decision());
            eq(ContextSpike.Reason.TOO_FEW_CHOICES, result.reason());
            eq(null, result.prompt());
        });
        check("Independent restricted-decoder disagreement blocks open and resolve", () -> {
            var s = new Scenario();
            eq(ContextSpike.Reason.DECODER_DISAGREEMENT, s.request(QUESTION, ALT_QUESTION, CLEAR).reason());
            var result = s.answer(s.readyReply(s.open(QUESTION)), DATE, TIME, CLEAR);
            eq(REJECTED, result.decision());
            eq(ContextSpike.Reason.DECODER_DISAGREEMENT, result.reason());
            eq(REJECTED, s.request(DATE).decision());
            eq(ContextSpike.Reason.DECODER_DISAGREEMENT,
                    s.answer(s.readyReply(s.open(QUESTION)), DATE, "дату", CLEAR).reason());
        });
        check("Custom, legacy and unknown route evidence fail closed", () -> {
            for (var route : List.of(ContextSpike.Route.RESERVED, ContextSpike.Route.UNKNOWN)) {
                var s = new Scenario();
                eq(REJECTED, s.request(QUESTION, QUESTION, route).decision());
                eq(REJECTED, s.answer(s.readyReply(s.open(QUESTION)), DATE, DATE, route).decision());
                eq(REJECTED, s.request(DATE).decision());
            }
        });
        check("One capture, fresh and usable only after current playback", () -> {
            var s = new Scenario();
            var old = s.spike.beginRequest();
            eq(null, s.spike.beginRequest());
            eq(IGNORED, s.answer(old, QUESTION).decision());
            eq(true, s.spike.captureReady(old));
            var prompt = s.answer(old, QUESTION).prompt();
            eq(null, s.spike.beginRequest());
            eq(null, s.spike.beginReply(prompt));
            eq(null, s.spike.promptFinished(prompt, true));
            eq(IGNORED, s.spike.promptFinished(prompt, false).decision());
            var fresh = s.spike.beginReply(prompt);
            eq(null, s.spike.beginReply(prompt));
            eq(IGNORED, s.answer(old, DATE).decision());
            eq(IGNORED, s.answer(fresh, DATE).decision());
            eq(true, s.spike.captureReady(fresh));
            eq(RESOLVED, s.answer(fresh, DATE).decision());
            eq(IGNORED, s.answer(fresh, DATE).decision());
        });
        check("Foreign capture and prompt cannot affect a different session", () -> {
            var first = new Scenario();
            var second = new Scenario();
            var old = first.open(QUESTION);
            var foreign = first.readyReply(old);
            var current = second.open(QUESTION);
            eq(IGNORED, second.spike.promptFinished(old, false).decision());
            eq(IGNORED, second.answer(foreign, DATE).decision());
            eq(RESOLVED, second.answer(second.readyReply(current), DATE).decision());
        });
        check("TTLs start on opening, not after TTS or request to start recording", () -> {
            var s = new Scenario();
            var prompt = s.open(QUESTION);
            s.now = 19_998;
            eq(null, s.spike.promptFinished(prompt, true));
            var capture = s.spike.beginReply(prompt);
            s.now = 19_999;
            eq(null, s.spike.poll());
            s.now = 20_000;
            eq(TIMEOUT, s.spike.poll().decision());
            eq(false, s.spike.captureReady(capture));
            eq(null, s.spike.beginReply(prompt));
        });
        check("Started reply at 19,999 ms resolves at 24,999 ms", () -> {
            var s = new Scenario();
            var prompt = s.open(QUESTION);
            s.now = 19_999;
            var capture = s.readyReply(prompt);
            s.now = 24_999;
            eq(null, s.spike.poll());
            eq(RESOLVED, s.answer(capture, DATE).decision());
        });
        check("Hard 25,000 ms boundary rejects an in-flight reply", () -> {
            var s = new Scenario();
            var prompt = s.open(QUESTION);
            s.now = 19_999;
            var capture = s.readyReply(prompt);
            s.now = 25_000;
            var deadline = s.answer(capture, DATE);
            eq(TIMEOUT, deadline.decision());
            eq(null, deadline.choice());
            eq(IGNORED, s.answer(capture, DATE).decision());
            printExample(QUESTION, prompt.question(), DATE, deadline);
        });
        check("Lifecycle reset invalidates old callbacks, independent of a newer dialogue", () -> {
            for (var cause : ContextSpike.Reset.values()) {
                var s = new Scenario();
                var oldPrompt = s.open(QUESTION);
                var oldCapture = s.readyReply(oldPrompt);
                eq(RESET, s.spike.reset(cause).decision());
                if (cause != ContextSpike.Reset.MANUAL_RESET) eq(null, s.spike.beginRequest());
                s.spike.resume(cause);
                var newPrompt = s.open(ALT_QUESTION);
                eq(IGNORED, s.spike.promptFinished(oldPrompt, false).decision());
                eq(IGNORED, s.answer(oldCapture, DATE).decision());
                eq(RESOLVED, s.answer(s.readyReply(newPrompt), TIME).decision());
            }
        });
        check("Background and screen lock block independently until explicitly cleared", () -> {
            var s = new Scenario();
            s.open(QUESTION);
            s.spike.reset(ContextSpike.Reset.BACKGROUND);
            s.spike.reset(ContextSpike.Reset.LOCKED);
            s.spike.resume(ContextSpike.Reset.BACKGROUND);
            eq(null, s.spike.beginRequest());
            s.spike.resume(ContextSpike.Reset.LOCKED);
            eq(REJECTED, s.request(DATE).decision());
            s.open(QUESTION);
        });
        check("Late completion of an interrupted TTS cannot arm a new capture", () -> {
            var s = new Scenario();
            var interrupted = s.open(QUESTION);
            s.spike.reset(ContextSpike.Reset.LOCKED);
            s.spike.resume(ContextSpike.Reset.LOCKED);
            var current = s.open(ALT_QUESTION);
            eq(IGNORED, s.spike.promptFinished(interrupted, true).decision());
            eq(null, s.spike.beginReply(current));
            eq(RESOLVED, s.answer(s.readyReply(current), TIME).decision());
        });
        check("TTS and capture failures close; late failures cannot change new context", () -> {
            var s = new Scenario();
            var prompt = s.open(QUESTION);
            eq(ContextSpike.Reason.TTS_FAILED, s.spike.promptFinished(prompt, false).reason());
            var capture = s.readyReply(s.open(QUESTION));
            eq(ContextSpike.Reason.ASR_FAILED, s.spike.captureFailed(capture).reason());
            var current = s.open(QUESTION);
            eq(IGNORED, s.spike.captureFailed(capture).decision());
            eq(RESOLVED, s.answer(s.readyReply(current), TIME).decision());
        });
        check("A decision retains codes and no raw transcript", () -> {
            var result = new Scenario().request("Джарвис, настольная лампа");
            eq(REJECTED, result.decision());
            eq(false, result.toString().contains("лампа"));
        });
        System.out.printf("PASS %d scenarios, signed V7, Linux JVM%n", passed);
    }

    private void example(String request, String answer, ContextSpike.Choice want) {
        var s = new Scenario();
        var prompt = s.open(request);
        s.now = 800;
        var reply = s.readyReply(prompt);
        s.now = 1_300;
        var result = s.answer(reply, answer);
        eq(RESOLVED, result.decision());
        eq(want, result.choice());
        printExample(request, prompt.question(), answer, result);
    }

    private static void printExample(String request, String prompt, String answer, ContextSpike.Result result) {
        // Only literal test fixtures ever reach this console.
        System.out.printf("  «%s» → %s → %s → %s %s%n", request, prompt, answer,
                result.decision(), result.choice() == null ? result.reason() : result.choice());
    }

    private void check(String name, Checked test) throws Exception {
        try {
            test.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable failure) {
            throw new AssertionError(name, failure);
        }
    }

    private static void eq(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("expected " + expected + ", got " + actual);
        }
    }

    @FunctionalInterface
    private interface Checked { void run() throws Exception; }
}
