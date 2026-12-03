package com.desmond.gptwake;

import android.content.Context;
import android.net.Uri;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.security.MessageDigest;
import java.util.Locale;

/** Imports exactly the approved personal WAV, without publishing it or granting storage access. */
public final class GreetingStore {
    private static final int SIZE = 203120;
    private static final String SHA256 = "0fbeaa503b0eefa7cab227d5ad03d7ca2e0b6ebf74e6daa546d699d62bde50fd";
    static File file(Context c) { return new File(c.getFilesDir(), "approved-greeting.wav"); }
    public static boolean installed(Context c) { return file(c).length() == SIZE; }
    public static boolean importApproved(Context c, Uri uri) {
        try (InputStream in = c.getContentResolver().openInputStream(uri)) {
            if (in == null) return false;
            ByteArrayOutputStream out = new ByteArrayOutputStream(SIZE);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) {
                if (n == 0) continue;
                if (out.size() + n > SIZE) return false;
                out.write(buf, 0, n);
            }
            byte[] data = out.toByteArray();
            if (!matchesApproved(data)) return false;
            AtomicFile target = new AtomicFile(file(c));
            FileOutputStream stream = null;
            try {
                stream = target.startWrite();
                stream.write(data);
                target.finishWrite(stream);
                return true;
            } catch (Exception error) {
                if (stream != null) target.failWrite(stream);
                return false;
            }
        } catch (Exception error) { return false; }
    }
    static boolean matchesApproved(byte[] data) throws Exception {
        if (data.length != SIZE) return false;
        StringBuilder hex = new StringBuilder(64);
        for (byte b : MessageDigest.getInstance("SHA-256").digest(data)) {
            hex.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return SHA256.equals(hex.toString());
    }
    private GreetingStore() {}
}
