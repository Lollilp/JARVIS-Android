package com.desmond.gptwake;

import static com.desmond.hybridcore.HybridCore.BATTERY_REQUEST;
import static com.desmond.gptwake.CoreReadOnlyRequest.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.robolectric.Shadows.shadowOf;

import android.content.Context;
import android.os.PowerManager;
import android.os.UserManager;
import com.desmond.hybridcore.ReadOnlyDialogue;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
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
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreBatteryControllerTest {
    @Rule public final TestName testName = new TestName();

    private final ArrayList<MockedStatic<?>> mocks = new ArrayList<>();
    private final ArrayList<Runnable> handoffs = new ArrayList<>();
    private MockedStatic<CoreBatteryReader> reader;
    private MockedStatic<AudioProbe> audio;
    private Context app;
    private PowerManager power;
    private WakeController controller;
    private WakeFeedback feedback;
    private long microphone;
    private boolean foreground = true;
    private boolean locked, reserved, corrupt, communication, readerLocksDevice, workerStuck;
    private boolean cleared = true;
    private boolean voiceReady = true;
    private OptionalInt capacity = OptionalInt.of(21);

    private <T> MockedStatic<T> fake(Class<T> type) {
        var mock = mockStatic(type);
        mocks.add(mock);
        return mock;
    }

    @Before public void setup() throws Exception {
        var name = testName.getMethodName();
        if (name.startsWith("natural")) {
            boolean off = "naturalOffStillAllowsLegacyDate".equals(name);
            assumeTrue(off != BuildConfig.CORE_NATURAL_READ_ONLY);
        } else {
            boolean off = "offRejectsEvenAnInjectedTicket".equals(name);
            assumeTrue(off != BuildConfig.CORE_BATTERY_VOICE);
        }
        if ("standaloneBatteryClosesContextButTimeDateStillWork".equals(name)) {
            assumeTrue(BuildConfig.CORE_CONTEXT_DIALOGUE);
        }
        app = spy(RuntimeEnvironment.getApplication().getApplicationContext());
        doReturn("local read-only result").when(app).getString(anyInt(), any(Object[].class));
        doReturn(app).when(app).getApplicationContext();
        power = app.getSystemService(PowerManager.class);
        shadowOf(power).setIsInteractive(true);
        WakeWordStore.saveRussian(app);
        audio = fake(AudioProbe.class);
        audio.when(AudioProbe::isRunning).thenReturn(true);
        audio.when(AudioProbe::generation).thenAnswer(ignored -> microphone);
        audio.when(() -> AudioProbe.start(anyString())).thenAnswer(ignored -> { microphone++; return null; });
        audio.when(AudioProbe::stop).thenAnswer(ignored -> { microphone++; return null; });
        audio.when(AudioProbe::hasWorker).thenAnswer(ignored -> workerStuck);
        var audioState = fake(AudioStateMonitor.class);
        audioState.when(AudioStateMonitor::hasOwnLiveCapture).thenReturn(true);
        audioState.when(AudioStateMonitor::ownCaptureCleared).thenAnswer(ignored -> cleared);
        audioState.when(AudioStateMonitor::isCommunicationMode).thenAnswer(ignored -> communication);
        var service = fake(WakeService.class);
        service.when(WakeService::isForegroundNow).thenReturn(true);
        service.when(WakeService::isContextUiForeground).thenAnswer(ignored -> foreground);
        fake(DeviceActions.class).when(() -> DeviceActions.locked(any(Context.class))).thenAnswer(ignored -> locked);
        fake(CommandStore.class).when(() -> CommandStore.reserves(any(), eq(BATTERY_REQUEST)))
                .thenAnswer(ignored -> {
                    if (corrupt) throw new CommandRegistry.Invalid(CommandRegistry.Error.DATA);
                    return reserved;
                });
        var voice = fake(WakeFeedback.class);
        voice.when(() -> WakeFeedback.enabled(any(Context.class))).thenReturn(true);
        voice.when(() -> WakeFeedback.neuralEnabled(any(Context.class))).thenReturn(true);
        voice.when(() -> WakeFeedback.neuralAvailable(any(Context.class))).thenAnswer(ignored -> voiceReady);
        feedback = mock(WakeFeedback.class);
        when(feedback.speakContextQuestion(any(), isNull())).thenReturn(true);
        reader = fake(CoreBatteryReader.class);
        reader.when(() -> CoreBatteryReader.read(app)).thenAnswer(ignored -> {
            if (readerLocksDevice) locked = true;
            return capacity;
        });
        var engine = mock(KwsEngine.class);
        when(engine.isLoaded()).thenReturn(true);
        var executor = mock(ScheduledExecutorService.class);
        doAnswer(call -> { call.getArgument(0, Runnable.class).run(); return null; })
                .when(executor).execute(any(Runnable.class));
        when(executor.schedule(any(Runnable.class), anyLong(), eq(TimeUnit.MILLISECONDS))).thenAnswer(call -> {
            if (call.getArgument(1, Long.class) == 250L) handoffs.add(call.getArgument(0));
            return mock(ScheduledFuture.class);
        });
        controller = new WakeController(app, engine, executor, feedback);
        controller.start();
        CoreBatteryVoiceTest.loadCore();
        // The straight JVM classpath has the signed files but no merged Android asset directory.
        ReflectionHelpers.setField(controller, "standaloneRequests", CoreReadOnlyRequest.verified(
                CoreBatteryVoiceTest.core, BuildConfig.CORE_BATTERY_VOICE, BuildConfig.CORE_NATURAL_READ_ONLY));
        if (BuildConfig.CORE_CONTEXT_DIALOGUE) {
            ReflectionHelpers.setField(controller, "contextDialogue", CoreBatteryVoiceTest.core.newReadOnlyDialogue());
        }
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @After public void teardown() {
        if (controller != null) controller.stop();
        for (int i = mocks.size() - 1; i >= 0; i--) mocks.get(i).close();
    }

    private CoreContextGate.StandaloneCapture initiate() {
        return initiate(BATTERY_ORIGINAL);
    }

    private CoreContextGate.StandaloneCapture initiate(CoreReadOnlyRequest request) {
        var capture = controller.standaloneCapture(microphone);
        assertNotNull(capture);
        deliver(capture, request);
        return capture;
    }

    private void deliver(CoreContextGate.StandaloneCapture capture) {
        deliver(capture, BATTERY_ORIGINAL);
    }

    private void deliver(CoreContextGate.StandaloneCapture capture, CoreReadOnlyRequest request) {
        var standalone = new CoreContextGate.Standalone(capture, request);
        controller.onContext(capture.microphone(), new CoreContextGate.Observation(null, null, standalone));
    }

    private void drain() {
        assertEquals(1, handoffs.size());
        handoffs.remove(0).run();
    }

    private void noSpeech() {
        verify(feedback, never()).speakNeural(anyString(), any(), any());
        verify(feedback, never()).reportLocal(anyString());
    }

    @Test public void offRejectsEvenAnInjectedTicket() {
        var available = controller.standaloneCapture(microphone);
        assertTrue(available == null || !available.approved().contains(BATTERY_ORIGINAL));
        var owner = ReflectionHelpers.getField(controller, "readOnlyLock");
        deliver(new CoreContextGate.StandaloneCapture(owner, microphone, 0, Set.of(BATTERY_ORIGINAL)));
        assertTrue(handoffs.isEmpty());
        reader.verifyNoInteractions();
        noSpeech();
    }

    @Test public void oneReadOneReportAndReplayIsIgnored() {
        var capture = initiate();
        reader.verifyNoInteractions();
        drain();
        deliver(capture);
        reader.verify(() -> CoreBatteryReader.read(app), times(1));
        verify(feedback, times(1)).speakNeural(eq("Заряд батареи — двадцать один процент, сэр."), any(), isNull());
        verify(feedback, never()).reportLocal(anyString());
        assertEquals(WakeController.State.KWS_LISTENING, controller.state());
    }

    @Test public void memoryChangesBatterySpeechAndLegacyDateKeepsItsAddress() throws Exception {
        assumeTrue(BuildConfig.CORE_MEMORY);
        shadowOf(app.getSystemService(UserManager.class)).setUserUnlocked(true);
        var path = app.getNoBackupFilesDir().toPath().resolve(CoreAddressMemory.FILE_NAME);
        try {
            assertEquals(CoreAddressMemory.Change.DONE, CoreAddressMemory.saveAt(
                    path, CoreAddressMemory.Form.NEUTRAL, () -> true));
            initiate();
            drain();
            verify(feedback).speakNeural(eq("Заряд батареи — двадцать один процент."), any(), isNull());

            controller.onKeyword(microphone, RussianWakeGate.DATE, null, null);
            drain();
            verify(feedback).speakNeural(argThat(line -> line.startsWith("Сегодня") && line.endsWith(", сэр.")),
                    any(), isNull());

            Files.delete(path);
            initiate();
            drain();
            verify(feedback).speakNeural(eq("Заряд батареи — двадцать один процент, сэр."), any(), isNull());
            reader.verify(() -> CoreBatteryReader.read(app), times(2));
        } finally {
            Files.deleteIfExists(path);
        }
    }

    @Test public void unavailableValueGetsOnlyTheOrdinaryUnknownResponse() {
        capacity = OptionalInt.empty();
        initiate();
        drain();
        reader.verify(() -> CoreBatteryReader.read(app), times(1));
        verify(feedback).speakNeural(eq("Не удалось определить заряд батареи, сэр."), any(), isNull());
        verify(feedback, never()).reportLocal(anyString());
    }

    @Test public void staleCaptureAndChangedConditionsSuppressReads() {
        var stale = controller.standaloneCapture(microphone);
        controller.invalidateContextDialogue();
        deliver(stale);
        assertTrue(handoffs.isEmpty());
        for (int phase = 0; phase < 6; phase++) {
            initiate();
            switch (phase) {
                case 0 -> locked = true;
                case 1 -> foreground = false;
                case 2 -> reserved = true;
                case 3 -> corrupt = true;
                case 4 -> cleared = false;
                case 5 -> shadowOf(power).setIsInteractive(false);
            }
            drain();
            locked = reserved = corrupt = false;
            foreground = cleared = true;
            shadowOf(power).setIsInteractive(true);
        }
        reader.verifyNoInteractions();
        noSpeech();
    }

    @Test public void stopDuringHandoffAborts() {
        initiate();
        controller.stop();
        drain();
        reader.verifyNoInteractions();
        noSpeech();
    }

    @Test public void activeCommunicationAndFailedReleaseDoNotRead() {
        initiate();
        communication = true;
        controller.onAudioStateChanged("modeChange");
        drain();
        reader.verifyNoInteractions();
        noSpeech();
        communication = false;
        controller.onAudioStateChanged("modeChange");
        workerStuck = true;
        initiate();
        assertTrue(handoffs.isEmpty());
        reader.verifyNoInteractions();
        noSpeech();
    }

    @Test public void lockAfterReadCannotSpeakAndUnavailableVoiceDoesNotRead() {
        voiceReady = false;
        initiate();
        assertTrue(handoffs.isEmpty());
        reader.verifyNoInteractions();
        voiceReady = true;
        readerLocksDevice = true;
        initiate();
        drain();
        reader.verify(() -> CoreBatteryReader.read(app), times(1));
        noSpeech();
    }

    @Test public void playbackAbortPredicateRevokesTheResultOnLock() {
        when(feedback.speakNeural(anyString(), any(), isNull())).thenAnswer(call -> {
            var abort = call.getArgument(1, java.util.function.BooleanSupplier.class);
            assertFalse(abort.getAsBoolean());
            locked = true;
            assertTrue(abort.getAsBoolean());
            return true;
        });
        initiate();
        drain();
        reader.verify(() -> CoreBatteryReader.read(app), times(1));
        verify(feedback).speakNeural(anyString(), any(), isNull());
        verify(feedback, never()).reportLocal(anyString());
    }

    @Test public void standaloneBatteryClosesContextButTimeDateStillWork() {
        var ask = controller.contextCapture(microphone);
        controller.onContext(microphone, new CoreContextGate.Observation(ask, ReadOnlyDialogue.Utterance.ASK));
        drain();
        var pending = controller.contextCapture(microphone);
        assertTrue(pending.reply());
        initiate();
        drain();
        assertFalse(controller.contextCapture(microphone).reply());
        controller.onContext(pending.microphone(), new CoreContextGate.Observation(pending, ReadOnlyDialogue.Utterance.DATE));
        verify(feedback, times(1)).speakNeural(anyString(), any(), any());
        assertTrue(handoffs.isEmpty());

        ask = controller.contextCapture(microphone);
        controller.onContext(microphone, new CoreContextGate.Observation(ask, ReadOnlyDialogue.Utterance.ASK_ALTERNATIVE));
        drain();
        var current = controller.contextCapture(microphone);
        assertTrue(current.reply());
        controller.onContext(microphone, new CoreContextGate.Observation(current, ReadOnlyDialogue.Utterance.TIME));
        drain();
        verify(feedback, times(1)).playTime(anyInt(), anyInt(), any(), any());
        reader.verify(() -> CoreBatteryReader.read(app), times(1));
    }

    @Test public void naturalTimeAndDateUseExistingHandlersOnce() {
        var time = initiate(CURRENT_TIME);
        drain();
        deliver(time, CURRENT_TIME);
        verify(feedback, times(1)).playTime(anyInt(), anyInt(), any(), any());
        var date = initiate(CURRENT_DATE);
        drain();
        deliver(date, CURRENT_DATE);
        verify(feedback, times(1)).speakNeural(startsWith("Сегодня"), any(), any());
        verify(feedback, never()).reportLocal(anyString());
        reader.verifyNoInteractions();
    }

    @Test public void naturalBatteryStillRequiresTheBatteryCapability() {
        var capture = initiate(BATTERY_REMAINING);
        if (BuildConfig.CORE_BATTERY_VOICE) {
            drain();
            deliver(capture, BATTERY_REMAINING);
            reader.verify(() -> CoreBatteryReader.read(app), times(1));
            verify(feedback).speakNeural(startsWith("Заряд батареи"), any(), any());
        } else {
            assertTrue(handoffs.isEmpty());
            reader.verifyNoInteractions();
            noSpeech();
        }
    }

    @Test public void naturalLockAndStopCancelDeferredOutput() {
        initiate(CURRENT_DATE);
        locked = true;
        drain();
        locked = false;
        initiate(CURRENT_HOUR);
        controller.stop();
        drain();
        noSpeech();
        verify(feedback, never()).playTime(anyInt(), anyInt(), any(), any());
        reader.verifyNoInteractions();
    }

    @Test public void naturalKnownTicketIsRevokedAcrossPauseAndResume() {
        var stale = controller.standaloneCapture(microphone);
        foreground = false;
        controller.invalidateContextDialogue();
        foreground = true;
        deliver(stale, CURRENT_DATE);
        assertTrue(handoffs.isEmpty());
        noSpeech();
        reader.verifyNoInteractions();
    }

    @Test public void naturalDateIsIndependentOfThePendingChoice() {
        assumeTrue(BuildConfig.CORE_CONTEXT_DIALOGUE);
        var ask = controller.contextCapture(microphone);
        controller.onContext(microphone, new CoreContextGate.Observation(ask, ReadOnlyDialogue.Utterance.ASK));
        drain();
        var pending = controller.contextCapture(microphone);
        assertTrue(pending.reply());

        initiate(TODAY_NUMBER);
        drain();
        assertFalse(controller.contextCapture(microphone).reply());
        controller.onContext(pending.microphone(), new CoreContextGate.Observation(pending, ReadOnlyDialogue.Utterance.DATE));
        verify(feedback, times(1)).speakNeural(startsWith("Сегодня"), any(), any());
        assertTrue(handoffs.isEmpty());
    }

    @Test public void naturalOffStillAllowsLegacyDate() {
        var owner = ReflectionHelpers.getField(controller, "readOnlyLock");
        deliver(new CoreContextGate.StandaloneCapture(owner, microphone, 0, Set.of(CURRENT_DATE)), CURRENT_DATE);
        assertTrue(handoffs.isEmpty());
        noSpeech();
        controller.onKeyword(microphone, RussianWakeGate.DATE, null, null);
        drain();
        verify(feedback).speakNeural(startsWith("Сегодня"), any(), any());
        reader.verifyNoInteractions();
    }
}
