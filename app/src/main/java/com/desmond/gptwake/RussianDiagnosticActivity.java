package com.desmond.gptwake;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Bundle;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.k2fsa.sherpa.onnx.OfflineModelConfig;
import com.k2fsa.sherpa.onnx.OfflineRecognizer;
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig;
import com.k2fsa.sherpa.onnx.OfflineStream;
import com.k2fsa.sherpa.onnx.OfflineWhisperModelConfig;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Explicit, visible-only speech experiment. No service, files, network or assistant launch. */
public final class RussianDiagnosticActivity extends Activity {
    private static final int RATE = 16000, SECONDS = 4;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile int generation;
    private TextView status, history;
    private Button record;
    private boolean positive = true;
    private int positives, exact, variants, negatives, falseHits;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = (int)(20 * getResources().getDisplayMetrics().density);
        body.setPadding(p,p,p,p);
        TextView title = new TextView(this);
        title.setText("J.A.R.V.I.S. — проверка русского голоса");
        title.setTextSize(23);
        body.addView(title);
        TextView instructions = new TextView(this);
        instructions.setText("Только локальный тест. После нажатия произнесите фразу в течение 4 секунд. Записи не сохраняются, ChatGPT не запускается. Сначала 10 раз «Привет, Джарвис», затем 10 других фраз.");
        body.addView(instructions);
        Button mode = new Button(this);
        mode.setText("Режим: целевая фраза");
        mode.setOnClickListener(v -> {
            positive = !positive;
            mode.setText(positive ? "Режим: целевая фраза" : "Режим: другие фразы");
        });
        body.addView(mode);
        record = new Button(this);
        record.setText("Записать 4 секунды");
        record.setOnClickListener(v -> {
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 1);
            } else runTest();
        });
        body.addView(record);
        status = new TextView(this);
        status.setText("Готово. Нажмите кнопку и говорите после появления «Говорите».");
        body.addView(status);
        history = new TextView(this);
        body.addView(history);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);
        setContentView(scroll);
    }

    private void runTest() {
        int id = ++generation;
        boolean expected = positive;
        record.setEnabled(false);
        status.setText("Подготовка микрофона…");
        worker.execute(() -> {
            try {
                float[] samples = capture(id);
                if (generation != id || samples.length == 0) return;
                show(id, "Распознавание…");
                OfflineWhisperModelConfig whisper = new OfflineWhisperModelConfig();
                whisper.setEncoder("ru/tiny-encoder.int8.onnx");
                whisper.setDecoder("ru/tiny-decoder.int8.onnx");
                whisper.setLanguage("ru");
                whisper.setTask("transcribe");
                OfflineModelConfig model = new OfflineModelConfig();
                model.setWhisper(whisper);
                model.setTokens("ru/tiny-tokens.txt");
                model.setNumThreads(2);
                model.setProvider("cpu");
                OfflineRecognizerConfig config = new OfflineRecognizerConfig();
                config.setModelConfig(model);
                OfflineRecognizer recognizer = new OfflineRecognizer(getAssets(), config);
                try {
                    OfflineStream stream = recognizer.createStream();
                    try {
                        stream.acceptWaveform(samples, RATE);
                        recognizer.decode(stream);
                        String transcript = recognizer.getResult(stream).getText();
                        String normalized = normalize(transcript);
                        boolean strict = normalized.equals("привет джарвис");
                        boolean alternative = strict || normalized.equals("привет жарвис")
                                || normalized.equals("привет чарвис");
                        runOnUiThread(() -> {
                            if (generation != id || isFinishing()) return;
                            if (expected) { positives++; if (strict) exact++; if (alternative) variants++; }
                            else { negatives++; if (alternative) falseHits++; }
                            status.setText("Результат: " + transcript + "\nТочное совпадение: " + strict
                                + "\nСовпадение с узкими вариантами: " + alternative);
                            history.setText("Целевые: " + positives + "; точные: " + exact
                                + "; с вариантами: " + variants + "\nДругие: " + negatives
                                + "; ложные срабатывания с вариантами: " + falseHits);
                        });
                    } finally { stream.release(); }
                } finally { recognizer.release(); Arrays.fill(samples, 0f); }
            } catch (Exception e) {
                show(id, "Ошибка теста: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                runOnUiThread(() -> { if (generation == id && !isFinishing()) record.setEnabled(true); });
            }
        });
    }

    private float[] capture(int id) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Микрофон не разрешён");
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new IllegalStateException("Неподдерживаемый аудиоформат");
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
        short[] pcm = new short[1024];
        float[] samples = new float[RATE * SECONDS];
        int pos = 0;
        try {
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Микрофон не инициализирован");
            if (generation != id) return new float[0];
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("Нет записи");
            show(id, "Говорите: 4 секунды");
            while (pos < samples.length && generation == id) {
                int n = mic.read(pcm, 0, Math.min(pcm.length, samples.length-pos));
                if (n <= 0) throw new IllegalStateException("Ошибка чтения: " + n);
                for (int i=0; i<n; i++) samples[pos++] = pcm[i] / 32768f;
            }
            if (generation != id) { Arrays.fill(samples, 0f); return new float[0]; }
            return samples;
        } finally {
            Arrays.fill(pcm, (short)0);
            try { if (mic.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) mic.stop(); }
            finally { mic.release(); }
        }
    }

    static String normalize(String text) {
        return text.toLowerCase(Locale.ROOT).replace('ё','е')
            .replaceAll("[^а-я]+", " ").trim().replaceAll(" +"," ");
    }

    private void show(int id, String message) {
        runOnUiThread(() -> { if (generation == id && !isFinishing()) status.setText(message); });
    }

    @Override protected void onStop() {
        generation++;
        record.setEnabled(true);
        status.setText("Тест остановлен при уходе с экрана.");
        super.onStop();
    }
    @Override protected void onDestroy() {
        generation++;
        worker.shutdown();
        super.onDestroy();
    }
}
