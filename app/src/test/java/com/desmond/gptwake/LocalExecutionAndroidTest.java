package com.desmond.gptwake;

import static com.desmond.gptwake.LocalExecutionEngine.Status.*;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import static org.mockito.Mockito.*;

import android.app.KeyguardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.os.PowerManager;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = {32, 34, 35, 36})
public class LocalExecutionAndroidTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();
    private final ComponentActivity activity = mock(ComponentActivity.class);
    private final BatteryManager battery = mock(BatteryManager.class);
    private final KeyguardManager keyguard = mock(KeyguardManager.class);
    private final PowerManager power = mock(PowerManager.class);
    private SharedPreferences prefs;

    @Before public void setup() {
        var lifecycle = LifecycleRegistry.createUnsafe(activity);
        lifecycle.setCurrentState(Lifecycle.State.RESUMED);
        when(activity.getLifecycle()).thenReturn(lifecycle);
        when(activity.hasWindowFocus()).thenReturn(true);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(activity.getSystemService(PowerManager.class)).thenReturn(power);
        when(activity.getSystemService(BatteryManager.class)).thenReturn(battery);
        when(power.isInteractive()).thenReturn(true);
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(75);
        prefs = RuntimeEnvironment.getApplication().getSharedPreferences("core_goal_session", Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(prefs);
    }

    @Test public void realFlagGatesStorageAndPlatformReads() throws Exception {
        boolean actual = BuildConfig.CORE_CONTROLLED_EXECUTION && StrategyEvaluationEngine.enabled()
                && CorePhonePlanning.goalSessionEnabled();
        assertEquals(actual, LocalExecutionEngine.enabled());
        var planless = CoreGoalSession.empty();
        if (actual) {
            var dir = temp.newFolder();
            when(activity.getNoBackupFilesDir()).thenReturn(dir);
            var engine = CorePhonePlanning.localExecution(activity);
            assertEquals(NO_GRANT, engine.confirm(null).status());
            assertNull(engine.propose(planless));
            assertTrue(CorePhonePlanning.localExecutionHistory(activity).isEmpty());
            assertEquals(0, dir.list().length);
        } else {
            var engine = CorePhonePlanning.localExecution(activity);
            assertEquals(DISABLED, engine.confirm(null).status());
            assertNull(engine.propose(planless));
            assertTrue(CorePhonePlanning.localExecutionHistory(activity).isEmpty());
            verify(activity, never()).getNoBackupFilesDir();
        }
        verifyNoInteractions(battery);
    }

    @Test public void realApprovedPlanRunsReadOnlyAndHistoryDoesNotRestoreGrant() throws Exception {
        assumeTrue(LocalExecutionEngine.enabled());
        when(activity.getNoBackupFilesDir()).thenReturn(temp.newFolder());
        var approved = approved();
        var planning = prefs.getAll();
        clearInvocations(battery);
        var engine = CorePhonePlanning.localExecution(activity);
        var offer = engine.propose(approved);
        assertNotNull(offer);
        verifyNoInteractions(battery);
        var id = engine.confirm(offer).sessionId();
        assertNotNull(id);
        assertEquals(RUNNING, engine.advance(id).status());
        verifyNoInteractions(battery);
        assertEquals(CHECKS_PASSED, engine.advance(id).status());
        verify(battery).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        assertEquals(planning, prefs.getAll());
        var latest = CorePhonePlanning.localExecutionHistory(activity).get(0);
        assertEquals(id, latest.sessionId());
        assertEquals(approved.goalPlan().planId(), latest.planId());
        var restored = CorePhonePlanning.restoreGoalSession(activity);
        assertNull(restored.goalPlan());
        var reopened = CorePhonePlanning.localExecution(activity);
        assertNull(reopened.propose(restored));
        assertEquals(NO_GRANT, reopened.advance(id).status());
        verifyNoMoreInteractions(battery);
    }

    @Test public void lockMissingAndroidStateAndPersistedDraftChangeBlockBeforeBattery() throws Exception {
        assumeTrue(LocalExecutionEngine.enabled());
        when(activity.getNoBackupFilesDir()).thenReturn(temp.newFolder());
        var approved = approved();
        clearInvocations(battery);
        var engine = CorePhonePlanning.localExecution(activity);
        var first = engine.confirm(engine.propose(approved)).sessionId();
        assertEquals(RUNNING, engine.advance(first).status());
        when(keyguard.isDeviceLocked()).thenReturn(true);
        assertEquals(ANDROID_UNAVAILABLE, engine.advance(first).status());
        assertTrue(CorePhonePlanning.localExecutionHistory(activity).isEmpty());
        when(keyguard.isDeviceLocked()).thenReturn(false);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(null);
        assertEquals(ANDROID_UNAVAILABLE, engine.confirm(engine.propose(approved)).status());
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        var second = engine.confirm(engine.propose(approved)).sessionId();
        assertEquals(RUNNING, engine.advance(second).status());
        var edited = approved.editMinimum("61");
        assertEquals(AdaptivePlanningEngine.Status.ACCEPTED, CorePhonePlanning.saveAdaptiveDraft(activity, approved, edited));
        assertEquals(PLAN_CHANGED, engine.advance(second).status());
        assertEquals(2, CorePhonePlanning.localExecutionHistory(activity).size());
        verifyNoInteractions(battery);
    }

    private CoreGoalSession approved() {
        var formatter = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);
        var draft = CoreGoalSession.start(CoreGoalSession.Goal.PREPARE_PHONE)
                .editDeparture(ZonedDateTime.now().plusMinutes(40).format(formatter)).editMinimum("60");
        var base = CorePhonePlanning.requestGoalPlan(activity, draft);
        assertNotNull(base.goalPlan());
        assertTrue(CorePhonePlanning.saveGoalSession(activity, base));
        var review = new AdaptivePlanningEngine.Review();
        assertEquals(AdaptivePlanningEngine.Status.PREVIEW,
                CorePhonePlanning.previewGoalRevision(activity, review, base).status());
        var id = review.candidate().id();
        var choice = CorePhonePlanning.selectGoalStrategy(activity, review, id,
                StrategyEvaluationEngine.Route.REQUIRED);
        assertNotNull(choice);
        var confirmation = CorePhonePlanning.confirmGoalRevision(activity, review, id, choice.id(), base);
        assertEquals(AdaptivePlanningEngine.Status.ACCEPTED, confirmation.status());
        return confirmation.session();
    }
}
