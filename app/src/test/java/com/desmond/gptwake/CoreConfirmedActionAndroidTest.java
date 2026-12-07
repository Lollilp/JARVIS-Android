package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.provider.AlarmClock;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.mockito.MockedStatic;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import static com.desmond.gptwake.CoreConfirmedAction.Outcome.*;
import static org.junit.Assert.*;
import static org.junit.Assume.*;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreConfirmedActionAndroidTest {
    private final ComponentActivity activity = mock(ComponentActivity.class);
    private final KeyguardManager keyguard = mock(KeyguardManager.class);
    private final PowerManager power = mock(PowerManager.class);
    private final BatteryManager battery = mock(BatteryManager.class);
    private final LifecycleRegistry lifecycle = LifecycleRegistry.createUnsafe(activity);

    @Test public void existingIntentKeepsTheClockUserInterface() {
        var intent = MediaTimeControl.timerIntent(CoreConfirmedAction.TIMER_SECONDS);
        assertEquals(AlarmClock.ACTION_SET_TIMER, intent.getAction());
        assertEquals(300, intent.getIntExtra(AlarmClock.EXTRA_LENGTH, -1));
        assertFalse(intent.getBooleanExtra(AlarmClock.EXTRA_SKIP_UI, true));
    }

    @Test public void disabledProductionEntryDoesNotTouchAndroidOrClock() {
        assumeFalse(CoreConfirmedAction.enabled());
        var action = new CoreConfirmedAction(activity);
        var plan = plan();
        action.replacePlan(plan);
        assertEquals(DISABLED, action.propose(plan).outcome());
        verifyNoInteractions(activity);
    }

    @Test public void androidGuardsAndClockAdapterAreWiredWithoutLaunchingClock() {
        assumeTrue(CoreConfirmedAction.enabled());
        prepareActivity();
        var controller = mock(WakeController.class);
        when(controller.confirmedActionListeningSession()).thenReturn(new Object());
        try (var service = mockStatic(WakeService.class);
             var prefs = mockStatic(Prefs.class);
             var overlay = mockStatic(DirectAppLaunch.class);
             var audio = mockStatic(AudioStateMonitor.class);
             var clock = mockStatic(MediaTimeControl.class)) {
            service.when(WakeService::controller).thenReturn(controller);
            service.when(WakeService::isForegroundNow).thenReturn(true);
            prefs.when(() -> Prefs.listeningEnabled(activity)).thenReturn(true);
            overlay.when(() -> DirectAppLaunch.hasPermission(activity)).thenReturn(true);
            clock.when(() -> MediaTimeControl.timerEnabled(activity)).thenReturn(true);
            clock.when(() -> MediaTimeControl.timer(activity, 300)).thenReturn(MediaTimeControl.Result.REQUESTED);
            var action = new CoreConfirmedAction(activity);
            var plan = plan();
            action.replacePlan(plan);
            audio.when(AudioStateMonitor::confirmedActionCommunicationEpoch).thenReturn(-1L);
            assertEquals(COMMUNICATION_UNAVAILABLE, action.propose(plan).outcome());
            audio.when(AudioStateMonitor::confirmedActionCommunicationEpoch).thenReturn(0L);
            audio.when(() -> AudioStateMonitor.confirmedActionAudio(activity))
                    .thenReturn(AudioStateMonitor.ConfirmedActionAudio.CLEAR);

            var lock = action.propose(plan).proposal();
            assertNotNull(lock);
            when(keyguard.isDeviceLocked()).thenReturn(true);
            assertEquals(UI_UNAVAILABLE, action.confirm(lock));
            when(keyguard.isDeviceLocked()).thenReturn(false);

            var background = action.propose(plan).proposal();
            lifecycle.setCurrentState(Lifecycle.State.STARTED);
            assertEquals(UI_UNAVAILABLE, action.confirm(background));
            lifecycle.setCurrentState(Lifecycle.State.RESUMED);

            var noFocus = action.propose(plan).proposal();
            when(activity.hasWindowFocus()).thenReturn(false);
            assertEquals(UI_UNAVAILABLE, action.confirm(noFocus));
            when(activity.hasWindowFocus()).thenReturn(true);

            var stopped = action.propose(plan).proposal();
            when(controller.isStopped()).thenReturn(true);
            assertEquals(LISTENING_REQUIRED, action.confirm(stopped));
            when(controller.isStopped()).thenReturn(false);

            var restarted = action.propose(plan).proposal();
            when(controller.confirmedActionListeningSession()).thenReturn(new Object());
            assertEquals(STALE, action.confirm(restarted));

            var call = action.propose(plan).proposal();
            audio.when(AudioStateMonitor::confirmedActionCommunicationEpoch).thenReturn(1L);
            assertEquals(COMMUNICATION, action.confirm(call));

            var denied = action.propose(plan).proposal();
            overlay.when(() -> DirectAppLaunch.hasPermission(activity)).thenReturn(false);
            assertEquals(PERMISSION, action.confirm(denied));
            overlay.when(() -> DirectAppLaunch.hasPermission(activity)).thenReturn(true);
            clock.verify(() -> MediaTimeControl.timer(activity, 300), never());
            verifyNoInteractions(battery);

            var allowed = action.propose(plan).proposal();
            assertEquals(SENT, action.confirm(allowed));
            assertEquals(STALE, action.confirm(allowed));
            clock.verify(() -> MediaTimeControl.timer(activity, 300), times(1));
            verify(battery, times(1)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        }
    }

    @Test public void unavailableAudioServiceBlocksEvenWithRegisteredObservers() {
        assumeTrue(CoreConfirmedAction.enabled());
        try (var fixture = new LiveAudioFixture()) {
            fixture.prepare();
            var pending = fixture.action.propose(fixture.plan).proposal();
            assertNotNull(pending);
            when(activity.getSystemService(AudioManager.class)).thenReturn(null);
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.confirm(pending));
            assertEquals(STALE, fixture.action.confirm(pending));
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.propose(fixture.plan).outcome());
            verifyNoInteractions(battery);
            fixture.assertNoTimer();
        }
    }

    @Test public void nullRecordingConfigurationsBlockProposalAfterSuccessfulRegistration() {
        assumeTrue(CoreConfirmedAction.enabled());
        try (var fixture = new LiveAudioFixture()) {
            fixture.prepare();
            when(fixture.audio.getActiveRecordingConfigurations()).thenReturn(null);
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.propose(fixture.plan).outcome());
            verifyNoInteractions(battery);
            fixture.assertNoTimer();
        }
    }

    @Test public void liveModeReadFailureCannotUseCachedNormalMode() {
        assumeTrue(CoreConfirmedAction.enabled());
        try (var fixture = new LiveAudioFixture()) {
            fixture.prepare();
            when(fixture.audio.getMode()).thenThrow(new IllegalStateException("audio service disconnected"));
            assertEquals(AudioManager.MODE_NORMAL, AudioStateMonitor.mode());
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.propose(fixture.plan).outcome());
            verifyNoInteractions(battery);
            fixture.assertNoTimer();
        }
    }

    @Test public void unknownModeBeforeOrAfterReadingRecordingsBlocksProposal() {
        assumeTrue(CoreConfirmedAction.enabled());
        try (var fixture = new LiveAudioFixture()) {
            fixture.prepare();
            when(fixture.audio.getMode()).thenReturn(-1, AudioManager.MODE_NORMAL, -1);
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.propose(fixture.plan).outcome());
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.propose(fixture.plan).outcome());
            verifyNoInteractions(battery);
            fixture.assertNoTimer();
        }
    }

    @Test public void audioEvidenceLostDuringBatteryRecheckBlocksDispatchAndConsumesProposal() {
        assumeTrue(CoreConfirmedAction.enabled());
        try (var fixture = new LiveAudioFixture()) {
            fixture.prepare();
            var pending = fixture.action.propose(fixture.plan).proposal();
            assertNotNull(pending);
            when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenAnswer(call -> {
                when(fixture.audio.getActiveRecordingConfigurations()).thenThrow(new SecurityException("unavailable"));
                return 40;
            });
            assertEquals(COMMUNICATION_UNAVAILABLE, fixture.action.confirm(pending));
            verify(battery).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            doReturn(List.of()).when(fixture.audio).getActiveRecordingConfigurations();
            assertEquals(STALE, fixture.action.confirm(pending));
            fixture.assertNoTimer();
        }
    }

    @Test public void knownCallOrCommunicationCaptureBlocksAndNormalAudioAllowsOneRequest() {
        assumeTrue(CoreConfirmedAction.enabled());
        try (var fixture = new LiveAudioFixture()) {
            fixture.prepare();
            when(fixture.audio.getMode()).thenReturn(AudioManager.MODE_IN_CALL);
            assertEquals(COMMUNICATION, fixture.action.propose(fixture.plan).outcome());
            when(fixture.audio.getMode()).thenReturn(AudioManager.MODE_NORMAL, AudioManager.MODE_IN_COMMUNICATION);
            assertEquals(COMMUNICATION, fixture.action.propose(fixture.plan).outcome());
            when(fixture.audio.getMode()).thenReturn(AudioManager.MODE_NORMAL);
            var pending = fixture.action.propose(fixture.plan).proposal();
            assertNotNull(pending);
            var capture = mock(AudioRecordingConfiguration.class);
            when(capture.getClientAudioSource()).thenReturn(MediaRecorder.AudioSource.VOICE_COMMUNICATION);
            when(fixture.audio.getActiveRecordingConfigurations()).thenReturn(List.of(capture));
            assertEquals(COMMUNICATION, fixture.action.confirm(pending));
            verifyNoInteractions(battery);
            fixture.assertNoTimer();

            when(fixture.audio.getActiveRecordingConfigurations()).thenReturn(List.of());
            var allowed = fixture.action.propose(fixture.plan).proposal();
            assertNotNull(allowed);
            assertEquals(SENT, fixture.action.confirm(allowed));
            assertEquals(STALE, fixture.action.confirm(allowed));
            fixture.clock.verify(() -> MediaTimeControl.timer(activity, 300), times(1));
        }
    }

    private void prepareActivity() {
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.getLifecycle()).thenReturn(lifecycle);
        when(activity.hasWindowFocus()).thenReturn(true);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(activity.getSystemService(PowerManager.class)).thenReturn(power);
        when(activity.getSystemService(BatteryManager.class)).thenReturn(battery);
        when(power.isInteractive()).thenReturn(true);
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(40);
    }

    private final class LiveAudioFixture implements AutoCloseable {
        final AudioManager audio = mock(AudioManager.class);
        final CoreConfirmedAction action = new CoreConfirmedAction(activity);
        final DeparturePlanner.Plan plan = plan();
        final MockedStatic<WakeService> service = mockStatic(WakeService.class);
        final MockedStatic<Prefs> prefs = mockStatic(Prefs.class);
        final MockedStatic<DirectAppLaunch> overlay = mockStatic(DirectAppLaunch.class);
        final MockedStatic<MediaTimeControl> clock = mockStatic(MediaTimeControl.class);
        final AtomicBoolean installed = ReflectionHelpers.getStaticField(AudioStateMonitor.class, "INSTALLED");

        void prepare() {
            prepareActivity();
            var controller = mock(WakeController.class);
            when(controller.confirmedActionListeningSession()).thenReturn(new Object());
            service.when(WakeService::controller).thenReturn(controller);
            service.when(WakeService::isForegroundNow).thenReturn(true);
            prefs.when(() -> Prefs.listeningEnabled(activity)).thenReturn(true);
            overlay.when(() -> DirectAppLaunch.hasPermission(activity)).thenReturn(true);
            clock.when(() -> MediaTimeControl.timerEnabled(activity)).thenReturn(true);
            clock.when(() -> MediaTimeControl.timer(activity, 300)).thenReturn(MediaTimeControl.Result.REQUESTED);
            when(activity.getApplicationContext()).thenReturn(activity);
            when(activity.getSystemService(AudioManager.class)).thenReturn(audio);
            when(audio.getMode()).thenReturn(AudioManager.MODE_NORMAL);
            when(audio.getActiveRecordingConfigurations()).thenReturn(List.of());
            installed.set(false);
            ReflectionHelpers.setStaticField(AudioStateMonitor.class, "confirmedActionMonitoring", false);
            AudioStateMonitor.install(activity);
            assertTrue(AudioStateMonitor.confirmedActionCommunicationEpoch() >= 0);
            action.replacePlan(plan);
        }

        void assertNoTimer() {
            clock.verify(() -> MediaTimeControl.timer(activity, 300), never());
        }

        @Override public void close() {
            ReflectionHelpers.setStaticField(AudioStateMonitor.class, "am", null);
            ReflectionHelpers.setStaticField(AudioStateMonitor.class, "confirmedActionMonitoring", false);
            installed.set(false);
            clock.close();
            overlay.close();
            prefs.close();
            service.close();
        }
    }

    private static DeparturePlanner.Plan plan() {
        var now = ZonedDateTime.now().minusSeconds(1);
        return DeparturePlanner.plan(new DeparturePlanner.Request(now.plusMinutes(30), 80, null),
                now, OptionalInt.of(40));
    }
}
