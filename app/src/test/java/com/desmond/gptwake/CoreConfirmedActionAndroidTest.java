package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.os.BatteryManager;
import android.os.PowerManager;
import android.provider.AlarmClock;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.time.ZonedDateTime;
import java.util.OptionalInt;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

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
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.getLifecycle()).thenReturn(lifecycle);
        when(activity.hasWindowFocus()).thenReturn(true);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(activity.getSystemService(PowerManager.class)).thenReturn(power);
        when(activity.getSystemService(BatteryManager.class)).thenReturn(battery);
        when(power.isInteractive()).thenReturn(true);
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(40);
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

    private static DeparturePlanner.Plan plan() {
        var now = ZonedDateTime.now().minusSeconds(1);
        return DeparturePlanner.plan(new DeparturePlanner.Request(now.plusMinutes(30), 80, null),
                now, OptionalInt.of(40));
    }
}
