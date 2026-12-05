package com.desmond.gptwake;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.Bundle;
import android.os.Debug;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import com.sun.jna.Function;
import com.sun.jna.NativeLibrary;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.Recognizer;
import static org.junit.Assert.*;

/** Instrumentation-only PCM replay. No AudioRecord, service, Telegram session or action dispatch. */
@RunWith(AndroidJUnit4.class)
public class NativeRussianStabilityTest {
    private static final int RATE = 16000, FRAME = 1280, WINDOW = 512;

    @Test public void replaySelectedRussianFixtureSet() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Bundle arguments = InstrumentationRegistry.getArguments();
        String split = arguments.getString("voiceSplit", "holdout");
        int profile = Integer.parseInt(arguments.getString("voiceProfile", "450"));
        assertTrue(Set.of("holdout", "tuning", "p2-control").contains(split));
        assertTrue(profile == 450 || profile == 550 || profile == 650);
        Context runner = instrumentation.getContext();
        AssetManager fixtureAssets = runner.getAssets();
        boolean hasFixtures = Arrays.asList(fixtureAssets.list("")).contains("manifest.json");
        if (!hasFixtures && arguments.containsKey("voiceSplit")) {
            fail("Build the instrumentation APK with -PvoiceStabilityFixtures and install the matching pair");
        }
        Assume.assumeTrue("The optional benchmark corpus is not bundled", hasFixtures);
        byte[] data = read(fixtureAssets, "manifest.json");
        JSONArray corpus = new JSONObject(new String(data, StandardCharsets.UTF_8))
                .getJSONObject("splits").getJSONArray(split);
        Context target = instrumentation.getTargetContext();
        AssetManager appAssets = target.getAssets();
        String builtIn = RussianGateOracle.grammar();
        LibVosk.vosk_set_log_level(-1);
        long started = System.nanoTime(), cpu = Debug.threadCpuTimeNanos();
        Totals totals = new Totals();
        Map<String, Condition> conditions = new LinkedHashMap<>();
        File modelDir = Files.createTempDirectory(target.getCacheDir().toPath(), "voice-benchmark-model-").toFile();
        try {
            copyAssets(appAssets, "ru-vosk", modelDir);
            replayCorpus(appAssets, fixtureAssets, modelDir, corpus, profile, builtIn, totals, conditions);
        } finally {
            deleteModelCopy(modelDir);
        }
        assertTrue(totals.wakeTrials >= 40 && totals.inboxTrials >= 40 && totals.negativeTrials >= 20);
        JSONObject byCondition = new JSONObject();
        for (var entry : conditions.entrySet()) {
            Condition count = entry.getValue();
            if (count.wakeTrials + count.inboxTrials != 0)
                byCondition.put(entry.getKey(), new JSONObject().put("wake_trials", count.wakeTrials)
                        .put("wake", count.wake).put("inbox_trials", count.inboxTrials).put("inbox", count.inbox));
        }
        Bundle status = new Bundle();
        status.putString("stream", "\nVOICE_BENCHMARK " + new JSONObject()
                .put("split", split).put("profile_ms", profile)
                .put("corpus_sha256", sha256(data))
                .put("wake", totals.wake).put("wake_trials", totals.wakeTrials)
                .put("inbox", totals.inbox).put("inbox_trials", totals.inboxTrials)
                .put("conditions", byCondition)
                .put("segments", totals.segments).put("long_segments", totals.longSegments)
                .put("decoded", totals.decoded).put("empty", totals.empty).put("short_segments", totals.shortSegments)
                .put("no_candidate", totals.noCandidate).put("rejected", totals.rejected)
                .put("false_hits", totals.falseHits).put("negative_trials", totals.negativeTrials)
                .put("negative_pcm_ms", totals.negativeSamples * 1000 / RATE)
                .put("vad_ms_total", totals.vadNs / 1_000_000.0)
                .put("free_p50_wall_ms", percentile(totals.freeMs, 0.50))
                .put("free_p95_wall_ms", percentile(totals.freeMs, 0.95))
                .put("restricted_p95_wall_ms", percentile(totals.restrictedMs, 0.95))
                .put("estimated_end_to_emit_ms_p95", percentile(totals.estimatedMs, 0.95))
                .put("test_thread_cpu_ms", (Debug.threadCpuTimeNanos() - cpu) / 1_000_000.0)
                .put("total_test_wall_ms", (System.nanoTime() - started) / 1_000_000.0) + "\n");
        instrumentation.sendStatus(0, status);
    }

    private static void replayCorpus(AssetManager appAssets, AssetManager fixtureAssets, File modelDir,
                                     JSONArray corpus, int profile, String builtIn, Totals totals,
                                     Map<String, Condition> conditions) throws Exception {
        try (Model model = new Model(modelDir.getAbsolutePath())) {
            Function find = NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
            Set<String> supported = TdHandsFree.supported(word -> {
                byte[] bytes = word.getBytes(StandardCharsets.UTF_8);
                return find.invokeInt(new Object[]{model.getPointer(), Arrays.copyOf(bytes, bytes.length + 1)}) > 0;
            });
            String telegram = RussianWakeEngine.tdGrammar(supported);
            assertTrue("Vosk vocabulary is missing джарвис сообщения", supported.contains("джарвис сообщения"));
            try (Recognizer ignored = new Recognizer(model, RATE, telegram)) {
                // Validate the same extended grammar before replay as the production engine.
            }
            Vad vad = new Vad(appAssets, config(profile));
            try {
                for (int i = 0; i < corpus.length(); i++) {
                    JSONObject fixture = corpus.getJSONObject(i);
                    String expected = fixture.getString("expected");
                    Condition condition = conditions.computeIfAbsent(fixture.getString("kind"),
                            unused -> new Condition());
                    float[] samples = pcm(fixtureAssets, fixture);
                    List<String> hits = replay(vad, model, builtIn, telegram, supported,
                            samples, fixture.getInt("speech_end_sample"), expected, totals);
                    boolean success = hits.equals(Collections.singletonList(expected));
                    switch (expected) {
                        case "wake" -> {
                            totals.wakeTrials++;
                            condition.wakeTrials++;
                            if (success) { totals.wake++; condition.wake++; }
                        }
                        case "inbox" -> {
                            totals.inboxTrials++;
                            condition.inboxTrials++;
                            if (success) { totals.inbox++; condition.inbox++; }
                        }
                        case "none" -> {
                            totals.negativeTrials++;
                            totals.negativeSamples += samples.length;
                            totals.falseHits += hits.size();
                        }
                        default -> fail("Invalid expected class");
                    }
                }
            } finally { vad.release(); }
        }
    }

    private static void deleteModelCopy(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null)
            for (File child : children) deleteModelCopy(child);
        Files.deleteIfExists(file.toPath());
    }

    private static List<String> replay(Vad vad, Model model, String builtIn, String telegram,
                                       Set<String> supported, float[] audio, int speechEnd,
                                       String expected, Totals totals) throws Exception {
        List<String> hits = new ArrayList<>();
        vad.reset();
        int offset = 0;
        float[] window = new float[WINDOW];
        for (int frameEnd = FRAME; frameEnd <= audio.length; frameEnd += FRAME) {
            while (offset + WINDOW <= frameEnd) {
                System.arraycopy(audio, offset, window, 0, WINDOW);
                long vadStart = System.nanoTime();
                vad.acceptWaveform(window);
                totals.vadNs += System.nanoTime() - vadStart;
                offset += WINDOW;
                while (!vad.empty()) {
                    float[] speech = vad.front().getSamples();
                    vad.pop();
                    totals.segments++;
                    var disposition = RussianWakeEngine.segmentDisposition(false, speech.length);
                    if (disposition == VoiceDiagnostics.Event.VAD_LONG) { totals.longSegments++; continue; }
                    if (disposition == VoiceDiagnostics.Event.VAD_SHORT) { totals.shortSegments++; continue; }
                    totals.decoded++;
                    short[] pcm = new short[speech.length + RATE];
                    for (int i = 0; i < speech.length; i++)
                        pcm[RATE / 4 + i] = (short) Math.max(-32768, Math.min(32767, Math.round(speech[i] * 32768f)));
                    long decodeStart = System.nanoTime();
                    String free = RussianWakeEngine.decode(model, pcm, null);
                    totals.freeMs.add((System.nanoTime() - decodeStart) / 1_000_000.0);
                    if (free.isEmpty()) { totals.empty++; continue; }
                    String route = RussianGateOracle.candidate(free, supported);
                    if ("none".equals(route)) { totals.noCandidate++; continue; }
                    decodeStart = System.nanoTime();
                    String restricted = RussianWakeEngine.decode(model, pcm, "built-in".equals(route) ? builtIn : telegram);
                    totals.restrictedMs.add((System.nanoTime() - decodeStart) / 1_000_000.0);
                    String hit = RussianGateOracle.match(route, free, restricted, supported);
                    if ("none".equals(hit)) totals.rejected++;
                    else {
                        hits.add(hit);
                        if (expected.equals(hit)) totals.estimatedMs.add((frameEnd - speechEnd) * 1000.0 / RATE);
                    }
                }
            }
        }
        return hits;
    }

    private static VadModelConfig config(int profile) {
        SileroVadModelConfig silero = new SileroVadModelConfig();
        silero.setModel("ja/silero_vad.onnx");
        silero.setThreshold(0.5f);
        silero.setMinSpeechDuration(0.25f);
        silero.setMinSilenceDuration(profile / 1000f);
        silero.setMaxSpeechDuration(8f);
        silero.setWindowSize(WINDOW);
        VadModelConfig config = new VadModelConfig();
        config.setSileroVadModelConfig(silero);
        config.setSampleRate(RATE);
        config.setNumThreads(1);
        return config;
    }

    private static float[] pcm(AssetManager files, JSONObject fixture) throws Exception {
        byte[] bytes = read(files, fixture.getString("file"));
        assertEquals(fixture.getString("sha256"), sha256(bytes));
        ByteBuffer wav = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(1, wav.getShort(20)); // PCM format
        assertEquals(1, wav.getShort(22));
        assertEquals(RATE, wav.getInt(24));
        assertEquals(16, wav.getShort(34));
        int length = fixture.getInt("samples");
        assertEquals(44 + length * 2, bytes.length);
        float[] samples = new float[length];
        wav.position(44);
        for (int i = 0; i < length; i++) samples[i] = wav.getShort() / 32768f;
        return samples;
    }

    private static String sha256(byte[] bytes) throws Exception {
        StringBuilder digest = new StringBuilder();
        for (byte n : MessageDigest.getInstance("SHA-256").digest(bytes))
            digest.append(String.format(Locale.ROOT, "%02x", n & 255));
        return digest.toString();
    }

    private static byte[] read(AssetManager assets, String path) throws IOException {
        try (InputStream file = assets.open(path); ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            for (int n; (n = file.read(buffer)) != -1;) bytes.write(buffer, 0, n);
            return bytes.toByteArray();
        }
    }

    private static void copyAssets(AssetManager assets, String path, File destination) throws IOException {
        String[] children = assets.list(path);
        if (children != null && children.length > 0) {
            if (!destination.isDirectory() && !destination.mkdirs()) throw new IOException("mkdir " + path);
            for (String child : children) copyAssets(assets, path + "/" + child, new File(destination, child));
        } else {
            try (InputStream source = assets.open(path); FileOutputStream file = new FileOutputStream(destination)) {
                byte[] buffer = new byte[8192];
                for (int n; (n = source.read(buffer)) != -1;) file.write(buffer, 0, n);
            }
        }
    }

    private static Object percentile(List<Double> values, double rank) {
        if (values.isEmpty()) return JSONObject.NULL;
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get((int) Math.ceil(sorted.size() * rank) - 1);
    }

    private static class Condition {
        int wake, wakeTrials, inbox, inboxTrials;
    }

    private static final class Totals extends Condition {
        int segments, longSegments, shortSegments, decoded, empty, noCandidate, rejected, falseHits, negativeTrials;
        long negativeSamples, vadNs;
        final List<Double> freeMs = new ArrayList<>(), restrictedMs = new ArrayList<>(), estimatedMs = new ArrayList<>();
    }
}
