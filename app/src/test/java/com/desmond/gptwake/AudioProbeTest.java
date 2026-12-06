package com.desmond.gptwake;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

import android.media.AudioRecord;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAudioRecord;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class AudioProbeTest {
    @After
    public void tearDown() {
        AudioProbe.stop();
        AudioProbe.bind(null, null);
        ShadowAudioRecord.clearSource();
    }

    @Test
    public void failedCaptureNotifiesControllerWithoutClaimingToRecord() throws Exception {
        var failed = new CountDownLatch(1);
        var firstFrame = new AtomicBoolean();
        var diagnostics = new VoiceDiagnostics();
        diagnostics.setEnabled(true);
        AudioProbe.bind(null, new AudioProbe.WakeListener() {
            public void onKeyword(String keyword) { fail("No engine was bound"); }
            public void onFirstFrame() { firstFrame.set(true); }
            public VoiceDiagnostics.Session diagnosticSession() { return diagnostics.session(); }
            public void onCaptureError(String reason) { failed.countDown(); }
        });
        ShadowAudioRecord.setSource(new ShadowAudioRecord.AudioRecordSource() {
            public int readInShortArray(short[] audio, int offset, int size, boolean blocking) {
                return AudioRecord.ERROR_DEAD_OBJECT;
            }
        });
        AudioProbe.start("test-read-error");
        assertTrue(failed.await(3, TimeUnit.SECONDS));
        assertFalse(firstFrame.get());
        assertFalse(AudioProbe.isRunning());
        assertEquals("READ_ERR" + AudioRecord.ERROR_DEAD_OBJECT, AudioProbe.lastResult());
        assertEquals(1, diagnostics.snapshot().count(VoiceDiagnostics.Event.MIC_START));
        assertEquals(0, diagnostics.snapshot().count(VoiceDiagnostics.Event.MIC_FIRST_FRAME));
        assertEquals(1, diagnostics.snapshot().count(VoiceDiagnostics.Event.MIC_READ_ERROR));
    }

    @Test
    public void captureStatusDistinguishesMutedCaptureAndAnOlderAudioSession() {
        var config = mock(AudioRecordingConfiguration.class);
        when(config.getClientAudioSessionId()).thenReturn(17);
        when(config.getClientAudioSource()).thenReturn(MediaRecorder.AudioSource.MIC);
        when(config.isClientSilenced()).thenReturn(true);
        assertEquals(VoiceDiagnostics.Capture.UNKNOWN, AudioStateMonitor.diagnosticCapture(null, 17));
        assertEquals(VoiceDiagnostics.Capture.ABSENT, AudioStateMonitor.diagnosticCapture(List.of(config), 18));
        assertEquals(VoiceDiagnostics.Capture.SILENCED, AudioStateMonitor.diagnosticCapture(List.of(config), 17));
        when(config.isClientSilenced()).thenReturn(false);
        assertEquals(VoiceDiagnostics.Capture.LIVE, AudioStateMonitor.diagnosticCapture(List.of(config), 17));
    }

    @Test
    public void recordingIsReportedOnlyAfterAWholeFrameArrives() throws Exception {
        var readEntered = new CountDownLatch(1);
        var allowFrame = new CountDownLatch(1);
        var failed = new CountDownLatch(1);
        var wasRecordingAtFirstFrame = new AtomicBoolean();
        AudioProbe.bind(null, new AudioProbe.WakeListener() {
            public void onKeyword(String keyword) { fail("No engine was bound"); }
            public void onFirstFrame() { wasRecordingAtFirstFrame.set(AudioProbe.isRunning()); }
            public void onCaptureError(String reason) { failed.countDown(); }
        });
        ShadowAudioRecord.setSource(new ShadowAudioRecord.AudioRecordSource() {
            private boolean delivered;
            public int readInShortArray(short[] audio, int offset, int size, boolean blocking) {
                if (delivered) return AudioRecord.ERROR_DEAD_OBJECT;
                readEntered.countDown();
                try {
                    if (!allowFrame.await(3, TimeUnit.SECONDS)) return AudioRecord.ERROR;
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return AudioRecord.ERROR;
                }
                delivered = true;
                return size;
            }
        });
        try {
            AudioProbe.start("test-first-frame");
            assertTrue(readEntered.await(3, TimeUnit.SECONDS));
            assertFalse(AudioProbe.isRunning());
            long firstOwner = AudioProbe.generation();
            AudioProbe.start("test-competing-owner");
            assertEquals(firstOwner, AudioProbe.generation());
            assertFalse(AudioProbe.claimManualCapture(new Object()));
        } finally {
            allowFrame.countDown();
        }
        assertTrue(failed.await(3, TimeUnit.SECONDS));
        assertTrue(wasRecordingAtFirstFrame.get());
        assertFalse(AudioProbe.isRunning());
    }

    @Test
    public void manualDraftExcludesForegroundCaptureUntilItsOwnerReleases() {
        var manual = new Object();
        assertTrue(AudioProbe.claimManualCapture(manual));
        try {
            var generation = AudioProbe.generation();
            AudioProbe.releaseManualCapture(new Object(), true);
            AudioProbe.start("test-foreground-during-manual-draft");
            assertEquals(generation, AudioProbe.generation());
            assertEquals("MANUAL_DRAFT", AudioProbe.diagnosticOwner());
            assertFalse(AudioProbe.hasWorker());
        } finally {
            AudioProbe.releaseManualCapture(manual, true);
        }
        assertEquals("NONE", AudioProbe.diagnosticOwner());
    }
}
