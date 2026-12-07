package io.jarvis.c63graphlab;

import android.app.ActivityManager;
import android.app.KeyguardManager;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.provider.DocumentsContract;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class ProbeWorker extends Service {
    static final int MODEL = 1, CONFIG = 2, BENCH = 3, RELEASE = 4, CLEAN = 5;
    static final int STOP = 6, STOPPED = 7, RESULT = 8;
    private final Handler main = new Handler(Looper.getMainLooper(), this::receive);
    private final Messenger endpoint = new Messenger(main);
    private final ExecutorService serial = Executors.newSingleThreadExecutor();
    private long active;

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) killActive();
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screen, filter);
    }

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }

    @SuppressWarnings("deprecation")
    private boolean receive(Message message) {
        long id = message.getData().getLong("id");
        int action = message.what;
        Messenger client = message.replyTo;
        if (client == null || id <= 0) return false;
        if (action == STOP) {
            if (id == active) killActive();
            else reply(client, STOPPED, id, "");
            return true;
        }
        if (action < MODEL || action > CLEAN) return false;
        if (active != 0) { reply(client, RESULT, id, "BUSY"); return true; }
        if (!unlocked()) { reply(client, RESULT, id, "DEVICE_LOCKED"); return true; }
        Uri selection = message.getData().getParcelable("selection");
        active = id;
        Runnable deadline = () -> {
            if (active != id) return;
            reply(client, RESULT, id, "TIMEOUT");
            killActive();
        };
        main.postDelayed(deadline, 180_000);
        serial.execute(() -> {
            String report = run(action, selection);
            main.post(() -> {
                main.removeCallbacks(deadline);
                if (active != id) return;
                active = 0;
                reply(client, RESULT, id, unlocked() ? report : "DEVICE_LOCKED");
            });
        });
        return true;
    }

    private boolean unlocked() {
        PowerManager power = getSystemService(PowerManager.class);
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        return power != null && power.isInteractive() && keyguard != null && !keyguard.isKeyguardLocked();
    }

    private String run(int action, Uri selection) {
        Path cache = getCacheDir().toPath();
        Path model = cache.resolve(Inputs.MODEL);
        Path config = cache.resolve(Inputs.CONFIG);
        try {
            Files.deleteIfExists(cache.resolve(Inputs.PART));
            if (action == CLEAN) {
                Files.deleteIfExists(model);
                Files.deleteIfExists(config);
                return "CLEANED";
            }
            ActivityManager manager = getSystemService(ActivityManager.class);
            if (manager == null) return "MEMORY_UNAVAILABLE";
            ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
            manager.getMemoryInfo(memory);
            boolean arm64 = Process.is64Bit() && Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains("arm64-v8a");
            String failure = Inputs.preflight(Build.VERSION.SDK_INT, arm64, memory.lowMemory,
                    memory.availMem, getCacheDir().getUsableSpace());
            if (failure != null) return failure;

            if (action == MODEL || action == CONFIG) {
                if (!isPrimaryLocalFile(selection)) return "SELECT_FROM_INTERNAL_DOWNLOADS";
                try (InputStream in = getContentResolver().openInputStream(selection)) {
                    if (in == null) return "UNREADABLE_FILE";
                    Inputs.Pin pin = action == MODEL ? Inputs.DENIS : Inputs.JSON;
                    pin.install(in, cache, action == MODEL ? Inputs.MODEL : Inputs.CONFIG);
                    return action == MODEL ? "MODEL_VERIFIED" : "CONFIG_VERIFIED";
                } catch (IOException | SecurityException failureToImport) {
                    return "IMPORT_REJECTED";
                }
            }

            if (!Files.isRegularFile(model) || !Files.isRegularFile(config)) return "INPUTS_MISSING";
            try { Inputs.DENIS.check(model); Inputs.JSON.check(config); }
            catch (IOException invalid) { return "INPUTS_CHANGED"; }
            Path runtime = Paths.get(getApplicationInfo().nativeLibraryDir, "libonnxruntime.so");
            try { RuntimeProfile.ORT.check(runtime); }
            catch (IOException invalid) { return "RUNTIME_CHANGED"; }
            int[][][] fixtures = GraphInput.fromVerifiedJson(Files.readAllBytes(config));
            boolean release = action == RELEASE;
            JSONObject result = new JSONObject(NativeProbe.run(runtime.toString(), model.toString(), fixtures, release));
            return result.put("schema", 1).put("suite", GraphInput.REVISION)
                    .put("mode", release ? "release" : "benchmark").put("arena", true)
                    .put("ort_profile", RuntimeProfile.NAME).put("ort_sha256", RuntimeProfile.SHA256).toString(2);
        } catch (Exception | LinkageError failure) {
            // Keep filesystem paths, content-provider data and raw native exceptions out of the UI and logs.
            return "PROBE_FAILED";
        }
    }

    private boolean isPrimaryLocalFile(Uri uri) {
        return uri != null && "content".equals(uri.getScheme())
                && "com.android.externalstorage.documents".equals(uri.getAuthority())
                && DocumentsContract.isDocumentUri(this, uri)
                && DocumentsContract.getDocumentId(uri).startsWith("primary:");
    }

    private static void reply(Messenger destination, int type, long id, String report) {
        Message result = Message.obtain(null, type);
        Bundle data = result.getData();
        data.putLong("id", id);
        data.putString("report", report);
        try { destination.send(result); } catch (RemoteException ignored) {}
    }

    private void killActive() {
        if (active != 0) Process.killProcess(Process.myPid());
    }

    @Override public boolean onUnbind(Intent intent) {
        killActive();
        return false;
    }

    @Override public void onDestroy() {
        killActive();
        unregisterReceiver(screen);
        serial.shutdownNow();
        main.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
