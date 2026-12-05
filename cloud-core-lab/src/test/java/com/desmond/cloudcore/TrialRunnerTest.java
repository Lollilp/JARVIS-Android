package com.desmond.cloudcore;

import static org.junit.Assert.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class TrialRunnerTest {
    private static PcmClip clip() {
        byte[] pcm = new byte[PcmClip.MIN_BYTES];
        Arrays.fill(pcm, (byte) 1);
        return new PcmClip(pcm, pcm.length);
    }

    @Test public void comparePassesUnchangedBytesAcrossVoskAndCloudChunkBoundariesAndWipesThem() {
        int length = 18_026;
        byte[] backing = new byte[length + 10];
        for (int i = 0; i < backing.length; i++) backing[i] = (byte) (i % 251);
        byte[] expected = Arrays.copyOf(backing, length);
        PcmClip input = new PcmClip(backing, length);
        var results = new ArrayList<TrialRunner.Result>();
        TrialRunner.run(TrialRunner.Mode.COMPARE, TrialRunner.Variant.values(), LabScore.Scenario.GREETING, input,
                local -> {
                    assertSame(input, local);
                    byte[] buffer = new byte[8000];
                    var delivered = new ByteArrayOutputStream();
                    for (int offset = 0; offset < local.length; offset += buffer.length) {
                        delivered.write(buffer, 0, local.copyChunk(offset, buffer));
                    }
                    assertArrayEquals(expected, delivered.toByteArray());
                    return "Привет, Джарвис!";
                }, (remote, variant) -> {
                    assertSame(input, remote);
                    var delivered = new ByteArrayOutputStream();
                    for (int offset = 0; offset < remote.length; offset += 8192) {
                        try {
                            remote.writeChunk(delivered, offset, 8192);
                        } catch (java.io.IOException impossible) {
                            throw new AssertionError(impossible);
                        }
                    }
                    assertArrayEquals(expected, delivered.toByteArray());
                    return new TrialRunner.CloudReply("привет джарвис", true, 3, 5, 0, false, 0);
                }, EngineTestLibrary.ENGINE, 85, () -> false, results::add);
        assertEquals(4, results.size());
        assertNull(results.get(0).variant());
        assertEquals("Привет, Джарвис!", results.get(0).recognition().raw());
        assertEquals("привет джарвис", results.get(0).recognition().normalized());
        assertEquals(TrialRunner.Variant.VOCABULARY, results.get(3).variant());
        assertTrue(results.get(1).cloud().mock());
        assertArrayEquals(new byte[backing.length], backing);
    }

    @Test public void localNeverUsesNetworkAndCompareKeepsLocalResultWhenOffline() {
        var results = new ArrayList<TrialRunner.Result>();
        TrialRunner.run(TrialRunner.Mode.LOCAL, TrialRunner.Variant.values(), LabScore.Scenario.NAME,
                clip(), pcm -> "джарвис", (pcm, v) -> { throw new AssertionError(); },
                EngineTestLibrary.ENGINE, 85, () -> false, results::add);
        assertEquals(1, results.size());
        results.clear();
        TrialRunner.run(TrialRunner.Mode.COMPARE, TrialRunner.Variant.values(), LabScore.Scenario.NAME,
                clip(), pcm -> "джарвис", (pcm, v) -> {
                    throw new TrialRunner.CloudFailure(TrialRunner.Error.OFFLINE);
                }, EngineTestLibrary.ENGINE, 85, () -> false, results::add);
        assertEquals(2, results.size());
        assertTrue(results.get(0).recognition().score().exact());
        assertEquals(TrialRunner.Error.OFFLINE, results.get(1).error());
        assertNull(results.get(1).recognition());
        assertNull(results.get(1).intents());
    }

    @Test public void compareReportsIndependentIntentDecisionsForLocalAndCloud() {
        var results = new ArrayList<TrialRunner.Result>();
        TrialRunner.run(TrialRunner.Mode.COMPARE, new TrialRunner.Variant[]{TrialRunner.Variant.NONE},
                LabScore.Scenario.INBOX, clip(), pcm -> "Джарвис, сообщение.",
                (pcm, variant) -> new TrialRunner.CloudReply("Джарвис, без сообщений", true, 0, 0, 0, false, 0),
                EngineTestLibrary.ENGINE, 85, () -> false, results::add);
        assertEquals(2, results.size());
        assertEquals(1, results.get(0).recognition().score().errors());
        assertEquals(IntentEngine.Intent.SMART_INBOX, results.get(0).intents()[0].decision().intent());
        assertEquals(IntentEngine.Intent.NONE, results.get(1).intents()[0].decision().intent());
        assertEquals(IntentEngine.Reason.NEGATION, results.get(1).intents()[0].decision().reason());
        assertTrue(results.get(1).cloud().mock());
    }

    @Test public void cloudSkipsLocalAndCancellationStopsOtherProfilesAndErasesAudio() {
        PcmClip input = clip();
        AtomicBoolean cancelled = new AtomicBoolean();
        TrialRunner.run(TrialRunner.Mode.CLOUD, TrialRunner.Variant.values(), LabScore.Scenario.NAME,
                input, pcm -> { throw new AssertionError(); }, (pcm, variant) -> {
                    assertEquals(TrialRunner.Variant.NONE, variant);
                    cancelled.set(true);
                    return new TrialRunner.CloudReply("джарвис", true, 0, 0, 0, false, 0);
                }, EngineTestLibrary.ENGINE, 85, cancelled::get, ignored -> fail("Old response"));
        byte[] erased = new byte[input.length];
        input.copyChunk(0, erased);
        assertArrayEquals(new byte[input.length], erased);
    }

    @Test public void nameInsertionAndFalseCommandsAreScoredSeparately() {
        var inserted = LabScore.evaluate(LabScore.Scenario.SIMILAR, "Привет, Джарвис.").score();
        assertTrue(inserted.insertedName());
        assertTrue(inserted.falseCommand());
        assertEquals(1, inserted.errors());
        var denial = LabScore.evaluate(LabScore.Scenario.NEGATION, "Джарвис, без сообщений.").score();
        assertTrue(denial.exact());
        assertTrue(denial.name());
        assertFalse(denial.falseCommand());
        var shortened = LabScore.evaluate(LabScore.Scenario.NEGATION, "Джарвис, сообщения.").score();
        assertFalse(shortened.insertedName());
        assertTrue(shortened.falseCommand());
        assertEquals(2, shortened.errors());
    }

    @Test public void audioLimitsAndHttpsOriginAreStrict() {
        assertThrows(IllegalArgumentException.class, () -> new PcmClip(new byte[4], 4));
        assertThrows(IllegalArgumentException.class,
                () -> new PcmClip(new byte[PcmClip.MAX_BYTES + 2], PcmClip.MAX_BYTES + 2));
        assertEquals("https://lab.example/v1/recognize", CloudClient.endpoint("https://lab.example/").toString());
        for (String bad : new String[]{"http://lab.example", "https://user@lab.example", "https://lab.example/x",
                "https://lab.example?token=x", "https://lab.example#fragment", "//lab.example"}) {
            assertThrows(IllegalArgumentException.class, () -> CloudClient.endpoint(bad));
        }
        assertEquals(TrialRunner.Error.RATE, CloudClient.statusError(429));
        assertEquals(TrialRunner.Error.BUDGET, CloudClient.statusError(402));
        assertEquals(TrialRunner.Error.TIMEOUT, CloudClient.statusError(504));
    }

    @Test public void savedCredentialMustPairAValidHttpsOriginAndGatewayToken() {
        String token = "ab".repeat(32);
        var record = new GatewayCredentials.Values("https://lab.example", token);
        assertEquals("https://lab.example", record.origin());
        assertThrows(IllegalArgumentException.class,
                () -> new GatewayCredentials.Values("http://lab.example", token));
        assertThrows(IllegalArgumentException.class,
                () -> new GatewayCredentials.Values("https://lab.example", "invalid"));
    }

    @Test public void cloudResponseCanBeChunkedButMustFitAndMatchDeclaredLength() throws Exception {
        byte[] body = {1, 2, 3};
        byte[] unknownLength = new byte[65537];
        assertEquals(3, CloudClient.readResponse(new ByteArrayInputStream(body), unknownLength, -1));
        assertThrows(TrialRunner.CloudFailure.class, () -> CloudClient.readResponse(
                new ByteArrayInputStream(unknownLength), unknownLength, -1));
        assertThrows(TrialRunner.CloudFailure.class, () -> CloudClient.readResponse(
                new ByteArrayInputStream(body), new byte[4], 4));
    }
}
