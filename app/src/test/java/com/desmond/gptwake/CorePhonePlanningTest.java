package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.PowerManager;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static com.desmond.gptwake.DeparturePlanner.InputError.*;
import static com.desmond.gptwake.DeparturePlanner.Warning.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeFalse;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CorePhonePlanningTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T14:45:00Z"), ZoneId.of("Europe/Moscow"));
    private final ComponentActivity activity = mock(ComponentActivity.class);
    private final KeyguardManager keyguard = mock(KeyguardManager.class);
    private final PowerManager power = mock(PowerManager.class);
    private final BatteryManager battery = mock(BatteryManager.class);
    private final LifecycleRegistry lifecycle = LifecycleRegistry.createUnsafe(activity);

    @Before public void setup() {
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.getLifecycle()).thenReturn(lifecycle);
        when(activity.hasWindowFocus()).thenReturn(true);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(activity.getSystemService(PowerManager.class)).thenReturn(power);
        when(activity.getSystemService(BatteryManager.class)).thenReturn(battery);
        when(power.isInteractive()).thenReturn(true);
        // Setup calls above are not part of the explicit activation assertions.
        clearInvocations(activity, battery);
    }

    private static String tomorrow() {
        return LocalDate.now().plusDays(1).format(DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)) + " 16:00";
    }

    @Test public void flagOffCannotReadClockOrBatteryThroughTheUiEntry() {
        assumeFalse(CorePhonePlanning.enabled());
        var result = CorePhonePlanning.generate(activity, tomorrow(), "65");
        assertEquals(UNAVAILABLE, result.error());
        assertNull(result.plan());
        verifyNoInteractions(activity, battery);
    }

    @Test public void onlyGenerateReadsOneValueAndRegenerateUsesANewReading() {
        assumeTrue(CorePhonePlanning.enabled());
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(45, 75);
        var draft = CorePhonePlanning.Draft.empty().editDeparture(tomorrow()).editMinimum("60");
        assertNull(draft.result());
        verifyNoInteractions(battery);

        var first = draft.generate(activity);
        assertEquals(OptionalInt.of(45), first.result().plan().observedCharge());
        assertEquals(List.of(LOW_CHARGE), first.result().plan().warnings());
        var revised = first.editMinimum("70");
        assertNull(revised.result());
        var second = revised.generate(activity);
        assertEquals(OptionalInt.of(75), second.result().plan().observedCharge());
        assertEquals(70, second.result().plan().minimum());
        assertTrue(second.result().plan().warnings().isEmpty());
        assertNull(CorePhonePlanning.Draft.empty().result());
        assertEquals("", CorePhonePlanning.Draft.empty().departure());
        verify(battery, times(2)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        verifyNoMoreInteractions(battery);
    }

    @Test public void invalidInputAndUnavailableScreenNeverReadTheBattery() {
        assumeTrue(CorePhonePlanning.enabled());
        assertEquals(DEADLINE, CorePhonePlanning.generate(activity, "17:45", "60").error());
        assertEquals(MINIMUM, CorePhonePlanning.generate(activity, tomorrow(), "101").error());
        when(keyguard.isKeyguardLocked()).thenReturn(true);
        assertEquals(UNAVAILABLE, CorePhonePlanning.generate(activity, tomorrow(), "60").error());
        when(keyguard.isKeyguardLocked()).thenReturn(false);
        lifecycle.setCurrentState(Lifecycle.State.STARTED);
        assertEquals(UNAVAILABLE, CorePhonePlanning.generate(activity, tomorrow(), "60").error());
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.hasWindowFocus()).thenReturn(false);
        assertEquals(UNAVAILABLE, CorePhonePlanning.generate(activity, tomorrow(), "60").error());
        when(activity.hasWindowFocus()).thenReturn(true);
        when(power.isInteractive()).thenReturn(false);
        assertEquals(UNAVAILABLE, CorePhonePlanning.generate(activity, tomorrow(), "60").error());
        verifyNoInteractions(battery);
    }

    @Test public void batteryServiceUnavailableProducesAnUnknownSnapshot() {
        assumeTrue(CorePhonePlanning.enabled());
        when(activity.getSystemService(BatteryManager.class)).thenReturn(null);
        var result = CorePhonePlanning.generate(activity, tomorrow(), "60");
        assertNull(result.error());
        assertEquals(OptionalInt.empty(), result.plan().observedCharge());
        assertEquals(List.of(UNKNOWN_CHARGE), result.plan().warnings());
        verifyNoInteractions(battery);
    }

    @Test public void lockDuringBatteryReadDiscardsTheSnapshot() {
        assumeTrue(CorePhonePlanning.enabled());
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenAnswer(call -> {
            when(keyguard.isDeviceLocked()).thenReturn(true);
            return 75;
        });
        var result = CorePhonePlanning.generate(activity, tomorrow(), "60");
        assertEquals(UNAVAILABLE, result.error());
        assertNull(result.plan());
        verify(battery).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    }

    @Test public void controlledClockAndLifecycleChecksBoundSnapshotCreation() {
        var checks = new AtomicInteger();
        var refused = CorePhonePlanning.capture("2026-12-07 18:30", "60", CLOCK,
                () -> checks.incrementAndGet() == 1, () -> { throw new AssertionError("read after loss of foreground"); });
        assertEquals(UNAVAILABLE, refused.error());
        var plan = CorePhonePlanning.capture("2026-12-07 17:45", "60", CLOCK, () -> true, () -> OptionalInt.of(80));
        assertEquals(ZonedDateTime.now(CLOCK), plan.plan().capturedAt());
        assertEquals(List.of(EXPIRED), plan.plan().warnings());
    }

    @Test public void disabledGoalSessionDoesNotReadStorageOrBattery() {
        assumeFalse(CorePhonePlanning.goalSessionEnabled());
        var empty = CoreGoalSession.empty();
        assertEquals(CoreGoalSession.Question.GOAL, CorePhonePlanning.restoreGoalSession(activity).question());
        assertFalse(CorePhonePlanning.saveGoalSession(activity, empty));
        assertSame(empty, CorePhonePlanning.requestGoalPlan(activity, empty));
        verifyNoInteractions(activity, battery);
    }

    private SharedPreferences goalStore() {
        var store = RuntimeEnvironment.getApplication().getSharedPreferences("core_goal_session", Context.MODE_PRIVATE);
        assertTrue(store.edit().clear().commit());
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(store);
        return store;
    }

    @Test public void goalDraftRestoresWithoutReadingBatteryAndCancelClearsStoredState() {
        assumeTrue(CorePhonePlanning.goalSessionEnabled());
        var store = goalStore();
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(20, 75);
        var draft = CoreGoalSession.start(CoreGoalSession.Goal.PREPARE_PHONE)
                .editDeparture(tomorrow()).editMinimum("60");
        assertTrue(CorePhonePlanning.saveGoalSession(activity, draft));
        assertEquals("60", CorePhonePlanning.restoreGoalSession(activity).minimum());
        verifyNoInteractions(battery);

        var planned = CorePhonePlanning.requestGoalPlan(activity, draft);
        assertEquals(OptionalInt.of(20), planned.result().plan().observedCharge());
        assertTrue(CorePhonePlanning.saveGoalSession(activity, planned));
        var restored = CorePhonePlanning.restoreGoalSession(activity);
        assertNull(restored.result());
        assertTrue(restored.refreshRequired());
        verify(battery, times(1)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        var refreshed = CorePhonePlanning.requestGoalPlan(activity, restored);
        assertEquals(OptionalInt.of(75), refreshed.result().plan().observedCharge());
        verify(battery, times(2)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);

        assertTrue(CorePhonePlanning.saveGoalSession(activity, CoreGoalSession.empty()));
        assertFalse(store.contains("draft"));
        assertEquals(CoreGoalSession.Question.GOAL, CorePhonePlanning.restoreGoalSession(activity).question());
        verify(activity, never()).startActivity(any(android.content.Intent.class));
        verifyNoMoreInteractions(battery);
    }

    @Test public void lockedGoalCannotRestoreWriteOrRefresh() {
        assumeTrue(CorePhonePlanning.goalSessionEnabled());
        var store = goalStore();
        var draft = CoreGoalSession.start(CoreGoalSession.Goal.PREPARE_PHONE)
                .editDeparture(tomorrow()).editMinimum("60");
        assertTrue(CorePhonePlanning.saveGoalSession(activity, draft));
        var saved = store.getString("draft", null);
        when(keyguard.isDeviceLocked()).thenReturn(true);
        assertEquals(CoreGoalSession.Question.GOAL, CorePhonePlanning.restoreGoalSession(activity).question());
        assertFalse(CorePhonePlanning.saveGoalSession(activity, CoreGoalSession.empty()));
        assertNull(CorePhonePlanning.requestGoalPlan(activity, draft).result());
        assertEquals(saved, store.getString("draft", null));
        verifyNoInteractions(battery);
    }

    @Test public void historyPersistsWithoutAReadAndCancellationClearsBothEntries() {
        assumeTrue(GoalDecompositionEngine.enabled());
        var store = goalStore();
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(20, 75);
        var draft = CoreGoalSession.start(CoreGoalSession.Goal.PREPARE_PHONE)
                .editDeparture(tomorrow()).editMinimum("60");
        var first = CorePhonePlanning.requestGoalPlan(activity, draft);
        assertTrue(CorePhonePlanning.saveGoalSession(activity, first));
        var reopened = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals(first.goalPlan(), reopened.historicalGoalPlan());
        assertNull(reopened.goalPlan());
        assertNull(reopened.result());
        var second = CorePhonePlanning.requestGoalPlan(activity, reopened);
        assertTrue(CorePhonePlanning.saveGoalSession(activity, second));
        reopened = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals(second.goalPlan(), reopened.historicalGoalPlan());
        assertEquals(first.goalPlan(), reopened.previousGoalPlan());

        assertTrue(store.edit().putInt("plan_history_v1", 1).commit());
        assertEquals(draft.minimum(), CorePhonePlanning.restoreGoalSession(activity).minimum());
        assertNull(CorePhonePlanning.restoreGoalSession(activity).historicalGoalPlan());
        assertTrue(CorePhonePlanning.saveGoalSession(activity, CoreGoalSession.empty()));
        assertFalse(store.contains("draft"));
        assertFalse(store.contains("plan_history_v1"));
        verify(battery, times(2)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        verifyNoMoreInteractions(battery);
        verify(activity, never()).startActivity(any(android.content.Intent.class));
    }
}
