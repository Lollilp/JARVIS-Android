package io.jarvis.c63graphlab;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import java.io.File;

public final class LabActivity extends Activity {
    private static final int PICK_MODEL = 101, PICK_CONFIG = 102;
    private final OperationGate gate = new OperationGate();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger replies = new Messenger(new Handler(Looper.getMainLooper(), this::receive));
    private Messenger service;
    private boolean bound, foreground;
    private int pendingAction;
    private Uri pendingSelection;
    private LinearLayout panel;
    private CheckBox stopped;
    private TextView status, inputs;
    private Button model, config, benchmark, release, cancel, clean;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder target) {
            if (!bound) return;
            service = new Messenger(target);
            pendingImport();
            refresh();
        }

        @Override public void onServiceDisconnected(ComponentName name) {
            if (!bound) return;
            service = null;
            if (gate.working()) status.setText("Проба прервана. Результат отброшен.");
            gate.disconnected();
            refresh();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(16 * getResources().getDisplayMetrics().density);
        panel.setPadding(padding, padding, padding, padding);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets inset = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(inset.left, inset.top, inset.right, inset.bottom);
            return insets;
        });
        setContentView(scroll);

        inputs = new TextView(this);
        panel.addView(inputs);
        model = button("Импорт Denis ONNX", () -> select(PICK_MODEL));
        config = button("Импорт JSON модели", () -> select(PICK_CONFIG));
        stopped = new CheckBox(this);
        stopped.setText("Голосовое прослушивание в других приложениях остановлено");
        stopped.setOnCheckedChangeListener((view, checked) -> refresh());
        panel.addView(stopped);
        benchmark = button("Измерить граф · CPU arena", () -> start(ProbeWorker.BENCH, null));
        release = button("Три цикла освобождения", () -> start(ProbeWorker.RELEASE, null));
        cancel = button("Остановить", this::stop);
        clean = button("Очистить кэш стенда", () -> start(ProbeWorker.CLEAN, null));
        status = new TextView(this);
        status.setText("Выберите оба файла из внутренней памяти телефона.");
        status.setTextIsSelectable(true);
        panel.addView(status);
        refresh();
    }

    private Button button(String text, Runnable action) {
        Button item = new Button(this);
        item.setText(text);
        item.setOnClickListener(view -> action.run());
        panel.addView(item);
        return item;
    }

    @Override protected void onStart() {
        super.onStart();
        bind();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        pendingImport();
        refresh();
    }

    @Override protected void onPause() {
        foreground = false;
        if (gate.working()) stop();
        super.onPause();
    }

    @Override protected void onStop() {
        disconnect();
        stopped.setChecked(false);
        super.onStop();
    }

    private void bind() {
        bound = bindService(new Intent(this, ProbeWorker.class), connection, Context.BIND_AUTO_CREATE);
    }

    private void disconnect() {
        if (bound) unbindService(connection);
        bound = false;
        service = null;
        gate.disconnected();
        main.removeCallbacksAndMessages(null);
    }

    private void select(int request) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        startActivityForResult(intent, request);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if ((request != PICK_MODEL && request != PICK_CONFIG) || result != RESULT_OK || data == null) return;
        pendingAction = request == PICK_MODEL ? ProbeWorker.MODEL : ProbeWorker.CONFIG;
        pendingSelection = data.getData();
        pendingImport();
    }

    private void pendingImport() {
        if (!foreground || service == null || !gate.idle() || pendingSelection == null) return;
        Uri selection = pendingSelection;
        pendingSelection = null;
        start(pendingAction, selection);
    }

    private void start(int action, Uri selection) {
        if (!foreground || service == null) return;
        long id = gate.begin();
        if (id == 0) return;
        if (send(action, id, selection)) status.setText("Проверка выполняется…");
        else { gate.finish(id); status.setText("Процесс пробы недоступен."); }
        refresh();
    }

    private boolean send(int action, long id, Uri selection) {
        if (service == null) return false;
        Message request = Message.obtain(null, action);
        request.replyTo = replies;
        request.getData().putLong("id", id);
        if (selection != null) request.getData().putParcelable("selection", selection);
        try { service.send(request); return true; }
        catch (RemoteException disconnected) { return false; }
    }

    private void stop() {
        long id = gate.cancel();
        if (id == 0) return;
        send(ProbeWorker.STOP, id, null);
        status.setText("Остановлено. Поздние результаты отброшены.");
        main.postDelayed(() -> {
            if (!gate.stopped(id)) return;
            disconnect();
            if (foreground) bind();
            refresh();
        }, 5_000);
        refresh();
    }

    private boolean receive(Message message) {
        long id = message.getData().getLong("id");
        if (message.what == ProbeWorker.RESULT && gate.finish(id)) {
            if (foreground) status.setText(describe(message.getData().getString("report", "PROBE_FAILED")));
        } else if (message.what != ProbeWorker.STOPPED || !gate.stopped(id)) {
            return false;
        }
        refresh();
        return true;
    }

    private static String describe(String value) {
        switch (value) {
            case "MODEL_VERIFIED": return "Файл ONNX проверен.";
            case "CONFIG_VERIFIED": return "Файл JSON проверен.";
            case "CLEANED": return "Копии файлов и результаты стенда удалены.";
            case "SELECT_FROM_INTERNAL_DOWNLOADS": return "Выберите файл через Внутренняя память → Download.";
            case "IMPORT_REJECTED": return "Импорт отклонён. Проверьте размер и SHA-256 файла.";
            case "TIMEOUT": return "Время проверки истекло.";
            case "NOT_ENOUGH_RAM": return "Нужно не менее 384 МиБ доступной памяти.";
            case "NOT_ENOUGH_STORAGE": return "Нужно не менее 128 МиБ свободного места.";
            default: return value;
        }
    }

    private void refresh() {
        boolean cachedModel = new File(getCacheDir(), Inputs.MODEL).isFile();
        boolean cachedConfig = new File(getCacheDir(), Inputs.CONFIG).isFile();
        inputs.setText("Кэш · ONNX " + (cachedModel ? "есть" : "пусто")
                + " · JSON " + (cachedConfig ? "есть" : "пусто"));
        boolean idle = foreground && service != null && gate.idle();
        model.setEnabled(idle);
        config.setEnabled(idle);
        clean.setEnabled(idle);
        boolean ready = idle && cachedModel && cachedConfig && stopped.isChecked();
        benchmark.setEnabled(ready);
        release.setEnabled(ready);
        cancel.setEnabled(gate.working());
    }
}
