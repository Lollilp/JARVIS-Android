package com.desmond.gptwake;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RussianWakeEngineDiagnosticsTest {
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
}
