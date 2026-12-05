package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class SemanticProfileTest {
    @Rule public TemporaryFolder files = new TemporaryFolder();

    @Test public void acceptsV6AfterRollbackToV3WithAHighestAcceptedVersionOfV5() throws Exception {
        var path = files.getRoot().toPath();
        var base = builtIn();
        var key = SignedLibraryUpdate.trustedKey();
        var store = new LanguageLibraryStore(path, base, key);
        store.install(bundle("library-v5.jarlib"));
        assertEquals(3, store.rollback().engine().libraryVersion);
        assertEquals(5, store.current().highest());
        var reopened = new LanguageLibraryStore(path, base, key);
        assertEquals(6, reopened.install(bundle("latest.jarlib")).engine().libraryVersion);
        assertEquals(6, reopened.current().highest());
        assertThrows(java.security.GeneralSecurityException.class, () -> reopened.install(bundle("library-v5.jarlib")));
        assertThrows(java.security.GeneralSecurityException.class, () -> reopened.install(bundle("latest.jarlib")));
    }

    @Test public void comparesFourProfilesOnTheSameHeldOutTranscriptsWithoutDispatchingProjections() throws Exception {
        var engine = activeV6();
        var counters = TrialStats.profileCounters();
        try (var fixture = getClass().getResourceAsStream("/semantic.tsv")) {
            assertNotNull(fixture);
            var reader = new BufferedReader(new InputStreamReader(fixture, StandardCharsets.UTF_8));
            for (String line; (line = reader.readLine()) != null;) {
                var row = line.split("\t", 2);
                boolean clarify = row[0].equals("CLARIFICATION_REQUIRED");
                var expected = clarify ? IntentEngine.Intent.NONE : new IntentEngine.Intent(row[0]);
                var outcomes = engine.evaluate(row[1], 85);
                var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
                assertEquals(row[1], expected, semantic.intent());
                if (clarify) assertEquals(IntentEngine.Reason.CLARIFICATION_REQUIRED, semantic.reason());
                if (clarify || semantic.reason() == IntentEngine.Reason.SEMANTIC_HYPOTHESIS) {
                    assertFalse(row[1], IntentRouter.plan(outcomes).isPresent());
                }
                for (int i = 0; i < counters.length; i++) counters[i].add(expected, outcomes[i]);
            }
        }
        long[] expectedCorrect = {16, 20, 20, 24};
        for (int i = 0; i < counters.length; i++) {
            var counts = counters[i];
            assertEquals(24, counts.total());
            assertEquals(expectedCorrect[i], counts.correct);
            assertEquals(0, counts.falseAccepts);
            assertEquals(24 - expectedCorrect[i], counts.falseRejects);
        }
        assertEquals(Long.valueOf(1), counters[3].rejectionReasons.get(IntentEngine.Reason.CLARIFICATION_REQUIRED));
    }

    @Test public void distinguishesAgreementAmbiguityAndSafetyOnUnchangedAsrText() throws Exception {
        var engine = activeV6();
        var cases = Map.ofEntries(
                Map.entry("Джарвис, покажи новое сообщения", IntentEngine.Reason.AGREEMENT_MISMATCH),
                Map.entry("Джарвис, открой входящие сообщи время", IntentEngine.Reason.CONFLICT),
                Map.entry("Джарвис, сообщи текущие данные", IntentEngine.Reason.CLARIFICATION_REQUIRED),
                Map.entry("Джарвис, удали входящие", IntentEngine.Reason.UNSUPPORTED_COMMAND),
                Map.entry("Джарвис, открой входящие пожалуйста", IntentEngine.Reason.EXTRA_WORDS),
                Map.entry("Джарвис, сообщения пожалуйста", IntentEngine.Reason.EXTRA_WORDS),
                Map.entry("Джарвис, не открой входящие", IntentEngine.Reason.NEGATION),
                Map.entry("Дарвис, открой входящие", IntentEngine.Reason.NAME_REQUIRED));
        for (var item : cases.entrySet()) {
            var outcomes = engine.evaluate(item.getKey(), 80);
            assertEquals(item.getKey(), item.getValue(), outcomes[3].decision().reason());
            assertFalse(item.getKey(), IntentRouter.plan(outcomes).isPresent());
        }
        var exact = engine.evaluate("джарвис покажи новое сообщения", 85);
        assertEquals(GrammarEvidence.AGREEMENT_MISMATCH, GrammarEvidence.from(exact));
        assertNull(exact[2].candidate());
        var grammatical = engine.evaluate("джарвис покажи новые сообщения", 85);
        assertEquals(GrammarEvidence.APPROVED_TEMPLATE, GrammarEvidence.from(grammatical));
    }

    @Test public void metadataCannotDeclareUnknownActionsOrSuppressAnExistingAllowedPhrase() throws Exception {
        var valid = new org.json.JSONObject("{\"schemaVersion\":1,\"libraryVersion\":6,\"commands\":[{"
                + "\"id\":\"SMART_INBOX\",\"strict\":[\"сообщения\"],\"morphology\":[],"
                + "\"synonyms\":[],\"alternatives\":[],\"phonetic\":[],\"fuzzy\":[]}]}");
        for (var added : Map.of(
                "agreementMismatches", "[\"сообщения\"]",
                "semanticFrames", "[{\"id\":\"SMART_INBOX\",\"actions\":[\"удали\"],\"objects\":[\"сообщения\"]}]").entrySet()) {
            var config = new org.json.JSONObject(valid.toString()).put(added.getKey(), new org.json.JSONArray(added.getValue()));
            var bytes = config.toString().getBytes(StandardCharsets.UTF_8);
            assertThrows(org.json.JSONException.class, () -> CommandLibrary.load(new java.io.ByteArrayInputStream(bytes)));
        }
    }

    static IntentEngine activeV6() throws Exception {
        return SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), bundle("latest.jarlib"), builtIn());
    }

    private static IntentEngine builtIn() throws Exception {
        try (var file = RuntimeEnvironment.getApplication().getAssets().open(CommandLibrary.ASSET)) {
            return CommandLibrary.load(file);
        }
    }

    private static byte[] bundle(String name) throws Exception {
        try (var input = SemanticProfileTest.class.getResourceAsStream("/" + name)) {
            assertNotNull(input);
            return LanguageLibraryStore.readLimited(input, SignedLibraryUpdate.MAX_BUNDLE_BYTES);
        }
    }
}
