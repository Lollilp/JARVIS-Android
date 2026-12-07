package com.desmond.gptwake;

import static com.desmond.hybridcore.ReadOnlyDialogue.Utterance.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.PowerManager;
import com.desmond.hybridcore.HybridCore;
import com.desmond.hybridcore.ReadOnlyDialogue;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;
import org.robolectric.util.ReflectionHelpers;

/** Android controller with fake recorder, executor, audio state and feedback. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreContextControllerTest {
    private record Scheduled(long delay, Runnable callback) {}

    private final ArrayList<Scheduled> callbacks = new ArrayList<>();
    private MockedStatic<AudioProbe> audio;
    private MockedStatic<AudioStateMonitor> audioState;
    private MockedStatic<WakeService> service;
    private MockedStatic<WakeFeedback> voice;
    private MockedStatic<DeviceActions> device;
    private WakeFeedback feedback;
    private WakeController controller;
    private long microphone = 1;
    private boolean playable = true;
    private boolean questionSucceeds = true;
    private boolean locked;
    private boolean foreground = true;

    @Rule public final TestName testName = new TestName();

    @Before public void setup() throws Exception {
        boolean offCase = "offProfileIgnoresContextAndKeepsLegacyDate".equals(testName.getMethodName());
        assumeTrue("Run the controller test in its matching flag profile", offCase != BuildConfig.CORE_CONTEXT_DIALOGUE);
        var app = RuntimeEnvironment.getApplication();
        shadowOf(app.getSystemService(PowerManager.class)).setIsInteractive(true);
        WakeWordStore.saveRussian(app);
        var context = spy(app.getApplicationContext());
        // Playback tests use the production local formatter; no compiled app resources are required.
        doReturn("local read-only result").when(context).getString(anyInt(), any(Object[].class));
        doReturn(context).when(context).getApplicationContext();
        audio = mockStatic(AudioProbe.class);
        audio.when(AudioProbe::isRunning).thenReturn(true);
        audio.when(AudioProbe::generation).thenAnswer(ignored -> microphone);
        audio.when(() -> AudioProbe.start(anyString())).thenAnswer(ignored -> { microphone++; return null; });
        audioState = mockStatic(AudioStateMonitor.class);
        audioState.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        service = mockStatic(WakeService.class);
        service.when(WakeService::isForegroundNow).thenReturn(true);
        service.when(WakeService::isContextUiForeground).thenAnswer(ignored -> foreground);
        device = mockStatic(DeviceActions.class);
        device.when(() -> DeviceActions.locked(any(Context.class))).thenAnswer(ignored -> locked);
        voice = mockStatic(WakeFeedback.class);
        voice.when(() -> WakeFeedback.enabled(any(Context.class))).thenReturn(true);
        voice.when(() -> WakeFeedback.neuralEnabled(any(Context.class))).thenReturn(true);
        voice.when(() -> WakeFeedback.neuralAvailable(any(Context.class))).thenAnswer(ignored -> playable);
        feedback = mock(WakeFeedback.class);
        when(feedback.speakContextQuestion(any(), isNull()))
                .thenAnswer(call -> questionSucceeds && !call.getArgument(0, BooleanSupplier.class).getAsBoolean());
        var engine = mock(KwsEngine.class);
        when(engine.isLoaded()).thenReturn(true);
        var exec = mock(ScheduledExecutorService.class);
        doAnswer(call -> { call.getArgument(0, Runnable.class).run(); return null; })
                .when(exec).execute(any(Runnable.class));
        when(exec.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            callbacks.add(new Scheduled(call.getArgument(1), call.getArgument(0)));
            return mock(ScheduledFuture.class);
        });
        controller = new WakeController(context, engine, exec, feedback);
        controller.start();
        var assets = Path.of(System.getProperty("ctx.assets", "../hybrid-core/src/main/assets"));
        if (!Files.isDirectory(assets)) assets = Path.of("hybrid-core/src/main/assets");
        try (var contract = Files.newInputStream(assets.resolve(HybridCore.CONTRACT_ASSET));
             var bundle = Files.newInputStream(assets.resolve(HybridCore.LIBRARY_ASSET))) {
            ReflectionHelpers.setField(controller, "contextDialogue", HybridCore.open(contract, bundle).newReadOnlyDialogue());
        }
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @After public void teardown() {
        if (controller != null) controller.stop();
        if (voice != null) voice.close();
        if (device != null) device.close();
        if (service != null) service.close();
        if (audioState != null) audioState.close();
        if (audio != null) audio.close();
    }

    private void drainHandoff() {
        var index = callbacks.size() - 1;
        assertEquals(250, callbacks.get(index).delay());
        callbacks.remove(index).callback().run();
    }

    private void input(ReadOnlyDialogue.Capture capture, ReadOnlyDialogue.Utterance phrase) {
        assertNotNull(capture);
        controller.onContext(microphone, new CoreContextGate.Observation(capture, phrase));
    }

    private void ask(ReadOnlyDialogue.Utterance phrase) {
        input(controller.contextCapture(microphone), phrase);
        assertEquals(WakeController.State.MIC_HANDOFF, controller.state());
    }

    @Test public void offProfileIgnoresContextAndKeepsLegacyDate() {
        assertNull(controller.contextCapture(microphone));
        var dialogue = ReflectionHelpers.<ReadOnlyDialogue>getField(controller, "contextDialogue");
        input(dialogue.capture(microphone, 0), ASK);
        verify(feedback, never()).speakContextQuestion(any(), any());
        controller.onKeyword(microphone, RussianWakeGate.DATE, null, null);
        drainHandoff();
        verify(feedback).speakNeural(startsWith("Сегодня"), any(), isNull());
    }

    @Test public void exactDateThenTimeUseFreshMicrophoneAndTypedHandler() {
        for (var question : new ReadOnlyDialogue.Utterance[]{ASK, ASK_ALTERNATIVE}) {
            var oldMicrophone = microphone;
            ask(question);
            verify(feedback, never()).speakNeural(anyString(), any(), any());
            drainHandoff();
            assertTrue(microphone > oldMicrophone);
            assertNull(controller.contextCapture(oldMicrophone));
            var reply = controller.contextCapture(microphone);
            assertTrue(reply.reply());
            input(reply, question == ASK ? DATE : TIME);
            drainHandoff();
            input(reply, DATE); // Old recorder and ticket.
            assertFalse(controller.contextCapture(microphone).reply());
            if (question == ASK) verify(feedback).speakNeural(startsWith("Сегодня"), any(), isNull());
            else verify(feedback).playTime(anyInt(), anyInt(), any(), isNull());
            clearInvocations(feedback);
        }
    }

    @Test public void noAnswerAfterUnavailableVoiceOrUnsuccessfulPlayback() {
        playable = false;
        input(controller.contextCapture(microphone), ASK);
        verify(feedback, never()).speakContextQuestion(any(), any());
        playable = true;
        questionSucceeds = false;
        ask(ASK);
        drainHandoff();
        assertFalse(controller.contextCapture(microphone).reply());
        verify(feedback, never()).speakNeural(anyString(), any(), any());
    }

    @Test public void lockDuringQuestionHandoffAndBackgroundDuringResultHandoffSuppressPlayback() {
        ask(ASK);
        locked = true;
        controller.invalidateContextDialogue(); // Same invalidation entry as screen-off.
        drainHandoff();
        verify(feedback, never()).speakContextQuestion(any(), any());
        locked = false;
        ask(ASK);
        drainHandoff();
        var reply = controller.contextCapture(microphone);
        input(reply, DATE);
        foreground = false;
        controller.invalidateContextDialogue(); // Same invalidation entry as onPause.
        drainHandoff();
        verify(feedback, never()).speakNeural(anyString(), any(), any());
        foreground = true;
        input(reply, DATE);
        assertFalse(controller.contextCapture(microphone).reply());
    }

    @Test public void stopAndLateSuccessfulTtsCannotOpenReplyCapture() {
        doAnswer(call -> {
            controller.stop();
            assertTrue(call.getArgument(0, BooleanSupplier.class).getAsBoolean());
            return true; // Stale sink callback, even if reported as successful.
        }).when(feedback).speakContextQuestion(any(), isNull());
        ask(ASK);
        drainHandoff();
        assertEquals(WakeController.State.STOPPED, controller.state());
        assertNull(controller.contextCapture(microphone));
        verify(feedback, never()).speakNeural(anyString(), any(), any());
    }

    @Test public void liveRecordingIsRequiredAndLosingItRevokesReply() {
        ask(ASK);
        audioState.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(false);
        drainHandoff();
        assertEquals(WakeController.State.KWS_REACQUIRING, controller.state());
        assertNull(controller.contextCapture(microphone));
        audioState.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        var poll = callbacks.get(callbacks.size() - 1);
        assertEquals(100, poll.delay());
        poll.callback().run();
        var capture = controller.contextCapture(microphone);
        assertTrue(capture.reply());
        audioState.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(false);
        controller.onAudioStateChanged("recordingConfig");
        audioState.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        input(capture, DATE);
        assertFalse(controller.contextCapture(microphone).reply());
        verify(feedback, never()).speakNeural(anyString(), any(), any());
    }

    @Test public void timeoutCancelAndUnsupportedReplyKeepListeningWithoutDispatch() {
        for (var answer : new ReadOnlyDialogue.Utterance[]{CANCEL, null, DATE}) {
            ask(ASK);
            drainHandoff();
            var reply = controller.contextCapture(microphone);
            if (answer == DATE) {
                ShadowSystemClock.advanceBy(Duration.ofMillis(25_000));
                callbacks.stream().filter(callback -> callback.delay() == 25_000).reduce((a, b) -> b)
                        .orElseThrow().callback().run();
            }
            input(reply, answer);
            assertEquals(WakeController.State.KWS_LISTENING, controller.state());
            assertFalse(controller.contextCapture(microphone).reply());
        }
        verify(feedback, never()).speakNeural(anyString(), any(), any());
        verify(feedback, never()).playTime(anyInt(), anyInt(), any(), any());
    }

    @Test public void independentLegacyTimeCommandKeepsControlWhenReplyPending() {
        ask(ASK);
        drainHandoff();
        var reply = controller.contextCapture(microphone);
        controller.onKeyword(microphone, RussianWakeGate.TIME3, null, null);
        drainHandoff();
        verify(feedback).playTime(anyInt(), anyInt(), any(), isNull());
        input(reply, DATE);
        verify(feedback, never()).speakNeural(anyString(), any(), any());
        assertFalse(controller.contextCapture(microphone).reply());
    }
}
