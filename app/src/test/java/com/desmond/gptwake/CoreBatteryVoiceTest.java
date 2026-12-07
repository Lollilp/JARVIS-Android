package com.desmond.gptwake;

import static com.desmond.hybridcore.HybridCore.BATTERY_REQUEST;
import static org.junit.Assert.*;

import com.desmond.hybridcore.HybridCore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreBatteryVoiceTest {
    static HybridCore core;
    private final short[] pcm = {65, -65};
    private final CoreContextGate.StandaloneCapture capture = new CoreContextGate.StandaloneCapture(this, 30, 12,
            java.util.Set.of(CoreReadOnlyRequest.BATTERY_ORIGINAL));

    @BeforeClass public static void loadCore() throws Exception {
        var assets = Path.of(System.getProperty("ctx.assets", "../hybrid-core/src/main/assets"));
        if (!Files.isDirectory(assets)) assets = Path.of("hybrid-core/src/main/assets");
        try (var contract = Files.newInputStream(assets.resolve(HybridCore.CONTRACT_ASSET));
             var v7 = Files.newInputStream(assets.resolve(HybridCore.LIBRARY_ASSET))) {
            core = HybridCore.open(contract, v7);
        }
    }

    @Test public void signedV7AcceptsOnlyTheSelectedSpellingForThisRoute() {
        assertTrue(core.supportsBatteryRequest());
        var session = core.newSession();
        var approved = session.compare(session.begin(10), BATTERY_REQUEST, 11);
        assertEquals("ACCEPT", approved.decision());
        assertEquals("BATTERY_STATUS", approved.intent());
        var requested = session.compare(session.begin(20), "джарвис какой заряд батареи", 21);
        assertEquals("REJECT", requested.decision());
        assertEquals("UNSUPPORTED_COMMAND", requested.guard());
        var ambiguity = session.compare(session.begin(30), "джарвис подскажи актуальное состояние телефона", 31);
        assertEquals("CLARIFICATION_REQUIRED", ambiguity.decision());
    }

    @Test public void twoFinalResultsOnSamePcmAreRequired() {
        var matched = CoreContextGate.verify(null, capture, null, BATTERY_REQUEST, pcm,
                ignored -> false, ignored -> true, (input, grammar) -> {
                    assertSame(pcm, input);
                    assertEquals("[\"" + BATTERY_REQUEST + "\",\"[unk]\"]", grammar);
                    return BATTERY_REQUEST;
                });
        assertSame(capture, matched.standalone().capture());
        assertEquals(CoreReadOnlyRequest.BATTERY_ORIGINAL, matched.standalone().request());
        assertTrue(matched.pausesFeeding());
        for (var other : List.of("джарвис заряд", BATTERY_REQUEST + " [unk]", "", "заряд батареи")) {
            assertNull(CoreContextGate.verify(null, capture, null, BATTERY_REQUEST, pcm,
                    ignored -> false, ignored -> true, (input, grammar) -> other));
        }
    }

    @Test public void noDecoderForOffLegacyReservedUnknownVocabularyOrUnapprovedText() {
        CoreContextGate.Decoder forbidden = (input, grammar) -> {
            throw new AssertionError("restricted pass must not run");
        };
        assertNull(CoreContextGate.verify(null, null, null, BATTERY_REQUEST, pcm,
                ignored -> false, ignored -> true, forbidden));
        for (var legacy : List.of("custom", "timer", "alarm", "legacy")) {
            assertNull(CoreContextGate.verify(null, capture, legacy, BATTERY_REQUEST, pcm,
                    ignored -> false, ignored -> true, forbidden));
        }
        assertNull(CoreContextGate.verify(null, capture, null, BATTERY_REQUEST, pcm,
                ignored -> true, ignored -> true, forbidden));
        assertNull(CoreContextGate.verify(null, capture, null, BATTERY_REQUEST, pcm,
                ignored -> { throw new IllegalStateException("unreadable catalog"); }, ignored -> true, forbidden));
        assertNull(CoreContextGate.verify(null, capture, null, BATTERY_REQUEST, pcm,
                ignored -> false, word -> !word.equals("батареи"), forbidden));
        for (var free : List.of("джарвис какой заряд батареи", "дарвис заряд батареи", "заряд батареи",
                "джарвис не заряд батареи", "джарвис заряд батареи и время", "джарвис заряд батареи пожалуйста",
                "джарвис уровень заряда", "джарвис подскажи актуальное состояние телефона")) {
            assertNull(CoreContextGate.verify(null, capture, null, free, pcm, ignored -> false, ignored -> true, forbidden));
        }
    }

    @Test public void percentUsesCorrectRussianInflectionAndUnknownNeverBecomesZero() {
        assertSpeech(0, "ноль процентов");
        assertSpeech(1, "один процент");
        assertSpeech(2, "два процента");
        assertSpeech(4, "четыре процента");
        assertSpeech(5, "пять процентов");
        assertSpeech(11, "одиннадцать процентов");
        assertSpeech(14, "четырнадцать процентов");
        assertSpeech(21, "двадцать один процент");
        assertSpeech(42, "сорок два процента");
        assertSpeech(99, "девяносто девять процентов");
        assertSpeech(100, "сто процентов");
        for (int invalid : new int[]{-1, 101, Integer.MIN_VALUE, Integer.MAX_VALUE}) {
            assertEquals("Не удалось определить заряд батареи, сэр.", CoreBatteryStatus.speech(invalid));
        }
    }

    private static void assertSpeech(int value, String words) {
        assertEquals("Заряд батареи — " + words + ", сэр.", CoreBatteryStatus.speech(value));
    }
}
