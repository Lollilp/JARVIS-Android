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
import java.util.Arrays;
import java.io.File;
import java.io.InputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.json.JSONObject;
import org.json.JSONArray;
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
    private static final double[] THRESHOLDS = {0.80, 0.90, 0.95};
    private final int[] gateHits = new int[7], gateFalse = new int[7];
    private final StringBuilder trialLog = new StringBuilder();
    private boolean positive = true;
    private int positives, exact, variants, negatives, falseHits;
    private static final String TARGET = "привет джарвис";
    private static final String[] PHRASES = {
        TARGET, "привет как дела", "джарвис", "добрый вечер джарвис",
        "привет друг", "привет джарвис включи музыку", "привет жарко",
        "привет алекс", "привет сервис", "что нового", "доброе утро", "привет", "[unk]"
    };
    private static final String GRAMMAR = new JSONArray(Arrays.asList(PHRASES)).toString();

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int p = (int)(20 * getResources().getDisplayMetrics().density);
        body.setPadding(p,p,p,p);
        TextView title = new TextView(this);
        title.setText("J.A.R.V.I.S. — Vosk Filter Lab");
        title.setTextSize(23);
        body.addView(title);
        TextView instructions = new TextView(this);
        instructions.setText("Только локальный тест. После нажатия произнесите фразу в течение 4 секунд. Записи не сохраняются, ChatGPT не запускается. Одна запись проверяет сразу 7 фильтров. Сначала 10 целевых, затем 10 других фраз. История оценок хранится в памяти экрана, без сохранения аудио.");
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
                short[] samples = capture(id);
                if (generation != id || samples.length == 0) return;
                show(id, "Распознавание…");
                try {
                    File modelDir = new File(getFilesDir(), "vosk-ru-022");
                    File ready = new File(modelDir, ".ready");
                    if (!ready.isFile()) {
                        copyAssets("ru-vosk", modelDir);
                        if (!ready.createNewFile() && !ready.isFile()) throw new IOException("Model marker");
                    }
                    Decoded free, limited;
                    try (Model model = new Model(modelDir.getAbsolutePath())) {
                        free = recognize(model, samples, false);
                        limited = recognize(model, samples, true);
                    }
                    boolean strict = TARGET.equals(free.text.toString().trim());
                    boolean alternative = TARGET.equals(limited.text.toString().trim());
                    double confidence = free.wordCount == 2 && free.valid ? free.minConfidence : -1;
                    boolean[] gates = new boolean[7];
                    gates[0] = strict && alternative;
                    for (int k = 0; k < THRESHOLDS.length; k++) {
                        gates[k+1] = strict && confidence >= THRESHOLDS[k];
                        gates[k+4] = gates[0] && confidence >= THRESHOLDS[k];
                    }
                    runOnUiThread(() -> {
                        if (generation != id || isFinishing()) return;
                        if (expected) { positives++; if (strict) exact++; if (alternative) variants++; }
                        else { negatives++; if (alternative) falseHits++; if (strict) freeFalseHits++; }
                        for (int k = 0; k < gates.length; k++) {
                            if (gates[k]) { if (expected) gateHits[k]++; else gateFalse[k]++; }
                        }
                        String score = confidence < 0 ? "нет" : String.format(Locale.ROOT, "%.3f", confidence);
                        status.setText("Свободный: " + free.text + "\nСловарь: " + limited.text
                            + "\nМин. уверенность: " + score);
                        trialLog.append(expected ? "Ц " : "К ").append(expected ? positives : negatives)
                            .append(": ").append(strict ? "1" : "0").append("/").append(alternative ? "1" : "0")
                            .append(" c=").append(score).append('\n');
                        history.setText("Целевые: " + positives + "; свободный: " + exact
                            + "; словарь: " + variants + "\nДругие: " + negatives
                            + "; ложные (свободный): " + freeFalseHits + "; ложные (словарь): " + falseHits
                            + "\n\nФильтр: целевые / ложные"
                            + "\nОба режима: " + gateHits[0] + "/" + gateFalse[0]
                            + "\nСвободный + 0.80: " + gateHits[1] + "/" + gateFalse[1]
                            + "\nСвободный + 0.90: " + gateHits[2] + "/" + gateFalse[2]
                            + "\nСвободный + 0.95: " + gateHits[3] + "/" + gateFalse[3]
                            + "\nОба + 0.80: " + gateHits[4] + "/" + gateFalse[4]
                            + "\nОба + 0.90: " + gateHits[5] + "/" + gateFalse[5]
                            + "\nОба + 0.95: " + gateHits[6] + "/" + gateFalse[6]
                            + "\n\nИстория (свободный/словарь):\n" + trialLog);
                    });
                } finally { Arrays.fill(samples, (short)0); }
            } catch (Exception | LinkageError e) {
                show(id, "Ошибка теста: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            } finally {
                runOnUiThread(() -> { if (generation == id && !isFinishing()) record.setEnabled(true); });
            }
        });
    }

    private int freeFalseHits;
    private void copyAssets(String path, File dest) throws IOException {
        String[] children = getAssets().list(path);
        if (children != null && children.length > 0) {
            if (!dest.isDirectory() && !dest.mkdirs()) throw new IOException("Cannot create model directory");
            for (String child : children) copyAssets(path + "/" + child, new File(dest, child));
        } else {
            try (InputStream in = getAssets().open(path); FileOutputStream out = new FileOutputStream(dest)) {
                byte[] buffer = new byte[65536]; int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            }
        }
    }

    private static final class Decoded {
        final StringBuilder text = new StringBuilder();
        double minConfidence = 1.0;
        int wordCount;
        boolean valid = true;
    }
    private static Decoded recognize(Model model, short[] samples, boolean grammar) throws Exception {
        Decoded result = new Decoded();
        try (Recognizer rec = grammar ? new Recognizer(model, RATE, GRAMMAR) : new Recognizer(model, RATE)) {
            rec.setWords(true);
            short[] frame = new short[4000];
            try {
                for (int i = 0; i < samples.length; i += frame.length) {
                    int n = Math.min(frame.length, samples.length-i);
                    System.arraycopy(samples, i, frame, 0, n);
                    if (rec.acceptWaveForm(frame, n)) appendResult(result, rec.getResult());
                }
                appendResult(result, rec.getFinalResult());
            } finally { Arrays.fill(frame, (short)0); }
        }
        return result;
    }
    private static void appendResult(Decoded out, String json) throws Exception {
        JSONObject parsed = new JSONObject(json);
        String text = parsed.optString("text", "").trim();
        if (text.isEmpty()) return;
        if (out.text.length() > 0) out.text.append(' ');
        out.text.append(text);
        JSONArray words = parsed.optJSONArray("result");
        if (words == null || words.length() == 0) { out.valid = false; return; }
        for (int i = 0; i < words.length(); i++) {
            JSONObject word = words.getJSONObject(i);
            double score = word.optDouble("conf", Double.NaN);
            out.wordCount++;
            if (!Double.isFinite(score) || score < 0 || score > 1) out.valid = false;
            else out.minConfidence = Math.min(out.minConfidence, score);
        }
    }

    private short[] capture(int id) {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
            throw new SecurityException("Микрофон не разрешён");
        int min = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (min <= 0) throw new IllegalStateException("Неподдерживаемый аудиоформат");
        AudioRecord mic = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, Math.max(min, 4096));
        short[] pcm = new short[1024];
        short[] samples = new short[RATE * SECONDS];
        int pos = 0;
        try {
            if (mic.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException("Микрофон не инициализирован");
            if (generation != id) return new short[0];
            mic.startRecording();
            if (mic.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException("Нет записи");
            show(id, "Говорите: 4 секунды");
            while (pos < samples.length && generation == id) {
                int n = mic.read(pcm, 0, Math.min(pcm.length, samples.length-pos));
                if (n <= 0) throw new IllegalStateException("Ошибка чтения: " + n);
                for (int i=0; i<n; i++) samples[pos++] = pcm[i];
            }
            if (generation != id) { Arrays.fill(samples, (short)0); return new short[0]; }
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
        if (status.getText().toString().startsWith("Говорите") || status.getText().toString().startsWith("Подготовка") || status.getText().toString().startsWith("Распознавание")) status.setText("Тест остановлен при уходе с экрана.");
        super.onStop();
    }
    @Override protected void onDestroy() {
        generation++;
        worker.shutdown();
        super.onDestroy();
    }
}
