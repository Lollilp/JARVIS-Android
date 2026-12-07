package io.jarvis.c63phonemizer;

import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;
import android.content.res.AssetManager;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class ProbeService extends Service {
    static final int FRONTEND = 1, GRAPH = 2, RELEASE = 3, STOP = 4, RESULT = 5;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger client = new Messenger(main);
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private int active;

    private static native String graph(String runtime, String model, boolean release);

    @Override public IBinder onBind(Intent intent) { return client.getBinder(); }

    private boolean receive(Message message) {
        final int id = message.arg1;
        final int operation = message.what;
        if (operation == STOP) {
            if (active != 0 && id == active) Process.killProcess(Process.myPid());
            else if (message.replyTo != null) {
                try { message.replyTo.send(Message.obtain(null, STOP, id, 0)); }
                catch (RemoteException ignored) {}
            }
            return true;
        }
        if (id <= 0 || operation < FRONTEND || operation > RELEASE || message.replyTo == null) return false;
        final Messenger destination = message.replyTo;
        if (active != 0) {
            send(destination, id, "{\"error\":\"busy\"}");
            return true;
        }
        active = id;
        final Runnable deadline = () -> {
            if (active == id) {
                send(destination, id, "{\"error\":\"deadline\"}");
                Process.killProcess(Process.myPid());
            }
        };
        main.postDelayed(deadline, 180_000);
        executor.execute(() -> {
            String report = run(operation);
            main.post(() -> {
                main.removeCallbacks(deadline);
                if (active != id) return;
                active = 0;
                send(destination, id, report);
            });
        });
        return true;
    }

    private String run(int operation) {
        try {
            System.loadLibrary("c63probe");
            String issue = LocalInputs.preflight(this);
            if (issue != null) return "{\"error\":\"" + issue + "\"}";
            if (operation == FRONTEND) {
                File folder = new File(getCacheDir(), "espeak-ng-data");
                if (!folder.exists()) {
                    File stage = new File(getCacheDir(), "espeak-stage");
                    LocalInputs.deleteTree(stage);
                    try {
                        copyAssets(getAssets(), "espeak-ng-data", stage);
                        if (!stage.renameTo(folder)) throw new IOException("data_move");
                    } finally {
                        LocalInputs.deleteTree(stage);
                    }
                }
                return Frontend.check(folder.toPath());
            }
            File model = LocalInputs.model(this);
            File runtime = new File(getApplicationInfo().nativeLibraryDir, "libonnxruntime.so");
            if (!LocalInputs.checkModel(model)) return "{\"error\":\"model_hash_or_size\"}";
            if (!LocalInputs.hash(runtime).equals(LocalInputs.ORT_SHA)) return "{\"error\":\"runtime_hash\"}";
            return graph(runtime.getAbsolutePath(), model.getAbsolutePath(), operation == RELEASE);
        } catch (Exception | LinkageError error) {
            return "{\"error\":\"" + error.getClass().getSimpleName() + "\"}";
        }
    }

    private static void copyAssets(AssetManager assets, String source, File dest) throws IOException {
        String[] children = assets.list(source);
        if (children != null && children.length > 0) {
            Files.createDirectories(dest.toPath());
            for (String child : children) copyAssets(assets, source + "/" + child, new File(dest, child));
        } else {
            try (InputStream in = assets.open(source)) { Files.copy(in, dest.toPath()); }
        }
    }

    private static void send(Messenger to, int id, String report) {
        Message result = Message.obtain(null, RESULT, id, 0);
        result.getData().putString("report", report);
        try { to.send(result); } catch (RemoteException ignored) {}
    }

    @Override public boolean onUnbind(Intent intent) {
        if (active > 0) Process.killProcess(Process.myPid());
        return false;
    }

    @Override public void onDestroy() {
        executor.shutdownNow();
        main.removeCallbacksAndMessages(null);
        if (active > 0) Process.killProcess(Process.myPid());
        super.onDestroy();
    }
}
