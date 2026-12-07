package io.jarvis.c63phonemizer;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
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
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

public final class LabActivity extends Activity {
    private static final int PICK_MODEL = 41;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Messenger results = new Messenger(new Handler(Looper.getMainLooper(), this::result));
    private final ExecutorService files = Executors.newSingleThreadExecutor();
    private LinearLayout screen;
    private TextView status;
    private CheckBox confirm;
    private Button frontend, choose, render, release, cancel, clean;
    private Messenger service;
    private boolean bound;
    private Future<?> fileJob;
    private int sequence, active, cancelling, fileOperation;

    private final ServiceConnection connection = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName component, IBinder binder) {
            service = new Messenger(binder);
            cancelling = 0;
            refresh();
        }
        @Override public void onServiceDisconnected(ComponentName component) {
            service = null;
            if (active != 0) status.setText("Стенд завершён. Результат не принят.");
            active = cancelling = 0;
            refresh();
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        int margin = Math.round(16 * getResources().getDisplayMetrics().density);
        screen.setPadding(margin, margin, margin, margin);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(screen);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets system = insets.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            scroll.setPadding(system.left, system.top, system.right, system.bottom);
            return insets;
        });
        setContentView(scroll);
        confirm = new CheckBox(this);
        confirm.setText("Штатное прослушивание и другие голосовые службы остановлены");
        confirm.setOnCheckedChangeListener((view, checked) -> refresh());
        screen.addView(confirm);
        frontend = button("Сверить 31 последовательность ID", () -> start(ProbeService.FRONTEND));
        choose = button("Выбрать локальный Denis ONNX", this::chooseModel);
        render = button("Проверить граф · CPU arena", () -> start(ProbeService.GRAPH));
        release = button("Три цикла освобождения сессии", () -> start(ProbeService.RELEASE));
        cancel = button("Отменить проверку", this::stopProbe);
        clean = button("Очистить файлы стенда", () -> fileWork(() -> LocalInputs.clean(this), "Файлы стенда удалены."));
        status = new TextView(this);
        status.setText("Сначала остановите голосовые службы. Для проверки ID файл модели не нужен.");
        status.setTextIsSelectable(true);
        screen.addView(status);
        refresh();
    }

    private Button button(String text, Runnable action) {
        Button button = new Button(this);
        button.setText(text);
        button.setOnClickListener(v -> action.run());
        screen.addView(button);
        return button;
    }

    @Override public void onStart() {
        super.onStart();
        bound = bindService(new Intent(this, ProbeService.class), connection, Context.BIND_AUTO_CREATE);
        refresh();
    }

    @Override public void onPause() {
        if (active != 0) stopProbe();
        super.onPause();
    }

    @Override public void onStop() {
        if (fileOperation != 0) {
            fileOperation = 0;
            if (fileJob != null) fileJob.cancel(true);
        }
        if (bound) unbindService(connection);
        bound = false;
        service = null;
        active = cancelling = 0;
        confirm.setChecked(false);
        refresh();
        super.onStop();
    }

    @Override public void onDestroy() {
        files.shutdownNow();
        super.onDestroy();
    }

    private void refresh() {
        boolean idle = active == 0 && cancelling == 0 && fileOperation == 0;
        boolean ready = idle && confirm.isChecked() && service != null;
        frontend.setEnabled(ready);
        choose.setEnabled(idle);
        render.setEnabled(ready && LocalInputs.model(this).isFile());
        release.setEnabled(render.isEnabled());
        cancel.setEnabled(active != 0);
        clean.setEnabled(idle);
    }

    private void start(int operation) {
        String issue = LocalInputs.preflight(this);
        if (issue != null) {
            status.setText("Проверка недоступна (" + issue + ").");
            return;
        }
        active = ++sequence;
        if (send(operation, active)) status.setText("Выполняется локальная проверка…");
        else {
            active = 0;
            status.setText("Стенд недоступен.");
        }
        refresh();
    }

    private boolean send(int action, int id) {
        if (service == null) return false;
        Message request = Message.obtain(null, action, id, 0);
        request.replyTo = results;
        try { service.send(request); return true; }
        catch (RemoteException error) { return false; }
    }

    private void stopProbe() {
        final int id = active;
        active = 0;
        if (id != 0 && send(ProbeService.STOP, id)) {
            cancelling = id;
            main.postDelayed(() -> {
                if (cancelling == id && bound) {
                    unbindService(connection);
                    service = null;
                    cancelling = 0;
                    bound = !isFinishing() && bindService(
                            new Intent(this, ProbeService.class), connection, Context.BIND_AUTO_CREATE);
                    refresh();
                }
            }, 5_000);
        }
        status.setText("Отменено. Результат не принят.");
        refresh();
    }

    private boolean result(Message message) {
        if (message.what == ProbeService.STOP && message.arg1 == cancelling) {
            cancelling = 0;
        } else if (message.what == ProbeService.RESULT && active != 0 && message.arg1 == active) {
            active = 0;
            status.setText(message.getData().getString("report", "{}"));
        } else {
            return false;
        }
        refresh();
        return true;
    }

    private void chooseModel() {
        Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_LOCAL_ONLY, true);
        startActivityForResult(pick, PICK_MODEL);
    }

    @Override public void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_MODEL && result == RESULT_OK && data != null && data.getData() != null) {
            String issue = LocalInputs.preflight(this);
            if (issue != null) { status.setText("Импорт недоступен (" + issue + ")."); return; }
            fileWork(() -> LocalInputs.importModel(this, data.getData()), "Модель проверена. Подтвердите остановку прослушивания.");
        }
    }

    @FunctionalInterface private interface FileTask { void run() throws Exception; }

    private void fileWork(FileTask task, String done) {
        final int id = ++sequence;
        fileOperation = id;
        status.setText("Проверяются локальные файлы…");
        refresh();
        fileJob = files.submit(() -> {
            String message = done;
            try { task.run(); }
            catch (Exception error) { message = "Операция с файлами отклонена."; }
            String value = message;
            main.post(() -> {
                if (fileOperation != id) return;
                fileOperation = 0;
                status.setText(value);
                refresh();
            });
        });
    }
}
