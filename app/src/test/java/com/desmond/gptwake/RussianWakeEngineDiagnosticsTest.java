package com.desmond.gptwake;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, instrumentedPackages = "com.k2fsa.sherpa.onnx",
        shadows = RussianWakeEngineDiagnosticsTest.VadProbe.class)
public class RussianWakeEngineDiagnosticsTest {
    @org.robolectric.annotation.Implements(value = com.k2fsa.sherpa.onnx.Vad.class, isInAndroidSdk = false)
    public static class VadProbe {
        static int resets;
        @org.robolectric.annotation.Implementation protected static void __staticInitializer__() {}
        @org.robolectric.annotation.Implementation protected void __constructor__(android.content.res.AssetManager assets,
                com.k2fsa.sherpa.onnx.VadModelConfig config) {}
        @org.robolectric.annotation.Implementation protected void reset() { resets++; }
    }

    @Test public void boundariesAndBusyPriorityMatchTheExistingFeedPolicy() {
        assertEquals(VAD_SHORT, RussianWakeEngine.segmentDisposition(false, 3999));
        assertEquals(VAD_ACCEPTED, RussianWakeEngine.segmentDisposition(false, 4000));
        assertEquals(VAD_ACCEPTED, RussianWakeEngine.segmentDisposition(false, 126399));
        assertEquals(VAD_LONG, RussianWakeEngine.segmentDisposition(false, 126400));
        assertEquals(VAD_BUSY, RussianWakeEngine.segmentDisposition(true, 2000));
        assertEquals(VAD_BUSY, RussianWakeEngine.segmentDisposition(true, 140000));
    }

    @Test public void classifiesActualFreeAndGrammarPassesWithoutChangingTheirResults() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var attempt = VoiceDiagnostics.begin(diagnostics.session(), ASR_SUBMITTED);
        short[] pcm = new short[16];
        assertEquals("", RussianWakeEngine.observeDecode((samples, grammar) -> {
            assertSame(pcm, samples);
            assertNull(grammar);
            return "";
        }, pcm, null, attempt));
        assertEquals("джарвис сообщения", RussianWakeEngine.observeDecode(
                (samples, grammar) -> "джарвис сообщения", pcm, "test grammar", attempt));

        var error = new IllegalStateException();
        assertSame(error, assertThrows(IllegalStateException.class, () ->
                RussianWakeEngine.observeDecode((samples, grammar) -> { throw error; },
                        pcm, "test grammar", attempt)));
        var snapshot = diagnostics.snapshot();
        assertEquals(1, snapshot.count(FREE_START));
        assertEquals(1, snapshot.count(FREE_EMPTY));
        assertEquals(2, snapshot.count(GRAMMAR_START));
        assertEquals(1, snapshot.count(GRAMMAR_TEXT));
        assertEquals(1, snapshot.count(GRAMMAR_ERROR));
    }

    @Test public void latePassStillReturnsItsResultButCannotEnterTheNewSession() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var attempt = VoiceDiagnostics.begin(diagnostics.session(), ASR_SUBMITTED);
        assertEquals("test", RussianWakeEngine.observeDecode((samples, grammar) -> {
            diagnostics.reset();
            return "test";
        }, new short[0], null, attempt));
        attempt.finish(ASR_STALE);
        var snapshot = diagnostics.snapshot();
        assertEquals(0, snapshot.count(FREE_TEXT));
        assertEquals(0, snapshot.count(ASR_STALE));
        assertNull(snapshot.last(VoiceDiagnostics.Stage.ASR));
    }
    @Test public void reportsSeparateSpeechQueueAndAlertOutcomesWithStableRevision() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var session = diagnostics.session();
        session.segment(VAD_BUSY, VoiceDiagnostics.QueueState.RESULT_READY, VoiceDiagnostics.Capture.SILENCED, 810);
        session.speech(VoiceDiagnostics.Speech.COMMAND, VoiceDiagnostics.Name.FIRST, VoiceDiagnostics.Route.RESTRICTED_EMPTY);
        session.alert(VoiceDiagnostics.Alert.DEFERRED_RATE);
        var first = session.report();
        assertEquals(first.getLong("revision"), session.report().getLong("revision"));
        var expect = first.getJSONObject("outcomes");
        assertEquals(1, expect.getInt("segment/VAD_BUSY/RESULT_READY/SILENCED"));
        assertEquals(1, expect.getInt("speech/COMMAND/FIRST/RESTRICTED_EMPTY"));
        assertEquals(1, expect.getInt("alert/DEFERRED_RATE"));
        session.alert(VoiceDiagnostics.Alert.REVOKED);
        assertTrue(session.report().getLong("revision") > first.getLong("revision"));
        diagnostics.reset();
        assertNotEquals(first.getString("seriesId"), diagnostics.session().report().getString("seriesId"));
        assertNull(session.report());
        assertEquals(VoiceDiagnostics.Name.AFTER_GREETING, RussianWakeEngine.nameEvidence("привет джарвис"));
        assertEquals(VoiceDiagnostics.Name.MISSING, RussianWakeEngine.nameEvidence("привет дарвис"));
        assertEquals(VoiceDiagnostics.Speech.INBOX_WITHOUT_NAME,
                RussianWakeEngine.speechEvidence("сообщения", null, VoiceDiagnostics.Name.MISSING));
        assertEquals(VoiceDiagnostics.Speech.INBOX_COMMAND,
                RussianWakeEngine.speechEvidence("джарвис сообщения", TdHandsFree.CHECK, VoiceDiagnostics.Name.FIRST));
    }

    @Test public void oneFailedAsrFutureDropsTheSegmentButDoesNotStopCapture() throws Exception {
        VadProbe.resets = 0;
        var vad = new com.k2fsa.sherpa.onnx.Vad(null, new com.k2fsa.sherpa.onnx.VadModelConfig());
        var constructor = RussianWakeEngine.class.getDeclaredConstructor(android.content.Context.class,
                org.vosk.Model.class, com.k2fsa.sherpa.onnx.Vad.class, CommandSnapshot.class, String.class,
                TimerCatalog.class, String.class, AlarmCatalog.class, String.class, java.util.Set.class,
                String.class, VoiceDiagnostics.class, int.class);
        constructor.setAccessible(true);
        var engine = constructor.newInstance(null, null, vad, CommandSnapshot.empty(), "",
                TimerCatalog.empty(), "", AlarmCatalog.empty(), "", java.util.Set.of(), "", null, 0);
        engine.newStream();
        org.robolectric.util.ReflectionHelpers.setField(engine, "pendingGeneration", 1L);
        org.robolectric.util.ReflectionHelpers.setField(engine, "pending",
                java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("transient")));
        assertNull(engine.accept(new float[0], 16_000));
        assertNull(org.robolectric.util.ReflectionHelpers.getField(engine, "pending"));
        assertEquals(2, VadProbe.resets);
        org.robolectric.util.ReflectionHelpers.setField(engine, "pending",
                java.util.concurrent.CompletableFuture.failedFuture(new IllegalStateException("repeat")));
        assertThrows(IllegalStateException.class, () -> engine.accept(new float[0], 16_000));
    }
}
