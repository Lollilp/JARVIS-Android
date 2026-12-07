package io.jarvis.c63phonemizer;

import android.app.ActivityManager;
import android.content.Context;
import android.net.Uri;
import android.os.Build;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Arrays;

final class LocalInputs {
    static final String ORT_SHA = "994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533";
    static final String DENIS_SHA = "879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841";
    static final long MODEL_BYTES = 63_221_984;
    private static final long MIB = 1024 * 1024;

    private LocalInputs() {}

    static File model(Context context) { return new File(context.getCacheDir(), "denis.onnx"); }

    static String preflight(Context context) {
        if (Build.VERSION.SDK_INT < 32 || !android.os.Process.is64Bit()
                || !Arrays.asList(Build.SUPPORTED_64_BIT_ABIS).contains("arm64-v8a")) {
            return "requires_android32_arm64";
        }
        ActivityManager manager = context.getSystemService(ActivityManager.class);
        if (manager == null) return "memory_state_unknown";
        ActivityManager.MemoryInfo memory = new ActivityManager.MemoryInfo();
        manager.getMemoryInfo(memory);
        if (memory.lowMemory || memory.availMem < 384 * MIB) return "not_enough_available_ram";
        if (context.getCacheDir().getUsableSpace() < 128 * MIB) return "not_enough_storage";
        return null;
    }

    static String hash(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        try (InputStream input = Files.newInputStream(file.toPath())) {
            for (int count; (count = input.read(buffer)) != -1;) digest.update(buffer, 0, count);
        }
        return Digests.hex(digest.digest());
    }

    static boolean checkModel(File file) throws Exception {
        return file.isFile() && file.length() == MODEL_BYTES && hash(file).equals(DENIS_SHA);
    }

    static void importModel(Context context, Uri uri) throws Exception {
        File target = model(context);
        File stage = File.createTempFile("denis-", ".part", context.getCacheDir());
        try {
            byte[] bytes = new byte[65536];
            long total = 0;
            try (InputStream in = context.getContentResolver().openInputStream(uri);
                 OutputStream out = Files.newOutputStream(stage.toPath())) {
                if (in == null) throw new IOException("unreadable");
                for (int count; (count = in.read(bytes)) != -1;) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    total += count;
                    if (total > MODEL_BYTES) throw new IOException("model_size");
                    out.write(bytes, 0, count);
                }
            }
            if (!checkModel(stage)) throw new IOException("wrong_model");
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            Files.move(stage.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(stage.toPath());
        }
    }

    static void deleteTree(File file) throws IOException {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        Files.deleteIfExists(file.toPath());
    }

    static void clean(Context context) throws IOException {
        Files.deleteIfExists(model(context).toPath());
        for (String name : new String[]{"espeak-stage", "espeak-ng-data"}) deleteTree(new File(context.getCacheDir(), name));
        File[] partials = context.getCacheDir().listFiles((dir, name) -> name.startsWith("denis-") && name.endsWith(".part"));
        if (partials != null) for (File file : partials) Files.deleteIfExists(file.toPath());
    }
}
