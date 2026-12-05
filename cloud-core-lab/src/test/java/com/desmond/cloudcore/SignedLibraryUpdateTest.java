package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.util.Arrays;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class SignedLibraryUpdateTest {
    @Rule public TemporaryFolder folder = new TemporaryFolder();

    @Test public void publicChannelBundleVerifiesWithTheProductionPinAndExtendsMorphology() throws Exception {
        byte[] bytes;
        try (var source = getClass().getResourceAsStream("/latest.jarlib")) {
            assertNotNull(source);
            bytes = LanguageLibraryStore.readLimited(source, SignedLibraryUpdate.MAX_BUNDLE_BYTES);
        }
        var builtIn = builtIn();
        var installed = SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), bytes, builtIn);
        assertEquals(4, installed.libraryVersion);
        assertFalse(IntentRouter.plan(builtIn.evaluate("Джарвис, покажи новые сообщения", 85)).isPresent());
        var route = IntentRouter.plan(installed.evaluate("Джарвис, покажи новые сообщения", 85)).orElseThrow();
        assertEquals("SMART_INBOX", route.intentId());
        assertEquals(IntentRouter.Mode.DIAGNOSTIC, route.mode());
        assertEquals(IntentEngine.Intent.NONE,
                installed.evaluate("Джарвис, покажи новые сообщения", 85)[0].decision().intent());
        for (String rejected : new String[]{"Дарвис, покажи новые сообщения", "Джарвис, не покажи новые сообщения",
                "Джарвис, покажи новые сообщения или заряд батареи", "Джарвис, сообщеня"}) {
            assertFalse(rejected, IntentRouter.plan(installed.evaluate(rejected, 85)).isPresent());
        }
    }

    @Test public void rejectsTamperingWrongKeyIncompatibleProtocolsAndChangesToStrictOrConflictingRoutes() throws Exception {
        var key = key();
        var builtIn = builtIn();
        var store = new LanguageLibraryStore(folder.getRoot().toPath(), builtIn, raw(key));
        byte[] valid = bundle(key, 4, 1, body(4));
        byte[] altered = valid.clone();
        altered[altered.length - 2] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> store.install(altered));
        altered[altered.length - 2] ^= 1;
        altered[altered.length - body(4).length - 1] ^= 1;
        assertThrows(GeneralSecurityException.class, () -> store.install(altered));
        assertThrows(GeneralSecurityException.class, () -> store.install(bundle(key(), 4, 1, body(4))));
        assertThrows(GeneralSecurityException.class, () -> store.install(bundle(key, 4, 2, body(4))));
        assertThrows(GeneralSecurityException.class, () -> store.install(bundle(key, 5, 1, body(4))));
        for (String added : new String[]{"несуществующая строгая фраза", "заряд батареи", "сообщения заряд батареи"}) {
            var changed = new JSONObject(new String(body(4), StandardCharsets.UTF_8));
            var inbox = command(changed, "SMART_INBOX");
            inbox.getJSONArray(added.startsWith("несуществующая") ? "strict" : "alternatives").put(added);
            assertThrows(GeneralSecurityException.class, () -> store.install(bundle(key, 4, 1,
                    changed.toString().getBytes(StandardCharsets.UTF_8))));
        }
        assertEquals(3, store.current().engine().libraryVersion);
    }

    @Test public void retainsLastWorkingLibraryAcrossRestartOfflineCorruptionAndRollback() throws Exception {
        var key = key();
        Path directory = folder.getRoot().toPath();
        var store = new LanguageLibraryStore(directory, builtIn(), raw(key));
        byte[] update4 = bundle(key, 4, 1, body(4)), update5 = bundle(key, 5, 1, body(5));
        assertEquals(4, store.install(update4).engine().libraryVersion);
        assertEquals(5, store.install(update5).engine().libraryVersion);
        store = new LanguageLibraryStore(directory, builtIn(), raw(key));
        final var restarted = store;
        assertEquals(5, restarted.current().engine().libraryVersion);
        assertThrows(SocketTimeoutException.class, () -> restarted.update(() -> { throw new SocketTimeoutException(); }));
        assertEquals(5, restarted.current().engine().libraryVersion);
        Files.write(directory.resolve("v5.jarlib"), new byte[]{1, 2, 3});
        assertTrue(restarted.current().usingFallback());
        assertEquals(4, restarted.current().engine().libraryVersion);
        assertEquals(5, restarted.current().highest());
        assertEquals(4, restarted.rollback().engine().libraryVersion);
        assertEquals(5, restarted.current().highest());
        assertThrows(GeneralSecurityException.class, () -> restarted.install(update5));
        assertEquals(3, restarted.rollback().engine().libraryVersion);
        assertThrows(GeneralSecurityException.class, () -> restarted.install(update4));
    }

    @Test public void interruptedReplacementAndCorruptJournalFailClosed() throws Exception {
        var key = key();
        Path directory = folder.getRoot().toPath();
        var store = new LanguageLibraryStore(directory, builtIn(), raw(key));
        store.install(bundle(key, 4, 1, body(4)));
        Path obstruction = Files.createDirectory(directory.resolve("v5.jarlib"));
        Files.writeString(obstruction.resolve("blocked"), "cannot replace this directory");
        assertThrows(IOException.class, () -> store.install(bundle(key, 5, 1, body(5))));
        assertEquals(4, store.current().engine().libraryVersion);
        Files.write(directory.resolve("library-state"), new byte[]{4, 0});
        assertEquals(3, store.current().engine().libraryVersion);
        assertTrue(store.current().damaged());
        assertThrows(IOException.class, () -> store.install(bundle(key, 6, 1, body(6))));
    }

    private static KeyPair key() throws Exception {
        return KeyPairGenerator.getInstance("Ed25519").generateKeyPair();
    }

    private static byte[] raw(KeyPair key) {
        byte[] der = key.getPublic().getEncoded();
        return Arrays.copyOfRange(der, der.length - 32, der.length);
    }

    private static byte[] body(int version) throws Exception {
        try (var input = RuntimeEnvironment.getApplication().getAssets().open(CommandLibrary.ASSET)) {
            var json = new JSONObject(new String(LanguageLibraryStore.readLimited(input, SignedLibraryUpdate.MAX_JSON_BYTES),
                    StandardCharsets.UTF_8));
            return json.put("libraryVersion", version).toString().getBytes(StandardCharsets.UTF_8);
        }
    }

    private static IntentEngine builtIn() throws Exception {
        try (var input = RuntimeEnvironment.getApplication().getAssets().open(CommandLibrary.ASSET)) {
            return CommandLibrary.load(input);
        }
    }

    private static JSONObject command(JSONObject library, String id) throws Exception {
        var items = library.getJSONArray("commands");
        for (int i = 0; i < items.length(); i++) {
            if (id.equals(items.getJSONObject(i).getString("id"))) return items.getJSONObject(i);
        }
        throw new AssertionError(id);
    }

    private static byte[] bundle(KeyPair key, int version, int protocol, byte[] json) throws Exception {
        var manifest = SignedLibraryUpdate.manifest(1, protocol, protocol, version, json.length,
                SignedLibraryUpdate.sha256(json));
        var signer = Signature.getInstance("Ed25519");
        signer.initSign(key.getPrivate());
        signer.update(manifest);
        var output = new ByteArrayOutputStream();
        output.write(manifest);
        output.write(signer.sign());
        output.write(json);
        return output.toByteArray();
    }
}
