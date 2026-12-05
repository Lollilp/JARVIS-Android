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
        try (var source = getClass().getResourceAsStream("/library-v5.jarlib")) {
            assertNotNull(source);
            bytes = LanguageLibraryStore.readLimited(source, SignedLibraryUpdate.MAX_BUNDLE_BYTES);
        }
        var builtIn = builtIn();
        var installed = SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), bytes, builtIn);
        assertEquals(5, installed.libraryVersion);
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

    @Test public void v5RecoversTheSingularCommandWithoutImprovingItsLiteralAsrScore() throws Exception {
        var store = new LanguageLibraryStore(folder.getRoot().toPath(), builtIn(), SignedLibraryUpdate.trustedKey());
        store.install(publicBundle("library-v4.jarlib"));
        String regression = "джарвис покажи новое сообщение";
        assertEquals(IntentEngine.Reason.UNSUPPORTED_COMMAND,
                store.current().engine().evaluate(regression, 85)[1].decision().reason());
        var v5 = store.install(publicBundle("library-v5.jarlib")).engine();
        var score = LabScore.evaluate(LabScore.Scenario.INBOX_DYNAMIC_V4, regression).score();
        assertEquals(2, score.errors());
        assertEquals(4, score.referenceWords());
        for (String phrase : new String[]{regression, "джарвис покажи новые сообщения"}) {
            var outcomes = v5.evaluate(phrase, 85);
            assertEquals(IntentEngine.Reason.UNSUPPORTED_COMMAND, outcomes[0].decision().reason());
            assertEquals(IntentEngine.Reason.INFLECTED_FORM, outcomes[1].decision().reason());
            assertEquals("SMART_INBOX", IntentRouter.plan(outcomes).orElseThrow().intentId());
        }
        assertEquals(4, store.rollback().engine().libraryVersion);
        assertEquals(5, store.current().highest());
        assertThrows(GeneralSecurityException.class, () -> store.install(publicBundle("library-v5.jarlib")));
    }

    @Test public void v5RunsIndependentPositiveAndNegativeAgreementCasesAcrossTheFourIntents() throws Exception {
        var v5 = SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), publicBundle("library-v5.jarlib"), builtIn());
        var positive = java.util.Map.of("прочитай непрочитанное сообщение", "SMART_INBOX",
                "проверь входящее сообщение", "SMART_INBOX", "скажи текущее время", "SHOW_TIME",
                "подскажи текущую дату", "SHOW_DATE", "назови сегодняшнюю дату", "SHOW_DATE",
                "покажи текущий заряд батареи", "BATTERY_STATUS", "подскажи текущий уровень заряда", "BATTERY_STATUS");
        for (var item : positive.entrySet()) {
            var outcomes = v5.evaluate("Джарвис, " + item.getKey(), 85);
            assertEquals(item.getValue(), IntentRouter.plan(outcomes).orElseThrow().intentId());
            assertEquals(IntentEngine.Reason.INFLECTED_FORM, outcomes[1].decision().reason());
        }
        var negatives = java.util.Map.ofEntries(
                java.util.Map.entry("Джарвис, посмотри новое сообщения", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                java.util.Map.entry("Джарвис, прочитай непрочитанные сообщение", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                java.util.Map.entry("Джарвис, скажи текущую время", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                java.util.Map.entry("Джарвис, подскажи сегодняшний дату", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                java.util.Map.entry("Джарвис, покажи текущее заряд батареи", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                java.util.Map.entry("Джарвис, покрути облачные настройки", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                java.util.Map.entry("Джарвис, посмотри новые сообщения пожалуйста", IntentEngine.Reason.EXTRA_WORDS),
                java.util.Map.entry("Джервис, прочитай непрочитанное сообщение", IntentEngine.Reason.NAME_REQUIRED),
                java.util.Map.entry("Джарвис, не прочитай непрочитанные сообщения", IntentEngine.Reason.NEGATION),
                java.util.Map.entry("Джарвис, покажи новое сообщение заряд батареи", IntentEngine.Reason.CONFLICT));
        for (var item : negatives.entrySet()) {
            var outcomes = v5.evaluate(item.getKey(), 80);
            assertFalse(item.getKey(), IntentRouter.plan(outcomes).isPresent());
            for (int i = 0; i < IntentEngine.Profile.SEMANTIC.ordinal(); i++) {
                var outcome = outcomes[i];
                assertEquals(item.getKey(), item.getValue(), outcome.decision().reason());
                assertEquals(IntentEngine.Intent.NONE, outcome.decision().intent());
            }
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

    private byte[] publicBundle(String asset) throws IOException {
        try (var input = getClass().getResourceAsStream("/" + asset)) {
            assertNotNull(input);
            return LanguageLibraryStore.readLimited(input, SignedLibraryUpdate.MAX_BUNDLE_BYTES);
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
