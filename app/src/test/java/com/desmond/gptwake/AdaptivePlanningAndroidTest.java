package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.PowerManager;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static com.desmond.gptwake.AdaptivePlanningEngine.Status.*;
import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class AdaptivePlanningAndroidTest {
    private final ComponentActivity activity = mock(ComponentActivity.class);
    private final KeyguardManager keyguard = mock(KeyguardManager.class);
    private final BatteryManager battery = mock(BatteryManager.class);
    private final AdaptivePlanningEngine.Review review = new AdaptivePlanningEngine.Review();
    private SharedPreferences prefs;

    @Before public void setup() {
        var power = mock(PowerManager.class);
        var lifecycle = LifecycleRegistry.createUnsafe(activity);
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.getLifecycle()).thenReturn(lifecycle);
        when(activity.hasWindowFocus()).thenReturn(true);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(activity.getSystemService(PowerManager.class)).thenReturn(power);
        when(activity.getSystemService(BatteryManager.class)).thenReturn(battery);
        when(power.isInteractive()).thenReturn(true);
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("core_goal_session", Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(prefs);
    }

    @Test public void realFlagKeepsLegacyEntryWhenAdaptivePlanningIsOff() {
        assertEquals(BuildConfig.CORE_ADAPTIVE_PLANNING, AdaptivePlanningEngine.enabled());
        if (AdaptivePlanningEngine.enabled()) {
            assertEquals(UNAVAILABLE, CorePhonePlanning.previewGoalRevision(activity, review, draft()).status());
        } else {
            var draft = draft();
            assertEquals(UNAVAILABLE, CorePhonePlanning.previewGoalRevision(activity, review, draft).status());
            assertEquals(INVALID_CANDIDATE, CorePhonePlanning.confirmGoalRevision(activity, review, null, draft).status());
            assertTrue(prefs.getAll().isEmpty());
        }
        verifyNoInteractions(battery);
    }

    @Test public void onlyConfirmationWritesAndRestartRestoresThePairAsHistory() {
        assumeTrue(AdaptivePlanningEngine.enabled());
        var base = storedBase();
        var original = prefs.getAll();
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, review, base).status());
        assertEquals(original, prefs.getAll());
        review.cancel();
        assertEquals(original, prefs.getAll());
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, review, base).status());
        var proposal = review.candidate();
        var result = CorePhonePlanning.confirmGoalRevision(activity, review, proposal.id(), base);
        assertEquals(ACCEPTED, result.status());
        assertEquals(2, result.session().goalPlan().version());
        var restored = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals(proposal.analysis().plan(), restored.historicalGoalPlan());
        assertEquals(base.goalPlan(), restored.previousGoalPlan());
        assertNull(restored.goalPlan());
        assertTrue(restored.refreshRequired());
        assertEquals(INVALID_CANDIDATE, CorePhonePlanning.confirmGoalRevision(activity,
                new AdaptivePlanningEngine.Review(), proposal.id(), restored).status());
        verify(battery, times(4)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    }

    @Test public void lockAndExternalDraftWriteRefuseConfirmationWithoutClearingHistory() {
        assumeTrue(AdaptivePlanningEngine.enabled());
        var base = storedBase();
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, review, base).status());
        when(keyguard.isDeviceLocked()).thenReturn(true);
        assertEquals(UNAVAILABLE, CorePhonePlanning.confirmGoalRevision(activity, review, review.candidate().id(), base).status());
        when(keyguard.isDeviceLocked()).thenReturn(false);
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, review, base).status());
        var edited = base.editMinimum("55");
        assertEquals(ACCEPTED, CorePhonePlanning.saveAdaptiveDraft(activity, base, edited));
        assertEquals(CONFLICT, CorePhonePlanning.confirmGoalRevision(activity, review, review.candidate().id(), base).status());
        var restored = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals("55", restored.minimum());
        assertEquals(base.goalPlan(), restored.historicalGoalPlan());
        verify(battery, times(3)).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
    }

    @Test public void failedCommitRollsBackTheOriginalPreferencePair() {
        var expected = CoreGoalSession.empty();
        var store = mock(SharedPreferences.class);
        var failed = mock(SharedPreferences.Editor.class, RETURNS_SELF);
        var rollback = mock(SharedPreferences.Editor.class, RETURNS_SELF);
        when(store.edit()).thenReturn(failed, rollback);
        when(failed.commit()).thenReturn(false);
        when(rollback.commit()).thenReturn(true);
        assertEquals(STORAGE_UNAVAILABLE, CorePhonePlanning.replaceAdaptiveState(store, expected, draft(), () -> true));
        verify(failed).putString("draft", draft().save());
        verify(rollback).putString("draft", null);
        verify(rollback).putString("plan_history_v1", null);
        verify(rollback).commit();
    }

    private CoreGoalSession storedBase() {
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(75, 40);
        var base = CorePhonePlanning.requestGoalPlan(activity, draft());
        assertNotNull(base.goalPlan());
        assertEquals(ACCEPTED, CorePhonePlanning.saveAdaptiveDraft(activity, CoreGoalSession.empty(), base));
        return base;
    }

    private static CoreGoalSession draft() {
        String tomorrow = LocalDate.now().plusDays(1)
                .format(DateTimeFormatter.ofPattern("uuuu-MM-dd", Locale.ROOT)) + " 16:00";
        return CoreGoalSession.start(PREPARE_PHONE).editDeparture(tomorrow).editMinimum("60");
    }
}
