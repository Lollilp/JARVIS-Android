package com.desmond.gptwake;

import static org.junit.Assert.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class WakeControllerTest {
    private MockedStatic<AudioProbe> audio;
    private MockedStatic<AudioStateMonitor> monitor;
    private MockedStatic<GptLauncher> launcher;
    private KwsEngine engine;
    private WakeFeedback feedback;
    private WakeController controller;
    private final List<Runnable> delayed = new ArrayList<>();

    @Before
    public void setUp() {
        audio = mockStatic(AudioProbe.class);
        monitor = mockStatic(AudioStateMonitor.class);
        launcher = mockStatic(GptLauncher.class);
        audio.when(AudioProbe::isRunning).thenReturn(true);
        engine = mock(KwsEngine.class);
        when(engine.isLoaded()).thenReturn(true);
        ScheduledExecutorService executor = mock(ScheduledExecutorService.class);
        doAnswer(call -> {
            call.getArgument(0, Runnable.class).run();
            return null;
        }).when(executor).execute(any(Runnable.class));
        when(executor.schedule(any(Runnable.class), anyLong(), any(TimeUnit.class)))
                .thenAnswer(call -> {
                    delayed.add(call.getArgument(0));
                    return mock(ScheduledFuture.class);
                });
        feedback = mock(WakeFeedback.class);
        when(feedback.playArrival(any(), any())).thenReturn(VoiceDiagnostics.Event.SOUND_DONE);
        controller = new WakeController(RuntimeEnvironment.getApplication(), engine, executor, feedback);
    }

    @After
    public void tearDown() {
        controller.stop();
        launcher.close();
        monitor.close();
        audio.close();
    }

    private void listen() {
        controller.start();
        controller.onFirstFrame();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test
    public void lockedWakeUsesNotificationAndNeverLaunchesDirectly() {
        listen();
        when(feedback.locked()).thenReturn(true);
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onKeyword("wake");
        delayed.get(delayed.size() - 1).run();
        verify(feedback).play(any());
        verify(feedback).notifyLocked();
        launcher.verifyNoInteractions();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test
    public void russianGreetingStaysLocalEvenWhenLocked() {
        WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
        listen();
        when(feedback.locked()).thenReturn(true);
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onKeyword(RussianWakeGate.TARGET);
        delayed.get(delayed.size()-1).run();
        verify(feedback).play(eq(LocalVoicePack.GREETING), any(), isNull());
        verify(feedback, never()).notifyLocked();
        launcher.verifyNoInteractions();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test
    public void explicitRussianGptCommandUsesDismissClipAndLockedNotification() {
        WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
        listen();
        when(feedback.locked()).thenReturn(true);
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onKeyword(RussianWakeGate.GPT_PHRASES[0]);
        delayed.get(delayed.size()-1).run();
        verify(feedback).play(eq(LocalVoicePack.DISMISS), any(), isNull());
        verify(feedback).notifyLocked();
        launcher.verifyNoInteractions();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test
    public void explicitRussianGptCommandLaunchesWhenUnlocked() {
        WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
        listen();
        controller.onKeyword(RussianWakeGate.GPT_PHRASES[0]);
        delayed.get(delayed.size()-1).run();
        launcher.verify(() -> GptLauncher.launchDirect(any()));
        assertEquals(WakeController.State.CHATGPT_LAUNCHING, controller.state());
    }

    @Test
    public void unknownRussianCommandCannotLaunch() {
        WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
        listen();
        controller.onKeyword("джарвис запусти");
        verify(feedback, never()).notifyLocked();
        launcher.verifyNoInteractions();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test
    public void testModeDoesNotPlayOrLaunch() {
        listen();
        boolean old = Cfg.evalMode;
        Cfg.evalMode = true;
        try {
            controller.onKeyword("wake");
            verify(feedback, never()).play(any());
            verify(feedback, never()).notifyLocked();
            launcher.verifyNoInteractions();
        } finally { Cfg.evalMode = old; }
    }

    @Test
    public void queuedLaunchDoesNotRunAfterStop() {
        listen();
        controller.onKeyword("wake");
        assertEquals(WakeController.State.MIC_HANDOFF, controller.state());
        Runnable launch = delayed.get(delayed.size() - 1);
        controller.stop();
        launch.run();
        launcher.verifyNoInteractions();
        assertEquals(WakeController.State.STOPPED, controller.state());
    }

    @Test
    public void editingKeywordDuringVoiceKeepsMicrophoneReleased() {
        listen();
        controller.onKeyword("wake");
        delayed.get(delayed.size() - 1).run();
        monitor.when(AudioStateMonitor::isVoiceConfirmed).thenReturn(true);
        controller.onAudioStateChanged("voice started");
        assertEquals(WakeController.State.VOICE_ACTIVE, controller.state());
        clearInvocations(engine);

        controller.restartStream();

        assertEquals(WakeController.State.VOICE_ACTIVE, controller.state());
        verify(engine, never()).newStream();
    }

    @Test
    public void incomingCallPausesWithoutWaitingForWakeWord() {
        listen();
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(true);
        controller.onAudioStateChanged("incoming call");
        assertEquals(WakeController.State.EXTERNAL_COMMUNICATION, controller.state());
        audio.verify(AudioProbe::stop);
    }

    @Test
    public void startingDuringCallDoesNotOpenMicrophone() {
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(true);
        controller.start();
        assertEquals(WakeController.State.EXTERNAL_COMMUNICATION, controller.state());
        audio.verify(() -> AudioProbe.start(anyString()), never());
    }

    @Test
    public void lateCallbacksCannotReviveStoppedController() {
        listen();
        controller.stop();
        clearInvocations(engine);
        controller.onKeyword("late wake");
        controller.restartStream();
        controller.onAudioStateChanged("late callback");
        assertEquals(WakeController.State.STOPPED, controller.state());
        assertEquals(0, controller.acceptedHits());
        verify(engine, never()).newStream();
    }

    @Test
    public void modelReadyDoesNotImplyMicrophoneReady() {
        audio.when(AudioProbe::isRunning).thenReturn(false);
        controller.start();
        assertNotEquals(WakeController.State.KWS_LISTENING, controller.state());
        audio.when(AudioProbe::isRunning).thenReturn(true);
        controller.onFirstFrame();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test
    public void captureFailureReleasesMicrophoneAndShowsError() {
        listen();
        controller.onCaptureError("READ_ERR-6");
        assertEquals(WakeController.State.ERROR, controller.state());
        audio.verify(AudioProbe::stop);
    }

    @Test
    public void callEndingReacquiresMicrophoneAndStream() {
        listen();
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(true);
        controller.onAudioStateChanged("call started");
        clearInvocations(engine);
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(false);
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onAudioStateChanged("call ended");
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        audio.verify(() -> AudioProbe.start("REACQUIRE"));
        verify(engine).newStream();
    }

    @Test
    public void callEndingRecordsOneSuccessfulReacquisitionAndStopClearsIt() {
        listen();
        assertNull(controller.voiceDiagnostics());
        controller.setVoiceDiagnostics(true);
        assertNotNull(controller.voiceDiagnostics());
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(true);
        controller.onAudioStateChanged("call started");
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(false);
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onAudioStateChanged("call ended");
        assertEquals(1, controller.voiceDiagnostics().count(VoiceDiagnostics.Event.RETURN_START));
        assertEquals(1, controller.voiceDiagnostics().count(VoiceDiagnostics.Event.RETURN_OK));
        assertEquals(1, controller.voiceDiagnostics().count(VoiceDiagnostics.Event.MIC_RECOVERY_ATTEMPT));
        assertEquals(VoiceDiagnostics.Event.RETURN_OK,
                controller.voiceDiagnostics().last(VoiceDiagnostics.Stage.REACQUIRE));
        assertEquals(1, controller.voiceDiagnostics().timingCount(VoiceDiagnostics.Timing.MIC_RETURN));
        controller.stop();
        assertNull(controller.voiceDiagnostics());
    }

    @Test
    public void lateKeywordUsesTheOriginalDiagnosticSession() {
        listen();
        controller.setVoiceDiagnostics(true);
        VoiceDiagnostics.Session stale = controller.diagnosticSession();
        assertNotNull(stale);
        controller.resetVoiceDiagnostics();
        controller.onKeyword(RussianWakeGate.TARGET, stale);
        assertEquals(1, controller.acceptedHits());
        assertEquals(0, controller.voiceDiagnostics().count(VoiceDiagnostics.Event.HIT_ACCEPTED));
    }

    @Test public void exactDateRunsOfflineAndReacquiresTheMicrophone() {
        WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
        listen();
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onKeyword(RussianWakeGate.DATE);
        delayed.get(delayed.size() - 1).run();
        verify(feedback).speakNeural(startsWith("Сегодня "), any(), isNull());
        verify(feedback).reportLocal(controller.lastLocalReport());
        launcher.verifyNoInteractions();
        assertEquals(1, controller.localCommands());
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        assertEquals("Сегодня двадцать девятое февраля, сэр.",
                RussianSpeechText.date(java.time.LocalDate.of(2024, 2, 29)));
    }

    @Test public void arrivalDeferredDuringHandoffIsPlayedOnceAfterMicrophoneReturns() {
        try (var td = mockStatic(TdHandsFree.class)) {
            var scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.onKeyword(RussianWakeGate.DATE);
            var finishDate = delayed.get(delayed.size() - 1);
            controller.tdArrival(scope, true, () -> true);
            var retry = delayed.get(delayed.size() - 1);
            assertNotSame(finishDate, retry);
            controller.tdArrival(scope, true, () -> true);
            assertSame(retry, delayed.get(delayed.size() - 1));
            finishDate.run();
            retry.run();
            delayed.get(delayed.size() - 1).run();
            verify(feedback, times(1)).playArrival(any(), isNull());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void coalescedArrivalRetainsNewerUnreadEvidenceWhenFirstIsCleared() {
        try (var td = mockStatic(TdHandsFree.class)) {
            var scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.onKeyword(RussianWakeGate.DATE);
            var finishDate = delayed.get(delayed.size() - 1);
            var firstUnread = new java.util.concurrent.atomic.AtomicBoolean(true);
            controller.tdArrival(scope, false, firstUnread::get);
            var retry = delayed.get(delayed.size() - 1);
            controller.tdArrival(scope, true, () -> true);
            firstUnread.set(false);
            assertSame(retry, delayed.get(delayed.size() - 1));
            finishDate.run();
            retry.run();
            delayed.get(delayed.size() - 1).run();
            retry.run();
            verify(feedback, times(1)).playArrival(any(), isNull());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void coalescingDoesNotExtendFirstArrivalExpiry() {
        try (var td = mockStatic(TdHandsFree.class)) {
            var scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.onKeyword(RussianWakeGate.DATE);
            var finishDate = delayed.get(delayed.size() - 1);
            controller.tdArrival(scope, false, () -> true);
            var retry = delayed.get(delayed.size() - 1);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(
                    java.time.Duration.ofMillis(WakeController.TD_ALERT_TTL_MS - 1));
            controller.tdArrival(scope, true, () -> true);
            assertSame(retry, delayed.get(delayed.size() - 1));
            retry.run();
            var expiry = delayed.get(delayed.size() - 1);
            assertNotSame(retry, expiry);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1));
            finishDate.run();
            expiry.run();
            expiry.run();
            verify(feedback, never()).playArrival(any(), any());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void pendingArrivalEvidenceIsBoundedToFourChecks() {
        try (var td = mockStatic(TdHandsFree.class)) {
            var scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.onKeyword(RussianWakeGate.DATE);
            var finishDate = delayed.get(delayed.size() - 1);
            controller.tdArrival(scope, false, () -> false);
            var retry = delayed.get(delayed.size() - 1);
            for (int i = 0; i < 3; i++) controller.tdArrival(scope, false, () -> false);
            // The only relevant evidence is beyond the documented capacity.
            controller.tdArrival(scope, true, () -> true);
            assertSame(retry, delayed.get(delayed.size() - 1));
            finishDate.run();
            retry.run();
            verify(feedback, never()).playArrival(any(), any());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void successfulArrivalRateLimitEndsAtFiveSecondsAfterPlayback() {
        try (var td = mockStatic(TdHandsFree.class)) {
            var scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.tdArrival(scope, false, () -> true);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(400));
            delayed.get(delayed.size() - 1).run();
            verify(feedback, times(1)).playArrival(any(), isNull());
            controller.tdArrival(scope, true, () -> true);
            var retry = delayed.get(delayed.size() - 1);
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(4999));
            retry.run();
            verify(feedback, times(1)).playArrival(any(), isNull());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
            org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMillis(1));
            delayed.get(delayed.size() - 1).run();
            assertEquals(WakeController.State.MIC_HANDOFF, controller.state());
            delayed.get(delayed.size() - 1).run();
            retry.run();
            verify(feedback, times(2)).playArrival(any(), isNull());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void replacementScopeCancelsAnAlreadyScheduledArrivalBeforePlayback() {
        try (var td = mockStatic(TdHandsFree.class)) {
            var scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            controller.tdArrival(scope, false, () -> true);
            td.when(TdHandsFree::alertScope).thenReturn(new Object());
            delayed.get(delayed.size() - 1).run();
            verify(feedback, never()).playArrival(any(), any());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void expiryAndCallsCannotBecomeQueuedPlayback() {
        usingArrivalDecision(WakeController.State.KWS_LISTENING, true, false, WakeController.Arrival.EXPIRED);
        usingArrivalDecision(WakeController.State.EXTERNAL_COMMUNICATION, false, true, WakeController.Arrival.CALL);
        usingArrivalDecision(WakeController.State.MIC_HANDOFF, false, false, WakeController.Arrival.AUDIO_BUSY);
    }

    @Test public void staleCaptureCannotDeliverAHitOrStopNewCapture() {
        listen();
        controller.setVoiceDiagnostics(true);
        var session = controller.diagnosticSession();
        audio.when(AudioProbe::generation).thenReturn(8L);
        controller.onKeyword(7L, RussianWakeGate.TARGET, session, null);
        controller.onCaptureError(7L, "READ_ERROR", true);
        assertEquals(0, controller.acceptedHits());
        assertEquals(2, session.snapshot().count(VoiceDiagnostics.Event.MIC_STALE_CALLBACK));
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test public void releaseTimeoutDoesNotStartPlaybackOrCreateASecondCapture() {
        WakeWordStore.saveRussian(RuntimeEnvironment.getApplication());
        listen();
        audio.when(AudioProbe::hasWorker).thenReturn(true);
        controller.onKeyword(RussianWakeGate.DATE);
        assertEquals(WakeController.State.ERROR, controller.state());
        assertEquals("MIC_RELEASE_TIMEOUT", controller.microphoneFault());
        assertTrue(delayed.isEmpty());
        audio.verify(() -> AudioProbe.start("REACQUIRE"), never());
    }

    @Test public void duplicateFailureDoesNotStartConcurrentCaptureAndStopInvalidatesRetry() {
        listen();
        controller.setVoiceDiagnostics(true);
        audio.when(AudioProbe::isRunning).thenReturn(false);
        controller.onCaptureError(0L, "READ_ERROR", true);
        controller.onCaptureError(0L, "READ_ERROR", true);
        assertEquals(WakeController.State.KWS_REACQUIRING, controller.state());
        audio.verify(() -> AudioProbe.start("REACQUIRE"), times(1));
        var pending = delayed.get(delayed.size() - 1);
        controller.stop();
        pending.run();
        audio.verify(() -> AudioProbe.start("REACQUIRE"), times(1));
        assertEquals(WakeController.State.STOPPED, controller.state());
    }

    @Test public void atMostTwoStartsAreAllowedBeforeRecoveryFailsClosed() {
        listen();
        controller.setVoiceDiagnostics(true);
        audio.when(AudioProbe::isRunning).thenReturn(false);
        controller.onCaptureError(0L, "READ_ERROR", true);
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(3));
        delayed.get(delayed.size() - 1).run();
        delayed.get(delayed.size() - 1).run();
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(3));
        delayed.get(delayed.size() - 1).run();
        assertEquals(WakeController.State.ERROR, controller.state());
        assertEquals("MIC_REACQUIRE_TIMEOUT", controller.microphoneFault());
        audio.verify(() -> AudioProbe.start("REACQUIRE"), times(2));
        var diagnostics = controller.voiceDiagnostics();
        assertEquals(2, diagnostics.count(VoiceDiagnostics.Event.MIC_RECOVERY_ATTEMPT));
        assertEquals(1, diagnostics.count(VoiceDiagnostics.Event.RETURN_TIMEOUT));
        assertEquals(0, diagnostics.count(VoiceDiagnostics.Event.RETURN_CAPTURE_ERROR));
        assertEquals(VoiceDiagnostics.Event.RETURN_TIMEOUT, diagnostics.last(VoiceDiagnostics.Stage.REACQUIRE));
        assertEquals(0, diagnostics.timingCount(VoiceDiagnostics.Timing.MIC_RETURN));
    }

    @Test public void arrivalIsCancelledAfterEvidenceIsClearedAndMicReturns() {
        try (var td = mockStatic(TdHandsFree.class)) {
            Object scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            var unread = new java.util.concurrent.atomic.AtomicBoolean(true);
            controller.tdArrival(scope, false, unread::get);
            unread.set(false);
            var callback = delayed.get(delayed.size() - 1);
            callback.run();
            callback.run();
            verify(feedback, never()).playArrival(any(), any());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void failedSoundDoesNotThrottleAnIndependentNewArrival() {
        try (var td = mockStatic(TdHandsFree.class)) {
            Object scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            when(feedback.playArrival(any(), any())).thenReturn(VoiceDiagnostics.Event.SOUND_TRACK_WRITE,
                    VoiceDiagnostics.Event.SOUND_DONE);
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.tdArrival(scope, false, () -> true);
            delayed.get(delayed.size() - 1).run();
            controller.tdArrival(scope, true, () -> true);
            delayed.get(delayed.size() - 1).run();
            verify(feedback, times(2)).playArrival(any(), any());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void alertRevokedOnLockDuringPlaybackDoesNotReplayAfterUnlock() {
        try (var td = mockStatic(TdHandsFree.class)) {
            Object scope = new Object();
            td.when(TdHandsFree::alertScope).thenReturn(scope);
            td.when(() -> TdHandsFree.allowed(any())).thenReturn(true);
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            when(feedback.playArrival(any(), any())).thenAnswer(call -> {
                var abort = call.getArgument(0, java.util.function.BooleanSupplier.class);
                assertFalse(abort.getAsBoolean());
                td.when(() -> TdHandsFree.unlocked(any())).thenReturn(false);
                assertTrue(abort.getAsBoolean());
                return VoiceDiagnostics.Event.SOUND_INTERRUPTED;
            });
            listen();
            monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
            controller.tdArrival(scope, false, () -> true);
            delayed.get(delayed.size() - 1).run();
            controller.revokeTdAlerts();
            td.when(() -> TdHandsFree.unlocked(any())).thenReturn(true);
            for (var callback : java.util.List.copyOf(delayed)) callback.run();
            verify(feedback, times(1)).playArrival(any(), any());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    @Test public void cancelledDraftCannotTakeMicrophoneOrReadANewSession() {
        try (var td = mockStatic(TdHandsFree.class)) {
            listen();
            controller.tdDraftReady(0L, new TdHandsFree.DraftCompletion(11L, true), null);
            verify(feedback, never()).speakNeural(anyString(), any(), any());
            assertTrue(delayed.isEmpty());
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
        }
    }

    private static void usingArrivalDecision(WakeController.State state, boolean expired, boolean call,
                                             WakeController.Arrival expected) {
        assertEquals(expected, WakeController.arrivalDecision(true, expired, false, call, state, false, false));
    }

    @Test
    public void failedModelLoadReleasesMicrophone() throws Exception {
        doThrow(new IllegalStateException("broken model")).when(engine).load(any());
        controller.start();
        assertEquals(WakeController.State.ERROR, controller.state());
        audio.verify(AudioProbe::stop);
    }

    @Test
    public void callEndingDuringModelLoadStillStartsCapture() throws Exception {
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(true);
        audio.when(AudioProbe::isRunning).thenReturn(false);
        doAnswer(call -> {
            monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(false);
            return null;
        }).when(engine).load(any());
        controller.start();
        audio.verify(() -> AudioProbe.start(anyString()));
    }

    @Test
    public void languageChangeDuringCallIsAppliedWhenListeningResumes() {
        listen();
        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(true);
        controller.onAudioStateChanged("call started");
        RuntimeEnvironment.getApplication().createDeviceProtectedStorageContext()
                .getSharedPreferences("wakeword", 0).edit()
                .putString("language", "ja").putString("phrase", "こんにちは")
                .putString("japanese_reading", "こんにちは").commit();
        clearInvocations(engine);
        controller.restartStream();
        verify(engine, never()).configure(any());

        monitor.when(AudioStateMonitor::isCommunicationMode).thenReturn(false);
        monitor.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        controller.onAudioStateChanged("call ended");
        verify(engine).configure(argThat(selection -> selection.language == WakeLanguage.JAPANESE
                && selection.phrase.equals("こんにちは")));
        verify(engine).newStream();
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }
}
