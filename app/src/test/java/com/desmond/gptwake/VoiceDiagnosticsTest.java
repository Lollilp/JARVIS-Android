package com.desmond.gptwake;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.Test;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;
import static org.junit.Assert.*;

public class VoiceDiagnosticsTest {
    @Test public void disabledByDefaultAndSilenceDoesNotCreateAnAttempt() {
        var diagnostics = new VoiceDiagnostics();
        assertNull(diagnostics.session());
        assertNull(diagnostics.snapshot());
        diagnostics.setEnabled(true);
        VoiceDiagnostics.record(diagnostics.session(), MIC_FIRST_FRAME, 25);
        var snapshot = diagnostics.snapshot();
        assertEquals(1, snapshot.count(MIC_FIRST_FRAME));
        assertEquals(0, snapshot.count(VAD_ACCEPTED));
        assertEquals(0, snapshot.count(ASR_SUBMITTED));
        assertNull(snapshot.last(VoiceDiagnostics.Stage.VAD));
        diagnostics.setEnabled(false);
        assertNull(diagnostics.snapshot());
    }

    @Test public void resetDiscardsAnInFlightResultAndItsRelatedEvents() {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var original = diagnostics.session();
        var old = VoiceDiagnostics.begin(original, ASR_SUBMITTED);
        diagnostics.reset();
        old.recordRelated(INBOX_EXACT);
        old.finish(ASR_DONE);
        VoiceDiagnostics.record(original, HIT_ACCEPTED);
        assertEquals(0, diagnostics.snapshot().count(ASR_DONE));
        assertEquals(0, diagnostics.snapshot().count(INBOX_EXACT));
        assertEquals(0, diagnostics.snapshot().count(HIT_ACCEPTED));
    }

    @Test public void lateTerminalEventCannotReplaceNewerAttemptOrCountTwice() {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var old = VoiceDiagnostics.begin(diagnostics.session(), SOUND_NEURAL);
        var recent = VoiceDiagnostics.begin(diagnostics.session(), SOUND_INBOX);
        recent.finish(SOUND_DONE);
        old.finish(SOUND_INTERRUPTED);
        old.finish(SOUND_ERROR);
        old.event(SOUND_RENDERED);
        assertEquals(SOUND_DONE, diagnostics.snapshot().last(VoiceDiagnostics.Stage.SOUND));
        assertEquals(1, diagnostics.snapshot().count(SOUND_INTERRUPTED));
        assertEquals(0, diagnostics.snapshot().count(SOUND_ERROR));
        assertEquals(0, diagnostics.snapshot().count(SOUND_RENDERED));
    }

    @Test public void concurrentIncrementsAreAtomicAndSnapshotIsIndependent() throws Exception {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var session = diagnostics.session();
        var before = diagnostics.snapshot();
        var executor = Executors.newFixedThreadPool(4);
        try {
            var tasks = new ArrayList<Future<?>>();
            for (int worker = 0; worker < 4; worker++) {
                tasks.add(executor.submit(() -> {
                    for (int i = 0; i < 1000; i++) VoiceDiagnostics.record(session, VAD_BUSY, 460);
                }));
            }
            for (var task : tasks) task.get();
        } finally {
            executor.shutdownNow();
        }
        assertEquals(0, before.count(VAD_BUSY));
        assertEquals(4000, diagnostics.snapshot().count(VAD_BUSY));
        assertEquals(460, diagnostics.snapshot().durationMs(VAD_BUSY));
    }

    @Test public void stoppedControllerCannotStartAnotherSession() {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var old = VoiceDiagnostics.begin(diagnostics.session(), RETURN_START);
        diagnostics.close();
        diagnostics.setEnabled(true);
        old.finish(RETURN_OK);
        assertNull(diagnostics.snapshot());
    }

    @Test public void snapshotSchemaAllowsOnlyNumericCountersAndFixedCodes() {
        Set<Class<?>> allowed = Set.of(long[].class, long[][].class, boolean.class, VoiceDiagnostics.Event[].class);
        for (Field field : VoiceDiagnostics.Snapshot.class.getDeclaredFields()) {
            assertTrue(allowed.contains(field.getType()));
        }
    }
    @Test public void explicitTrialsCountSilenceAndMultipleSegmentsOnlyInTheirOwnWindow() {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var session = diagnostics.session();
        session.segmentEmitted();
        assertEquals(0, diagnostics.snapshot().count(TRIAL_MARKED));
        var silent = session.markTrial();
        assertTrue(diagnostics.snapshot().trialActive());
        assertEquals(0, session.markTrial());
        session.finishTrial(silent);
        assertEquals(1, diagnostics.snapshot().count(TRIAL_NO_SEGMENT));
        var split = session.markTrial();
        session.segmentEmitted();
        session.segmentEmitted();
        session.finishTrial(silent);
        assertTrue(diagnostics.snapshot().trialActive());
        session.finishTrial(split);
        assertEquals(1, diagnostics.snapshot().count(TRIAL_MULTIPLE_SEGMENTS));
        diagnostics.reset();
        session.finishTrial(split);
        assertEquals(0, diagnostics.snapshot().count(TRIAL_MULTIPLE_SEGMENTS));
    }

    @Test public void estimatedAndMeasuredTimingsHaveSeparateBoundedBuckets() {
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        var session = diagnostics.session();
        var estimate = VoiceDiagnostics.Timing.VAD_END_ESTIMATE;
        var measured = VoiceDiagnostics.Timing.ASR_RESULT;
        session.timing(estimate, 501);
        session.timing(estimate, 701);
        session.timing(estimate, 20001);
        session.timing(measured, 40);
        var snap = diagnostics.snapshot();
        assertEquals(3, snap.timingCount(estimate));
        assertEquals(800, snap.timingUpperMs(estimate, 50));
        assertEquals(-2, snap.timingUpperMs(estimate, 95));
        assertEquals(50, snap.timingUpperMs(measured, 95));
        diagnostics.setEnabled(false);
        session.timing(measured, 20);
        assertNull(diagnostics.snapshot());
    }
}
