package com.desmond.cloudcore;

import android.content.Context;
import android.content.res.AssetManager;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.function.BooleanSupplier;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.Model;
import org.vosk.Recognizer;

final class LocalVosk implements AutoCloseable {
    private static final Object MODEL_INSTALL = new Object();
    private Model model;

    String recognize(Context context, PcmClip clip, BooleanSupplier cancelled) throws Exception {
        var words = new StringBuilder();
        readFrames(context, clip, false, cancelled, part -> append(words, part));
        return words.toString();
    }

    VoskAlternatives.Decoded alternatives(Context context, PcmClip clip, BooleanSupplier cancelled) throws Exception {
        var result = new VoskAlternatives();
        readFrames(context, clip, true, cancelled, result::add);
        return result.decoded();
    }

    private interface ResultPart { void accept(String json) throws Exception; }

    private void readFrames(Context context, PcmClip clip, boolean alternatives, BooleanSupplier cancelled,
                            ResultPart output) throws Exception {
        load(context, cancelled);
        byte[] chunk = new byte[8000];
        try (Recognizer recognizer = new Recognizer(model, PcmClip.RATE)) {
            if (alternatives) recognizer.setMaxAlternatives(3);
            for (int start = 0; start < clip.length; start += chunk.length) {
                if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
                int count = clip.copyChunk(start, chunk);
                if (recognizer.acceptWaveForm(chunk, count)) output.accept(recognizer.getResult());
            }
            if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
            output.accept(recognizer.getFinalResult());
        } finally {
            Arrays.fill(chunk, (byte) 0);
        }
    }

    void load(Context context, BooleanSupplier cancelled) throws Exception {
        if (model == null) {
            LibVosk.vosk_set_log_level(-1);
            Path path = context.getCacheDir().toPath().resolve("vosk-ru-0.22");
            Path marker = path.resolve(".ready");
            synchronized (MODEL_INSTALL) {
                if (!Files.exists(marker)) {
                    copyModel(context.getAssets(), "ru-vosk", path, cancelled);
                    Files.createFile(marker);
                }
            }
            if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
            model = new Model(path.toString());
        }
    }

    private static void append(StringBuilder words, String response) throws Exception {
        String text = new JSONObject(response).optString("text", "").trim();
        if (!text.isEmpty()) {
            if (words.length() != 0) words.append(' ');
            words.append(text);
        }
    }

    private static void copyModel(AssetManager assets, String source, Path target,
                                  BooleanSupplier cancelled) throws IOException {
        if (cancelled.getAsBoolean()) throw new IOException("Cancelled");
        String[] children = assets.list(source);
        if (children != null && children.length > 0) {
            Files.createDirectories(target);
            for (String child : children) copyModel(assets, source + "/" + child, target.resolve(child), cancelled);
        } else {
            try (var input = assets.open(source)) {
                Files.copy(input, target, StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    @Override public void close() {
        if (model != null) {
            model.close();
            model = null;
        }
    }
}
