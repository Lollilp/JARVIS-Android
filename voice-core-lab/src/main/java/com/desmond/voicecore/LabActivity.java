package com.desmond.voicecore;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import java.util.Locale;

public final class LabActivity extends Activity {
    private static final int MIC_REQUEST = 1;
    private static final int TRIAL_MS = 5000;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final long[][] trials = new long[3][3];
    private RecorderSession session;
    private Spinner mode;
    private Button toggle;
    private final Button[] markers = new Button[3];
    private TextView counters, trialText;
    private Trial pending;
    private boolean visible, showStats;
    private String lastTrial = "";
    private record Trial(int kind, long expiresAt, RecorderSession.TrialMark mark) {}

    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (!visible) return;
            render();
            ui.postDelayed(this, 200);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        var body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (16 * getResources().getDisplayMetrics().density);
        body.setPadding(padding, padding, padding, padding);
        var scroll = new ScrollView(this);
        scroll.addView(body);
        setContentView(scroll);
        label(body, "Микрофон работает только на открытом экране после запуска. На экране показаны счётчики текущей сессии.");
        mode = new Spinner(this);
        var adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item,
                new String[]{"KWS и эталонное приветствие", "Только KWS", "KWS → Vosk, диагностика"});
        mode.setAdapter(adapter);
        body.addView(mode);
        toggle = new Button(this);
        toggle.setOnClickListener(view -> {
            if (isActive()) stopSession();
            else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, MIC_REQUEST);
            else startSession();
            render();
        });
        body.addView(toggle);
        counters = label(body, "");
        label(body, "Для сравнения выберите первый режим. Нажмите кнопку пробы, произнесите фразу и подождите пять секунд.");
        String[] names = {"Имя отдельно", "Привет, Джарвис", "Отрицательная проба"};
        for (int i = 0; i < names.length; i++) {
            int kind = i;
            Button marker = new Button(this);
            marker.setText(names[i]);
            marker.setOnClickListener(view -> mark(kind));
            markers[i] = marker;
            body.addView(marker);
        }
        trialText = label(body, "");
    }

    private TextView label(LinearLayout body, String text) {
        var result = new TextView(this);
        result.setText(text);
        result.setTextIsSelectable(true);
        result.setTextSize(16);
        body.addView(result);
        return result;
    }

    @Override protected void onResume() {
        super.onResume();
        visible = true;
        ui.post(refresh);
    }

    @Override protected void onPause() {
        visible = false;
        ui.removeCallbacks(refresh);
        stopSession();
        super.onPause();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] grants) {
        super.onRequestPermissionsResult(request, permissions, grants);
        if (request == MIC_REQUEST && visible && grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED)
            startSession();
    }

    private boolean isActive() {
        if (session == null) return false;
        var state = session.snapshot().state();
        return state == RecorderSession.State.LOADING || state == RecorderSession.State.LISTENING;
    }

    private void startSession() {
        if (!visible || isActive() ||
                (session != null && session.snapshot().state() == RecorderSession.State.DRAINING)) return;
        session = new RecorderSession(this, RecorderSession.Mode.values()[mode.getSelectedItemPosition()]);
        showStats = true;
        new Thread(session, "voice-core-capture").start();
    }

    private void stopSession() {
        if (session != null) session.stop();
        pending = null;
        showStats = false;
        lastTrial = "";
        for (long[] row : trials) java.util.Arrays.fill(row, 0);
    }

    private void mark(int kind) {
        if (pending != null || session == null) return;
        var state = session.snapshot();
        if (state.state() != RecorderSession.State.LISTENING) return;
        pending = new Trial(kind, SystemClock.elapsedRealtime() + TRIAL_MS, session.startTrial());
        render();
    }

    private void render() {
        var snapshot = session == null ? null : session.snapshot();
        boolean ready = snapshot != null && snapshot.state() == RecorderSession.State.LISTENING;
        if (pending != null && ready && SystemClock.elapsedRealtime() >= pending.expiresAt()) {
            long[] row = trials[pending.kind()];
            row[0]++;
            session.finishTrial(pending.mark());
            boolean detected = pending.mark().kws;
            boolean confirmed = pending.mark().greeting;
            if (detected) row[1]++;
            if (confirmed) row[2]++;
            lastTrial = "Последняя проба — KWS: " + (detected ? "есть" : "нет")
                    + ", полное приветствие: " + (confirmed ? "есть" : "нет");
            pending = null;
        }
        for (Button marker : markers) marker.setEnabled(ready && pending == null);
        boolean draining = snapshot != null && snapshot.state() == RecorderSession.State.DRAINING;
        toggle.setEnabled(!draining);
        toggle.setText(isActive() ? "Остановить и очистить" : draining ? "Остановка…" : "Начать диагностику");
        mode.setEnabled(!isActive() && !draining);
        if (!showStats || snapshot == null) {
            counters.setText(draining ? "Остановка захвата…" : "Микрофон выключен");
        } else {
            String status = switch (snapshot.state()) {
                case LOADING -> "Загрузка моделей";
                case LISTENING -> "Прослушивание";
                case DRAINING -> "Остановка захвата";
                case STOPPED -> "Микрофон выключен";
                case ERROR -> "Ошибка запуска или захвата";
            };
            counters.setText(String.format(Locale.ROOT,
                    "%s\nИмя по KWS: %d · полное приветствие: %d\nГипотеза Inbox: %d · ASR: %d · пропуски: %d · ошибки: %d\nPCM: %.1f с · CPU KWS: %.3f с · ASR: %.1f мс/проход",
                    status, snapshot.hits(), snapshot.greetings(), snapshot.inboxPhrases(), snapshot.decoded(),
                    snapshot.skipped(), snapshot.decodeErrors(), snapshot.samples() / 16000.0,
                    snapshot.matcherCpuNanos() / 1e9,
                    snapshot.decoded() == 0 ? 0.0 : snapshot.decodeNanos() / 1e6 / snapshot.decoded()));
        }
        trialText.setText(String.format(Locale.ROOT,
                "%s\nИмя: %d/%d по KWS\nПриветствие: %d/%d по KWS, %d/%d по Vosk\nОтрицательные: %d/%d с меткой KWS, %d/%d с эталонным совпадением",
                pending == null ? lastTrial : "Проба идёт…", trials[0][1], trials[0][0],
                trials[1][1], trials[1][0], trials[1][2], trials[1][0],
                trials[2][1], trials[2][0], trials[2][2], trials[2][0]));
    }
}
