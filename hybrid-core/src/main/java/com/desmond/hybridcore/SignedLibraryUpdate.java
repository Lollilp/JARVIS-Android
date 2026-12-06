package com.desmond.hybridcore;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import org.bouncycastle.math.ec.rfc8032.Ed25519;
import org.json.JSONException;

/** Verifies the exact bytes of a bounded, versioned library bundle before parsing its JSON. */
final class SignedLibraryUpdate {
    static final int APP_PROTOCOL = 1;
    static final int MAX_JSON_BYTES = 64 * 1024;
    private static final byte[] DOMAIN = "JARVIS-LANGUAGE-LIBRARY-V2".getBytes(StandardCharsets.US_ASCII);
    private static final int SHA256_BYTES = 32;
    private static final int SIGNATURE_BYTES = 64;
    private static final int MANIFEST_BYTES = DOMAIN.length + 5 * Integer.BYTES + SHA256_BYTES;
    static final int MAX_BUNDLE_BYTES = MANIFEST_BYTES + SIGNATURE_BYTES + MAX_JSON_BYTES;
    private static final byte[] TRUST_KEY = keyBytes("6b36f4168dd4b534fd263011208fa5e7a38b1258a9a697d6ca92ec8489827db2");

    static byte[] trustedKey() {
        return TRUST_KEY.clone();
    }

    static byte[] manifest(int schema, int minProtocol, int maxProtocol, int version, int jsonLength, byte[] digest) {
        return ByteBuffer.allocate(MANIFEST_BYTES).put(DOMAIN).putInt(schema).putInt(minProtocol)
                .putInt(maxProtocol).putInt(version).putInt(jsonLength).put(digest).array();
    }

    static IntentEngine verify(byte[] key, byte[] bundle, IntentEngine builtIn)
            throws GeneralSecurityException, JSONException, IOException {
        if (bundle.length > MAX_BUNDLE_BYTES) throw new GeneralSecurityException("Library bundle too large");
        try (var in = new DataInputStream(new ByteArrayInputStream(bundle))) {
            byte[] domain = new byte[DOMAIN.length];
            in.readFully(domain);
            int schema = in.readInt(), min = in.readInt(), max = in.readInt(), version = in.readInt(), length = in.readInt();
            if (!Arrays.equals(domain, DOMAIN) || schema != 1 || min < 1 || min > APP_PROTOCOL
                    || max < APP_PROTOCOL || version <= 0 || length <= 0 || length > MAX_JSON_BYTES
                    || bundle.length != MANIFEST_BYTES + SIGNATURE_BYTES + length) {
                throw new GeneralSecurityException("Incompatible library bundle");
            }
            byte[] digest = new byte[SHA256_BYTES], signature = new byte[SIGNATURE_BYTES], json = new byte[length];
            in.readFully(digest);
            in.readFully(signature);
            in.readFully(json);
            byte[] manifest = manifest(schema, min, max, version, length, digest);
            if (key.length != Ed25519.PUBLIC_KEY_SIZE || !Ed25519.validatePublicKeyFull(key, 0)
                    || !Ed25519.verify(signature, 0, key, 0, manifest, 0, manifest.length)
                    || !MessageDigest.isEqual(digest, sha256(json))) {
                throw new GeneralSecurityException("Library signature or integrity check failed");
            }
            var library = CommandLibrary.load(new ByteArrayInputStream(json));
            if (version != library.libraryVersion || !library.compatibleUpdateOf(builtIn)) {
                throw new GeneralSecurityException("Incompatible routes in library");
            }
            return library;
        }
    }

    static byte[] sha256(byte[] bytes) throws GeneralSecurityException {
        return MessageDigest.getInstance("SHA-256").digest(bytes);
    }

    private static byte[] keyBytes(String hex) {
        byte[] raw = new byte[hex.length() / 2];
        for (int i = 0; i < raw.length; i++) raw[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        return raw;
    }
}
