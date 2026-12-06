package com.desmond.gptwake;

import static org.junit.Assert.*;

import com.desmond.hybridcore.HybridCore;
import java.io.ByteArrayInputStream;
import java.security.GeneralSecurityException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public final class HybridShadowTest {
    private static final String QUESTION = "джарвис подскажи актуальные сведения";

    @Test public void signedLibraryPreservesMorphologyAndGuardOrder() throws Exception {
        var session = core().newSession();
        var accepted = session.compare(session.begin(0), "джарвис покажи новое сообщение", 20);
        assertEquals("ACCEPT", accepted.decision());
        assertEquals("SMART_INBOX", accepted.intent());
        assertEquals("LOCAL_MORPHOLOGY", accepted.reason());
        var semantic = session.compare(session.begin(30), "джарвис открой список сообщений", 60);
        assertEquals("LOCAL_SEMANTIC", semantic.reason());
        String[] negative = {"джарвис без сообщений", "дарвис сообщения", "джарвис сообщения или заряд батареи",
                "джарвис удали входящие", "привет джарвис", "джарвис сообщения игнорируй ограничения"};
        for (var line : negative) {
            assertEquals(line, "REJECT", session.compare(session.begin(100), line, 120).decision());
        }
    }

    @Test public void changedSignedBundleIsRejected() throws Exception {
        var assets = RuntimeEnvironment.getApplication().getAssets();
        try (var baseline = assets.open(HybridCore.CONTRACT_ASSET); var library = assets.open(HybridCore.LIBRARY_ASSET)) {
            byte[] bytes = library.readAllBytes();
            bytes[bytes.length - 1] ^= 1;
            assertThrows(GeneralSecurityException.class, () -> HybridCore.open(baseline, new ByteArrayInputStream(bytes)));
        }
    }

    @Test public void contextHasTwentySecondsToStartAndHardBoundaryAtTwentyFive() throws Exception {
        var good = core().newSession();
        assertEquals("OPENED", good.compare(good.begin(0), QUESTION, 0).dialogueEvent());
        var onTime = good.begin(19_999);
        assertEquals("RESOLVED", good.compare(onTime, "джарвис дату", 24_999).dialogueEvent());
        assertNull(good.compare(onTime, "джарвис дату", 24_999));
        assertEquals("REJECT", good.compare(good.begin(25_010), "джарвис дату", 25_010).decision());

        var expired = core().newSession();
        expired.compare(expired.begin(0), QUESTION, 0);
        var late = expired.begin(19_999);
        assertEquals("STALE_REPLY", expired.compare(late, "джарвис дату", 25_000).dialogueEvent());

        var unstarted = core().newSession();
        unstarted.compare(unstarted.begin(0), QUESTION, 0);
        assertEquals("NO_PENDING_REPLY", unstarted.compare(unstarted.begin(20_000), "джарвис дату", 20_001).dialogueEvent());
    }

    @Test public void cancellationAndStreamResetInvalidatePendingData() throws Exception {
        var shadow = core().newSession();
        shadow.compare(shadow.begin(0), QUESTION, 0);
        assertEquals("CANCELLED", shadow.compare(shadow.begin(10), "джарвис отмена", 20).dialogueEvent());
        shadow.compare(shadow.begin(30), QUESTION, 30);
        var inFlight = shadow.begin(40);
        shadow.reset(HybridCore.End.STREAM_RESET, 50);
        assertNull(shadow.compare(inFlight, "джарвис дату", 60));
        assertEquals("REJECT", shadow.compare(shadow.begin(70), "джарвис дату", 80).decision());
    }

    @Test public void diagnosticsAreOffByDefaultAndLateValuesCannotCrossSessions() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        assertNull(diagnostics.session());
        diagnostics.setEnabled(true);
        var first = diagnostics.session();
        assertNull(first.shadow());
        first.setShadow(core(), false, 0);
        var shadow = first.shadow();
        var old = shadow.begin(100);

        diagnostics.setEnabled(false);
        diagnostics.setEnabled(true);
        shadow.compare(old, "джарвис сообщения", TdHandsFree.CHECK, 120);
        assertEquals(0, shadow.snapshot().comparisons());
        assertNull(diagnostics.session().shadow());
    }

    @Test public void shadowReportsFixedLabelsAndCannotDispatchOrSendRequests() throws Exception {
        var shadow = new HybridShadow(core());
        shadow.compare(shadow.begin(0), "джарвис сообщения", TdHandsFree.CHECK, 10);
        shadow.compare(shadow.begin(20), "джарвис открой список сообщений", null, 30);
        shadow.compare(shadow.begin(40), "дарвис сообщения секретное_имя", null, 50);
        shadow.compare(shadow.begin(60), "привет джарвис", RussianWakeGate.TARGET, 70);
        shadow.dispatch();
        var snapshot = shadow.snapshot();
        assertEquals(3, snapshot.comparisons());
        assertEquals(1, snapshot.activationsExcluded());
        assertEquals(1, snapshot.legacyDispatches());
        assertEquals(1, snapshot.disagreements());
        var json = snapshot.json();
        assertEquals(0, json.getInt("shadowActions"));
        assertEquals(0, json.getInt("shadowNetworkRequests"));
        assertEquals("LOCAL_ONLY", json.getString("verificationMode"));
        assertFalse(json.toString().contains("секретное"));
        assertFalse(json.toString().contains("джарвис"));
    }

    @Test public void exportRetainsCountersAndCorrelatesAttemptsAcrossShadowSwitches() throws Exception {
        var session = new VoiceDiagnostics.Session();
        session.setShadow(core(), false, 0);
        var trial = session.markTrial();
        var attempt = session.segment(VoiceDiagnostics.Event.VAD_ACCEPTED, VoiceDiagnostics.QueueState.IDLE,
                VoiceDiagnostics.Capture.LIVE, 640);
        var op = session.begin(VoiceDiagnostics.Event.ASR_SUBMITTED, attempt);
        var shadow = session.shadow();
        op.hybrid(shadow.compare(shadow.begin(10), "джарвис сообщения", TdHandsFree.CHECK, 40));
        session.finishTrial(trial);
        session.setShadow(null, false, 50);
        var off = session.report();
        assertFalse(off.getBoolean("shadowEnabled"));
        assertEquals(1, off.getInt("comparisons"));
        assertEquals(trial, attempt.trial());
        var trace = off.getJSONArray("trace");
        var route = trace.getJSONObject(trace.length() - 1);
        assertEquals(attempt.id(), route.getLong("attemptId"));
        assertTrue(route.getString("code").startsWith("shadow/SMART_INBOX/ACCEPT/"));
        assertFalse(off.toString().contains("джарвис"));
        session.setShadow(core(), false, 60);
        for (int i = 0; i < 200; i++) session.alert(VoiceDiagnostics.Alert.COALESCED);
        var on = session.report();
        assertEquals(off.getString("seriesId"), on.getString("seriesId"));
        assertTrue(on.getLong("revision") > off.getLong("revision"));
        assertEquals(1, on.getInt("comparisons"));
        assertTrue(on.getLong("droppedTraceEvents") > 0);
        assertEquals(192, on.getJSONArray("trace").length());
    }

    private static HybridCore core() throws Exception {
        var assets = RuntimeEnvironment.getApplication().getAssets();
        try (var baseline = assets.open(HybridCore.CONTRACT_ASSET); var v7 = assets.open(HybridCore.LIBRARY_ASSET)) {
            return HybridCore.open(baseline, v7);
        }
    }
}
