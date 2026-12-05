package com.desmond.voicecore;

import android.content.Context;
import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.Recognizer;

/** Mirrors silence and exact greeting agreement in an isolated diagnostic application. */
final class VoskComparison implements AutoCloseable {
    private static final String GREETING = "привет джарвис";
    private static final String INBOX = "джарвис сообщения";
    private static final int RATE = WakeWordEngine.RATE;
    private static final int WINDOW = 512;
    private final Model model;
    private final Vad vad;
    private final String grammar;
    private final BooleanSupplier active;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AtomicBoolean busy = new AtomicBoolean();
    private final float[] frame = new float[WINDOW];
    private int filled;
    private boolean closed;

    enum Outcome { NO_RULE, GREETING, INBOX_PHRASE, FAILURE }
    @FunctionalInterface interface Result { void accept(Outcome outcome, long wallNanos); }

    VoskComparison(Context context, BooleanSupplier active, boolean segment) throws Exception {
        this.active = active;
        AssetManager assets = context.getAssets();
        LibVosk.vosk_set_log_level(-1);
        File dir = new File(context.getCacheDir(), "vosk-small-ru-0.22");
        File marker = new File(dir, ".ready");
        if (!marker.isFile()) {
            copyAssets(assets, "ru-vosk", dir);
            Files.createFile(marker.toPath());
        }
        if (!active.getAsBoolean()) throw new IOException("Session stopped");
        try (var reader = new InputStreamReader(assets.open("greeting-grammar.json"), StandardCharsets.UTF_8)) {
            var json = new StringBuilder();
            char[] buffer = new char[512];
            for (int count; (count = reader.read(buffer)) != -1;) {
                if (json.length() + count > 8192) throw new IOException("Invalid grammar asset");
                json.append(buffer, 0, count);
            }
            grammar = json.toString();
        }
        model = new Model(dir.getAbsolutePath());
        try {
            vad = segment ? new Vad(assets, vadConfig()) : null;
        } catch (RuntimeException | LinkageError error) {
            model.close();
            throw error;
        }
    }

    private static VadModelConfig vadConfig() {
        var silero = new SileroVadModelConfig();
        silero.setModel("silero_vad.onnx");
        silero.setThreshold(0.5f);
        silero.setMinSilenceDuration(0.45f);
        silero.setMinSpeechDuration(0.25f);
        silero.setMaxSpeechDuration(8f);
        silero.setWindowSize(WINDOW);
        var config = new VadModelConfig();
        config.setSileroVadModelConfig(silero);
        config.setSampleRate(RATE);
        config.setNumThreads(1);
        return config;
    }

    int accept(short[] pcm, int count, Result listener) {
        int skipped = 0;
        for (int i = 0; i < count; i++) {
            frame[filled++] = pcm[i] / 32768f;
            if (filled != WINDOW) continue;
            filled = 0;
            vad.acceptWaveform(frame);
            while (!vad.empty()) {
                float[] speech = vad.front().getSamples();
                vad.pop();
                if (speech.length >= RATE / 4 && speech.length < RATE * 79 / 10) {
                    short[] padded = new short[speech.length + RATE];
                    for (int j = 0; j < speech.length; j++) {
                        padded[RATE / 4 + j] = (short) Math.max(-32768, Math.min(32767, Math.round(speech[j] * 32768)));
                    }
                    if (!submit(padded, false, listener)) skipped++;
                }
                Arrays.fill(speech, 0f);
            }
        }
        return skipped;
    }

    boolean submit(short[] pcm, boolean shadow, Result listener) {
        if (closed || !active.getAsBoolean() || !busy.compareAndSet(false, true)) {
            Arrays.fill(pcm, (short) 0);
            return false;
        }
        worker.execute(() -> {
            long started = System.nanoTime();
            try {
                if (!active.getAsBoolean()) return;
                String free = decode(pcm, null);
                Outcome outcome = Outcome.NO_RULE;
                if (GREETING.equals(free) && GREETING.equals(decode(pcm, grammar))) outcome = Outcome.GREETING;
                else if (shadow && INBOX.equals(free)) outcome = Outcome.INBOX_PHRASE;
                if (active.getAsBoolean()) listener.accept(outcome, System.nanoTime() - started);
            } catch (Exception | LinkageError error) {
                if (active.getAsBoolean()) listener.accept(Outcome.FAILURE, System.nanoTime() - started);
            } finally {
                Arrays.fill(pcm, (short) 0);
                busy.set(false);
            }
        });
        return true;
    }

    private String decode(short[] pcm, String grammar) throws Exception {
        StringBuilder text = new StringBuilder();
        try (Recognizer recognizer = grammar == null ? new Recognizer(model, RATE)
                : new Recognizer(model, RATE, grammar)) {
            short[] chunk = new short[4000];
            try {
                for (int i = 0; i < pcm.length; i += chunk.length) {
                    int count = Math.min(chunk.length, pcm.length - i);
                    System.arraycopy(pcm, i, chunk, 0, count);
                    if (recognizer.acceptWaveForm(chunk, count)) append(text, recognizer.getResult());
                }
                append(text, recognizer.getFinalResult());
            } finally { Arrays.fill(chunk, (short) 0); }
        }
        return text.toString();
    }

    private static void append(StringBuilder out, String json) throws Exception {
        String text = new JSONObject(json).optString("text", "").trim();
        if (text.isEmpty()) return;
        if (out.length() > 0) out.append(' ');
        out.append(text);
    }

    private void copyAssets(AssetManager assets, String source, File destination) throws IOException {
        if (!active.getAsBoolean()) throw new IOException("Session stopped");
        String[] children = assets.list(source);
        if (children != null && children.length > 0) {
            Files.createDirectories(destination.toPath());
            for (String child : children) copyAssets(assets, source + "/" + child, new File(destination, child));
        } else {
            try (var input = assets.open(source)) {
                Files.copy(input, destination.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Override public void close() {
        closed = true;
        Arrays.fill(frame, 0f);
        try {
            if (vad != null) vad.release();
        } finally {
            worker.execute(model::close);
            worker.shutdown();
        }
    }
}
