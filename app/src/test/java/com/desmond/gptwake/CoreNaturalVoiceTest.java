package com.desmond.gptwake;

import static com.desmond.gptwake.CoreReadOnlyRequest.*;
import static com.desmond.hybridcore.HybridCore.ReadOnlyIntent.*;
import static org.junit.Assert.*;

import android.content.Context;
import com.desmond.hybridcore.HybridCore;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreNaturalVoiceTest {
    private static final Map<String, HybridCore.ReadOnlyIntent> VARIANTS = Map.of(
            "джарвис который сейчас час", SHOW_TIME,
            "джарвис скажи текущее время", SHOW_TIME,
            "джарвис какое сегодня число", SHOW_DATE,
            "джарвис назови текущую дату", SHOW_DATE,
            "джарвис сколько осталось заряда", BATTERY_STATUS,
            "джарвис покажи текущий заряд батареи", BATTERY_STATUS);
    private static HybridCore core;
    private final short[] pcm = {65, -65};

    @BeforeClass public static void loadSignedCore() throws Exception {
        CoreBatteryVoiceTest.loadCore();
        core = CoreBatteryVoiceTest.core;
    }

    private CoreContextGate.StandaloneCapture capture(boolean battery, boolean natural) {
        return new CoreContextGate.StandaloneCapture(this, 44, 12,
                CoreReadOnlyRequest.verified(core, battery, natural));
    }

    @Test public void everyVariantHasTheExpectedSignedExactIntentAndSamePcmAgreement() {
        var token = capture(true, true);
        assertEquals(VARIANTS.size() + 1, token.approved().size());
        for (var example : VARIANTS.entrySet()) {
            var phrase = example.getKey();
            assertEquals(example.getValue(), core.strictOrMorphologicalReadOnly(phrase));
            var session = core.newSession();
            var audit = session.compare(session.begin(0), phrase, 1);
            assertEquals("LOCAL_MORPHOLOGY", audit.reason());
            assertTrue(Set.of("ALTERNATIVE", "INFLECTED_FORM").contains(audit.guard()));
            assertFalse(RussianWakeGate.allowed(phrase));
            assertNull(CoreReadOnlyAliases.candidate(phrase));

            var observed = CoreContextGate.verify(null, token, null, phrase, pcm, ignored -> false, ignored -> true,
                    (actualPcm, grammar) -> {
                        assertSame(pcm, actualPcm);
                        assertEquals("[\"" + phrase + "\",\"[unk]\"]", grammar);
                        return phrase;
                    });
            assertSame(token, observed.standalone().capture());
            assertEquals(example.getValue(), observed.standalone().request().intent);
            assertNull(CoreContextGate.verify(null, token, null, phrase, pcm, ignored -> false, ignored -> true,
                    (actualPcm, grammar) -> phrase + " [unk]"));
        }
    }

    @Test public void ambiguityFuzzySemanticNegationAndUnreviewedPhrasesCannotDispatch() {
        var token = capture(true, true);
        for (var phrase : List.of(
                "джарвис какой заряд батареи", "джарвис сообщи точное время",
                "джарвис подскажи актуальные сведения", "джарвис время", "джарвис дату", "джарвис заряд",
                "дарвис назови текущую дату", "назови текущую дату", "джарвис не назови текущую дату",
                "джарвис скажи текущее время и назови текущую дату", "джарвис назови текущую дату пожалуйста",
                "джарвис текущея время", "джарвис сообщения", "джарвис включи фонарь",
                "джарвис подскажи который час", "джарвис который час", "джарвис скажи точное время")) {
            assertNull(phrase, CoreContextGate.verify(null, token, null, phrase, pcm,
                    ignored -> false, ignored -> true, neverDecode()));
        }
        assertNull(core.strictOrMorphologicalReadOnly("джарвис сообщи точное время"));
        assertNull(core.strictOrMorphologicalReadOnly("джарвис подскажи актуальные сведения"));
        assertNull(core.strictOrMorphologicalReadOnly("джарвис текущея время"));
        assertEquals(SHOW_TIME, core.strictOrMorphologicalReadOnly("джарвис подскажи который час"));
    }

    @Test public void flagsDoNotGrantBatteryOrContextByImplication() {
        assertTrue(capture(false, false).approved().isEmpty());
        assertEquals(Set.of(BATTERY_ORIGINAL), capture(true, false).approved());
        assertEquals(Set.of(CURRENT_HOUR, CURRENT_TIME, TODAY_NUMBER, CURRENT_DATE), capture(false, true).approved());
        var naturalOnly = capture(false, true);
        for (var request : List.of(BATTERY_ORIGINAL, BATTERY_REMAINING, BATTERY_CURRENT)) {
            assertNull(CoreContextGate.verify(null, naturalOnly, null, request.phrase, pcm,
                    ignored -> false, ignored -> true, neverDecode()));
        }
        var batteryOnly = capture(true, false);
        for (var phrase : VARIANTS.keySet()) {
            assertNull(CoreContextGate.verify(null, batteryOnly, null, phrase, pcm,
                    ignored -> false, ignored -> true, neverDecode()));
        }
    }

    @Test public void existingRouteVetoAndUnknownWordsSkipTheSecondDecoder() {
        var token = capture(true, true);
        for (var hit : List.of("legacy", "custom", "timer", "alarm")) {
            assertNull(CoreContextGate.verify(null, token, hit, CURRENT_DATE.phrase, pcm, ignored -> false,
                    ignored -> true, neverDecode()));
        }
        assertNull(CoreContextGate.verify(null, token, null, CURRENT_DATE.phrase, pcm, ignored -> true,
                ignored -> true, neverDecode()));
        assertNull(CoreContextGate.verify(null, token, null, CURRENT_DATE.phrase, pcm, ignored -> false,
                word -> !"текущую".equals(word), neverDecode()));
    }

    @Test public void disabledOrCorruptCustomStoreBlocksTheActualGate() {
        var context = RuntimeEnvironment.getApplication();
        var prefs = context.getSharedPreferences("custom_commands_v1", Context.MODE_PRIVATE);
        var disabled = CommandRegistry.make("disabled", CURRENT_DATE.phrase, CommandRegistry.Action.TIME, false, "");
        var token = capture(true, true);
        try {
            prefs.edit().putString("document", CommandStore.encode(List.of(disabled))).commit();
            assertTrue(CommandStore.reserves(context, CURRENT_DATE.phrase));
            assertNull(CoreContextGate.verify(null, token, null, CURRENT_DATE.phrase, pcm,
                    phrase -> CommandStore.reserves(context, phrase), ignored -> true, neverDecode()));
            prefs.edit().putString("document", "{bad").commit();
            assertNull(CoreContextGate.verify(null, token, null, CURRENT_DATE.phrase, pcm,
                    phrase -> CommandStore.reserves(context, phrase), ignored -> true, neverDecode()));
        } finally {
            prefs.edit().remove("document").commit();
        }
    }

    private static CoreContextGate.Decoder neverDecode() {
        return (data, grammar) -> { throw new AssertionError("restricted decoder must not run"); };
    }
}
