package io.jarvis.c63graphlab;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

final class Inputs {
    static final String MODEL = "denis.onnx";
    static final String CONFIG = "denis.json";
    static final String PART = "incoming.part";
    static final Pin DENIS = new Pin(63_221_984, "879bc365cb14d1380e3f5ed6044162ccf54c99f6161871569b7f830aec3ce841");
    static final Pin JSON = new Pin(6_196, "5891b94580ae739a8cdc5d17591db6800333f85164d13599aca893883d99b9eb");
    static final Pin ORT = new Pin(21_688_920, "994848008526a934dfb579ac773b00e5867929234852b061005d45aacaee9533");
    private static final long MIB = 1_048_576;

    private Inputs() {}

    static String preflight(int api, boolean arm64, boolean lowMemory, long availableMemory, long freeStorage) {
        if (api < 32 || !arm64) return "REQUIRES_ARM64_API32";
        if (lowMemory || availableMemory < 384 * MIB) return "NOT_ENOUGH_RAM";
        if (freeStorage < 128 * MIB) return "NOT_ENOUGH_STORAGE";
        return null;
    }

    static final class Pin {
        final int bytes;
        final byte[] digest;

        Pin(int bytes, String sha256) {
            this.bytes = bytes;
            this.digest = new byte[32];
            for (int i = 0; i < digest.length; i++) {
                digest[i] = (byte) Integer.parseInt(sha256.substring(i * 2, i * 2 + 2), 16);
            }
        }

        private void verify(InputStream in, OutputStream out) throws IOException {
            MessageDigest sha;
            try { sha = MessageDigest.getInstance("SHA-256"); }
            catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
            DigestInputStream hashing = new DigestInputStream(in, sha);
            byte[] buffer = new byte[65536];
            long total = 0;
            for (int count; (count = hashing.read(buffer)) != -1;) {
                total += count;
                if (total > bytes) throw new IOException("size");
                if (out != null) out.write(buffer, 0, count);
            }
            if (total != bytes || !MessageDigest.isEqual(digest, sha.digest())) throw new IOException("pin");
        }

        void check(Path file) throws IOException {
            if (Files.size(file) != bytes) throw new IOException("size");
            try (InputStream in = Files.newInputStream(file)) { verify(in, null); }
        }

        void install(InputStream in, Path cache, String name) throws IOException {
            Path temp = cache.resolve(PART);
            try {
                try (OutputStream out = Files.newOutputStream(temp)) { verify(in, out); }
                Files.move(temp, cache.resolve(name), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        }
    }
}
