package com.desmond.cloudcore;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import org.json.JSONException;
import org.json.JSONObject;

/** Stores only the explicitly saved HTTPS origin and its separate gateway credential. */
final class GatewayCredentials {
    private static final String ALIAS = "cloud-core-lab-gateway-v1";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final String ENTRY = "ciphertext";
    private static final int IV_BYTES = 12;
    private final Context context;
    private final SharedPreferences preferences;

    record Values(String origin, String token) {
        Values {
            if (origin.length() > 512 || !token.matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid gateway credentials");
            }
            CloudClient.endpoint(origin);
        }
    }

    GatewayCredentials(Context context) {
        this.context = context;
        preferences = context.getSharedPreferences("gateway_credentials", Context.MODE_PRIVATE);
    }

    boolean hasSaved() {
        return preferences.contains(ENTRY);
    }

    void save(Values values) throws GeneralSecurityException, IOException, JSONException {
        requireSecureScreen();
        KeyStore keys = keystore();
        SecretKey key = (SecretKey) keys.getKey(ALIAS, null);
        if (key == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setKeySize(256)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setUnlockedDeviceRequired(true)
                    .build());
            key = generator.generateKey();
        }
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        if (iv.length != IV_BYTES) throw new GeneralSecurityException("Invalid IV length");
        byte[] clear = new JSONObject().put("origin", values.origin()).put("token", values.token())
                .toString().getBytes(StandardCharsets.UTF_8);
        try {
            byte[] encrypted = cipher.doFinal(clear);
            byte[] result = Arrays.copyOf(iv, IV_BYTES + encrypted.length);
            System.arraycopy(encrypted, 0, result, IV_BYTES, encrypted.length);
            if (!preferences.edit().putString(ENTRY, Base64.encodeToString(result, Base64.NO_WRAP)).commit()) {
                throw new IOException("Credentials could not be saved");
            }
        } finally {
            Arrays.fill(clear, (byte) 0);
        }
    }

    Values load() throws GeneralSecurityException, IOException, JSONException {
        requireSecureScreen();
        String stored = preferences.getString(ENTRY, null);
        if (stored == null || stored.length() > 4096) throw new IOException("No saved gateway credentials");
        byte[] data = Base64.decode(stored, Base64.NO_WRAP);
        SecretKey key = (SecretKey) keystore().getKey(ALIAS, null);
        if (data.length <= IV_BYTES || key == null) throw new IOException("Gateway credentials unavailable");
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, data, 0, IV_BYTES));
        byte[] clear = cipher.doFinal(data, IV_BYTES, data.length - IV_BYTES);
        try {
            JSONObject values = new JSONObject(new String(clear, StandardCharsets.UTF_8));
            return new Values(values.getString("origin"), values.getString("token"));
        } finally {
            Arrays.fill(clear, (byte) 0);
        }
    }

    void forget() throws GeneralSecurityException, IOException {
        keystore().deleteEntry(ALIAS);
        if (!preferences.edit().remove(ENTRY).commit()) throw new IOException("Gateway entry could not be removed");
    }

    private void requireSecureScreen() throws GeneralSecurityException {
        KeyguardManager screen = context.getSystemService(KeyguardManager.class);
        if (screen == null || !screen.isDeviceSecure() || screen.isDeviceLocked()) {
            throw new GeneralSecurityException("Unlocked device with secure screen required");
        }
    }

    private static KeyStore keystore() throws GeneralSecurityException, IOException {
        KeyStore keys = KeyStore.getInstance("AndroidKeyStore");
        keys.load(null);
        return keys;
    }
}
