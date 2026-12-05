package com.desmond.cloudcore;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.Signature;
import org.json.JSONException;

/** Offline prototype. The calling layer must provide a separately pinned language-library trust key. */
final class SignedLibraryUpdate {
    private static final byte[] DOMAIN = "JARVIS-LANGUAGE-LIBRARY-V1".getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_BYTES = 64 * 1024;
    private static final int SHA256_BYTES = 32;
    private static final int SIGNATURE_BYTES = 64;

    static byte[] manifest(int version, int jsonLength, byte[] sha256) {
        return ByteBuffer.allocate(DOMAIN.length + Integer.BYTES * 2 + SHA256_BYTES)
                .put(DOMAIN).putInt(version).putInt(jsonLength).put(sha256).array();
    }

    static IntentEngine verify(PublicKey trustKey, int version, byte[] json, byte[] digest, byte[] signature)
            throws GeneralSecurityException, JSONException, IOException {
        if (version <= 0 || json.length == 0 || json.length > MAX_BYTES
                || digest.length != SHA256_BYTES || signature.length != SIGNATURE_BYTES) {
            throw new GeneralSecurityException("Invalid language library envelope");
        }
        byte[] snapshot = json.clone();
        byte[] expected = digest.clone();
        var verifier = Signature.getInstance("Ed25519");
        verifier.initVerify(trustKey);
        verifier.update(manifest(version, snapshot.length, expected));
        if (!verifier.verify(signature.clone())
                || !MessageDigest.isEqual(expected, MessageDigest.getInstance("SHA-256").digest(snapshot))) {
            throw new GeneralSecurityException("Language library integrity check failed");
        }
        var library = CommandLibrary.load(new ByteArrayInputStream(snapshot));
        if (version != library.libraryVersion) throw new GeneralSecurityException("Language library version mismatch");
        return library;
    }

    /** Single-process activation and one-step rollback. The version floor survives rollback. */
    static final class Slots {
        private final PublicKey trustKey;
        private IntentEngine active;
        private IntentEngine previous;
        private int highWater;

        Slots(PublicKey trustKey, IntentEngine builtIn) {
            this.trustKey = trustKey;
            active = builtIn;
            highWater = builtIn.libraryVersion;
        }

        synchronized IntentEngine active() { return active; }
        synchronized int highWater() { return highWater; }

        synchronized void install(int version, byte[] json, byte[] digest, byte[] signature)
                throws GeneralSecurityException, JSONException, IOException {
            if (version <= highWater) throw new GeneralSecurityException("Stale language library version");
            IntentEngine candidate = verify(trustKey, version, json, digest, signature);
            previous = active;
            active = candidate;
            highWater = version;
        }

        synchronized boolean rollback() {
            if (previous == null) return false;
            active = previous;
            previous = null;
            return true;
        }
    }
}
