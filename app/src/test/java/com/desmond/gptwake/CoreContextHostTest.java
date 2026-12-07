package com.desmond.gptwake;

import static com.desmond.hybridcore.ReadOnlyDialogue.Utterance.*;
import static org.junit.Assert.*;

import com.desmond.hybridcore.HybridCore;
import com.desmond.hybridcore.ReadOnlyDialogue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/** Exact Android gate and signed core, with injected final decoder texts and timestamps. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreContextHostTest {
    private static HybridCore core;
    private final short[] pcm = {123, -123};

    @BeforeClass public static void loadCore() throws Exception {
        var assetRoot = Path.of(System.getProperty("ctx.assets", "../hybrid-core/src/main/assets"));
        if (!Files.isDirectory(assetRoot)) assetRoot = Path.of("hybrid-core/src/main/assets");
        try (var contract = Files.newInputStream(assetRoot.resolve(HybridCore.CONTRACT_ASSET));
             var bundle = Files.newInputStream(assetRoot.resolve(HybridCore.LIBRARY_ASSET))) {
            core = HybridCore.open(contract, bundle);
        }
    }

    private CoreContextGate.Observation exact(ReadOnlyDialogue.Capture capture, ReadOnlyDialogue.Utterance phrase) {
        return CoreContextGate.verify(capture, null, phrase.phrase, pcm, ignored -> false, ignored -> true,
                (input, grammar) -> {
                    assertSame(pcm, input);
                    assertEquals("[\"" + phrase.phrase + "\",\"[unk]\"]", grammar);
                    return phrase.phrase;
                });
    }

    private ReadOnlyDialogue.Prompt open(ReadOnlyDialogue dialogue, ReadOnlyDialogue.Utterance phrase) {
        var initial = dialogue.capture(10, 0);
        return dialogue.open(initial, exact(initial, phrase).matched(), 0);
    }

    @Test public void realV7OpensBothAlternativesAndResolvesTimeAndDate() {
        var requests = List.of(ASK, ASK_ALTERNATIVE);
        var answers = List.of(DATE, TIME);
        var choices = List.of(ReadOnlyDialogue.Choice.SHOW_DATE, ReadOnlyDialogue.Choice.SHOW_TIME);
        for (int i = 0; i < requests.size(); i++) {
            var dialogue = core.newReadOnlyDialogue();
            var prompt = open(dialogue, requests.get(i));
            assertEquals(List.of(ReadOnlyDialogue.Choice.SHOW_TIME, ReadOnlyDialogue.Choice.SHOW_DATE), prompt.choices());
            assertNull(dialogue.capture(10, 500));
            assertTrue(dialogue.requestCapture(prompt, 700));
            assertNull(dialogue.capture(11, 750));
            assertFalse(dialogue.captureReady(10, 799));
            assertTrue(dialogue.captureReady(11, 800));
            assertNull(dialogue.capture(10, 850));
            var capture = dialogue.capture(11, 900);
            assertNull(dialogue.capture(11, 901));
            assertEquals(choices.get(i), dialogue.reply(capture, exact(capture, answers.get(i)).matched(), 1_200).choice());
            assertEquals(ReadOnlyDialogue.End.STALE, dialogue.reply(capture, DATE, 1_300).end());
            assertNull(exact(dialogue.capture(12, 1_500), DATE));
        }
    }

    @Test public void oneCaptureBindsOneReplyAndExactCancel() {
        var dialogue = core.newReadOnlyDialogue();
        var prompt = open(dialogue, ASK);
        assertTrue(dialogue.requestCapture(prompt, 40));
        assertFalse(dialogue.requestCapture(prompt, 50));
        assertTrue(dialogue.captureReady(11, 60));
        assertFalse(dialogue.captureReady(12, 65));
        var capture = dialogue.capture(11, 70);
        assertEquals(ReadOnlyDialogue.End.CANCELLED, dialogue.reply(capture, exact(capture, CANCEL).matched(), 80).end());
        assertEquals(ReadOnlyDialogue.End.STALE, dialogue.reply(capture, DATE, 90).end());
    }

    @Test public void graceRequiresActualCaptureBeforeTwentySeconds() {
        var dialogue = core.newReadOnlyDialogue();
        var prompt = open(dialogue, ASK);
        assertTrue(dialogue.requestCapture(prompt, 19_999));
        dialogue.expire(prompt, 20_000);
        assertFalse(dialogue.captureReady(11, 20_000));
        assertFalse(dialogue.capture(11, 20_000).reply());
    }

    @Test public void scheduledExpiryDoesNotShortenGraceOrExtendHardBoundary() {
        for (long end : new long[]{24_999, 25_000, 25_001}) {
            var dialogue = core.newReadOnlyDialogue();
            var prompt = open(dialogue, ASK);
            assertTrue(dialogue.requestCapture(prompt, 19_900));
            assertTrue(dialogue.captureReady(11, 19_999));
            var capture = dialogue.capture(11, 19_999);
            assertTrue(capture.reply());
            dialogue.expire(prompt, 20_000);
            var expected = end < 25_000 ? ReadOnlyDialogue.End.RESOLVED : ReadOnlyDialogue.End.STALE;
            assertEquals(expected, dialogue.reply(capture, DATE, end).end());
        }
    }

    @Test public void LiveMicrophoneDoesNotAcceptNewSpeechAtTwentySeconds() {
        var dialogue = core.newReadOnlyDialogue();
        var prompt = open(dialogue, ASK);
        assertTrue(dialogue.requestCapture(prompt, 500));
        assertTrue(dialogue.captureReady(11, 700));
        assertFalse(dialogue.capture(11, 20_000).reply());
    }

    @Test public void invalidationAndForeignSessionsIgnoreOldPromptCaptureAndTimer() {
        var dialogue = core.newReadOnlyDialogue();
        var stale = open(dialogue, ASK);
        assertTrue(dialogue.requestCapture(stale, 50));
        assertTrue(dialogue.captureReady(11, 60));
        var oldCapture = dialogue.capture(11, 80);
        dialogue.reset(100);
        assertFalse(dialogue.requestCapture(stale, 110));
        var current = dialogue.open(dialogue.capture(12, 120), ASK, 140);
        assertNotNull(current);
        assertNull(core.newReadOnlyDialogue().open(dialogue.capture(12, 160), ASK, 180));
        assertEquals(ReadOnlyDialogue.End.STALE, dialogue.reply(oldCapture, DATE, 200).end());
        dialogue.expire(stale, 20_000);
        assertTrue(dialogue.requestCapture(current, 20_001));
    }

    @Test public void disabledOrLegacyMatchReturnsWithoutVocabularyOrSecondDecode() {
        var capture = core.newReadOnlyDialogue().capture(1, 0);
        assertNull(CoreContextGate.verify(null, null, ASK.phrase, pcm, ignored -> { throw new AssertionError(); },
                ignored -> { throw new AssertionError(); }, (data, grammar) -> { throw new AssertionError(); }));
        assertNull(CoreContextGate.verify(capture, "legacy", ASK.phrase, pcm, ignored -> { throw new AssertionError(); },
                ignored -> { throw new AssertionError(); }, (data, grammar) -> { throw new AssertionError(); }));
    }

    @Test public void openRequiresUnreservedKnownUtteranceAndBothOfferedChoices() {
        var capture = core.newReadOnlyDialogue().capture(1, 0);
        for (var reserved : List.of(ASK, TIME, DATE, CANCEL)) {
            assertNull(CoreContextGate.verify(capture, null, ASK.phrase, pcm, reserved.phrase::equals,
                    ignored -> true, (data, grammar) -> { throw new AssertionError(); }));
        }
        assertNull(CoreContextGate.verify(capture, null, ASK.phrase, pcm, ignored -> { throw new IllegalStateException(); },
                ignored -> true, (data, grammar) -> ASK.phrase));
        assertNull(CoreContextGate.verify(capture, null, ASK.phrase, pcm, ignored -> false,
                word -> !word.equals("дату"), (data, grammar) -> ASK.phrase));
    }

    @Test public void strictGuardsAndDecoderMismatchCannotResolve() {
        for (var candidate : List.of("дату", "дарвис дату", "джарвис не дату", "джарвис время и дату",
                "джарвис дату пожалуйста", "джарвис заряд", "джарвис сообщения", DATE.phrase)) {
            var dialogue = core.newReadOnlyDialogue();
            var prompt = open(dialogue, ASK);
            assertTrue(dialogue.requestCapture(prompt, 40));
            assertTrue(dialogue.captureReady(11, 60));
            var capture = dialogue.capture(11, 70);
            var observation = CoreContextGate.verify(capture, null, candidate, pcm,
                    ignored -> false, ignored -> true, (data, grammar) -> TIME.phrase);
            assertNull(observation.matched());
            assertEquals(ReadOnlyDialogue.End.REJECTED, dialogue.reply(capture, observation.matched(), 80).end());
            assertEquals(ReadOnlyDialogue.End.STALE, dialogue.reply(capture, DATE, 90).end());
        }
    }
}
