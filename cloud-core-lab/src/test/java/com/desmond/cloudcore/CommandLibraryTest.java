package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.json.JSONException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CommandLibraryTest {
    @Test public void generatedAssetClassifiesIndependentPositivePhrasesInTheExtendedProfile() throws Exception {
        var engine = loadAsset();
        assertEquals(3, engine.libraryVersion);
        try (var cases = holdout("positive")) {
            int accepted = 0, strict = 0;
            for (String line; (line = cases.readLine()) != null;) {
                var item = line.split("\t", -1);
                var outcomes = engine.evaluate(item[1], 85);
                assertEquals(item[1], item[0], outcomes[1].decision().intent().id());
                assertEquals(outcomes[1].decision(), outcomes[2].decision());
                if (outcomes[0].decision().intent().id().equals(item[0])) strict++;
                accepted++;
            }
            assertEquals(12, accepted);
            assertEquals(3, strict);
        }
    }

    @Test public void independentNegativesAreRejectedAcrossAllProfiles() throws Exception {
        var engine = loadAsset();
        try (var cases = holdout("negative")) {
            int rejected = 0;
            for (String line; (line = cases.readLine()) != null;) {
                var item = line.split("\t", -1);
                String transcript = item[1].equals("<silence>") ? "" : item[1];
                for (var outcome : engine.evaluate(transcript, 80)) {
                    assertEquals(item[1], item[0], outcome.decision().intent().id());
                    assertNull(item[1], outcome.candidate());
                }
                rejected++;
            }
            assertEquals(12, rejected);
        }
    }

    @Test public void rejectsUnsupportedLibraryVersionAndCannotAdmitWithMissingLibrary() {
        byte[] invalid = "{\"schemaVersion\":2,\"libraryVersion\":1}".getBytes(StandardCharsets.UTF_8);
        assertThrows(JSONException.class, () -> CommandLibrary.load(new ByteArrayInputStream(invalid)));
        var engine = new IntentEngine(0, java.util.List.of());
        for (var outcome : engine.evaluate("Джарвис, сообщения", 85)) {
            assertEquals(IntentEngine.Reason.LIBRARY_UNAVAILABLE, outcome.decision().reason());
            assertEquals(IntentEngine.Intent.NONE, outcome.decision().intent());
        }
    }

    private static IntentEngine loadAsset() throws Exception {
        try (var input = RuntimeEnvironment.getApplication().getAssets().open(CommandLibrary.ASSET)) {
            return CommandLibrary.load(input);
        }
    }

    private static BufferedReader holdout(String split) {
        var input = CommandLibraryTest.class.getResourceAsStream("/" + split + ".tsv");
        return new BufferedReader(new InputStreamReader(java.util.Objects.requireNonNull(input), StandardCharsets.UTF_8));
    }
}
