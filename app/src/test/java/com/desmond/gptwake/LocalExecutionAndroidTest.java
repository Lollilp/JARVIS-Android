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
import android.os.UserManager;
import androidx.activity.ComponentActivity;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleRegistry;
import java.nio.file.Files;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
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
        assertEquals(actual && BuildConfig.CORE_EXECUTION_ORCHESTRATION, LocalExecutionEngine.orchestrationEnabled());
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
        var id = completeTime(engine, offer);
        verifyNoInteractions(battery);
        if (LocalExecutionEngine.orchestrationEnabled()) {
            assertEquals(NO_GRANT, engine.advance(id).status());
            assertEquals(AWAITING_APPROVAL, advanceApproved(engine, id));
            assertEquals(RUNNING, CorePhonePlanning.localExecutionHistory(activity).get(0).status());
            assertEquals(CHECKS_PASSED, advanceApproved(engine, id));
        } else {
            assertEquals(CHECKS_PASSED, advanceApproved(engine, id));
        }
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
        var first = completeTime(engine, engine.propose(approved));
        when(keyguard.isDeviceLocked()).thenReturn(true);
        assertEquals(ANDROID_UNAVAILABLE, advanceApproved(engine, first));
        assertTrue(CorePhonePlanning.localExecutionHistory(activity).isEmpty());
        when(keyguard.isDeviceLocked()).thenReturn(false);
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(null);
        assertEquals(ANDROID_UNAVAILABLE, engine.confirm(engine.propose(approved)).status());
        when(activity.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        var second = completeTime(engine, engine.propose(approved));
        var edited = approved.editMinimum("61");
        assertEquals(AdaptivePlanningEngine.Status.ACCEPTED, CorePhonePlanning.saveAdaptiveDraft(activity, approved, edited));
        assertEquals(PLAN_CHANGED, advanceApproved(engine, second));
        assertEquals(2, CorePhonePlanning.localExecutionHistory(activity).size());
        verifyNoInteractions(battery);
    }

    @Test public void orchestrationModeSelectsItsJournalAndHonorsForegroundPlanGeneration() throws Exception {
        assumeTrue(LocalExecutionEngine.enabled());
        var dir = temp.newFolder();
        when(activity.getNoBackupFilesDir()).thenReturn(dir);
        var approved = approved();
        var revision = new AtomicLong();
        var engine = CorePhonePlanning.localExecution(activity, revision::get);
        clearInvocations(battery);
        var id = completeTime(engine, engine.propose(approved));
        boolean orchestrated = LocalExecutionEngine.orchestrationEnabled();
        assertEquals(orchestrated, new java.io.File(dir, "predeparture-v2.bin").isFile());
        assertEquals(!orchestrated, new java.io.File(dir, "predeparture-v1.bin").isFile());
        revision.incrementAndGet();
        if (orchestrated) {
            assertEquals(PLAN_CHANGED, advanceApproved(engine, id));
            assertEquals(PLAN_CHANGED, CorePhonePlanning.localExecutionHistory(activity).get(0).status());
        } else {
            assertEquals(CANCELLED, engine.cancel().status());
        }
        verifyNoInteractions(battery);
    }

    @Test public void recoveryFlagPreservesOrchestrationAndIsolatesHistoryErrors() throws Exception {
        assumeTrue(LocalExecutionEngine.orchestrationEnabled());
        var dir = temp.newFolder();
        when(activity.getNoBackupFilesDir()).thenReturn(dir);
        var approved = approved();
        clearInvocations(battery);
        var engine = CorePhonePlanning.localExecution(activity);
        var id = completeTime(engine, engine.propose(approved));
        assertEquals(BuildConfig.CORE_EXECUTION_RECOVERY, LocalExecutionEngine.recoveryEnabled());
        var legacy = dir.toPath().resolve("predeparture-v1.bin");
        byte[] invalid = {4, 0, 5};
        Files.write(legacy, invalid);
        var history = CorePhonePlanning.localRecoveryHistory(activity);
        if (LocalExecutionEngine.recoveryEnabled()) {
            assertTrue(history.legacyUnavailable());
            assertFalse(history.activeUnavailable());
            assertEquals(id, history.entries().get(0).sessionId());
            Files.write(dir.toPath().resolve("predeparture-v2.bin"), invalid);
            assertTrue(CorePhonePlanning.localRecoveryHistory(activity).activeUnavailable());
            var approval = engine.nextApproval(id);
            assertEquals(JOURNAL_UNAVAILABLE, engine.historyUnavailable().status());
            assertEquals(NO_GRANT, engine.confirmStep(approval).status());
            assertFalse(engine.verifyRecoveryJournal());
        } else {
            assertTrue(history.entries().isEmpty());
            assertFalse(history.legacyUnavailable());
            assertNull(engine.cancel().failure());
        }
        assertArrayEquals(invalid, Files.readAllBytes(legacy));
        verifyNoInteractions(battery);
    }

    @Test public void experienceBindsToConfirmedExecutionAndSurvivesPlanHistoryRotation() throws Exception {
        assumeTrue(LocalExecutionEngine.orchestrationEnabled());
        var dir = temp.newFolder();
        when(activity.getNoBackupFilesDir()).thenReturn(dir);
        var unlocked = mock(UserManager.class);
        when(unlocked.isUserUnlocked()).thenReturn(true);
        when(activity.getApplicationContext()).thenReturn(activity);
        when(activity.getSystemService(UserManager.class)).thenReturn(unlocked);
        var approved = approved();
        var engine = CorePhonePlanning.localExecution(activity);
        var id = completeTime(engine, engine.propose(approved));
        assertEquals(BuildConfig.CORE_OUTCOME_EXPERIENCE, CoreGoalMemory.experienceEnabled());
        var criteria = engine.outcomeCriteria(id);
        if (!BuildConfig.CORE_OUTCOME_EXPERIENCE) {
            assertNull(criteria);
            assertNull(CorePhonePlanning.experienceEvidence(activity, approved, null));
            assertNull(CoreGoalMemory.open(activity, () -> true).readExperiences());
            assertFalse(new java.io.File(dir, GoalExperienceStore.FILE_NAME).exists());
            assertEquals(CANCELLED, engine.cancel().status());
            return;
        }
        assertEquals(id, criteria.sessionId());
        assertEquals(approved.goalPlan().planId(), criteria.planId());
        assertEquals(approved.goalPlan().version(), criteria.version());
        assertEquals(60, criteria.minimum());
        assertNull(CorePhonePlanning.experienceEvidence(activity, approved, criteria));
        assertEquals(AWAITING_APPROVAL, advanceApproved(engine, id));
        assertEquals(CHECKS_PASSED, advanceApproved(engine, id));
        var result = CorePhonePlanning.experienceEvidence(activity, approved, criteria);
        assertNotNull(result);
        assertEquals(75, result.battery().value());
        var memory = CoreGoalMemory.open(activity, () -> true);
        assertNotNull(memory);
        assertEquals(GoalExperience.Result.SAVED,
                memory.saveExperience(0, result, GoalExperience.Rating.READY, () -> true));
        var journal = dir.toPath().resolve("predeparture-v2.bin");
        byte[] journalBefore = Files.readAllBytes(journal);
        assertEquals(CoreGoalMemory.Change.SAVED, memory.change(memory.read(), 88, () -> true));
        var next = CorePhonePlanning.requestGoalPlan(activity, approved.editMinimum("70"));
        next = CorePhonePlanning.requestGoalPlan(activity, next);
        assertTrue(CorePhonePlanning.saveGoalSession(activity, next));
        var restored = CorePhonePlanning.restoreGoalSession(activity);
        assertTrue(restored.previousGoalPlan().version() > criteria.version());
        assertNull(CorePhonePlanning.experienceEvidence(activity, next, criteria));
        var freshEngine = CorePhonePlanning.localExecution(activity);
        assertNull(freshEngine.outcomeCriteria(id));
        assertNull(freshEngine.nextApproval(id));
        var preferences = prefs.getAll();
        clearInvocations(battery);
        var past = CoreGoalMemory.open(activity, () -> true).readExperiences().entries().get(0);
        assertEquals(result, past.evaluation());
        assertEquals(60, past.evaluation().criteria().minimum());
        assertEquals(preferences, prefs.getAll());
        assertArrayEquals(journalBefore, Files.readAllBytes(journal));
        assertEquals(88, memory.read().minimum());
        verifyNoInteractions(battery);
    }

    private static UUID completeTime(LocalExecutionEngine engine, LocalExecutionEngine.Offer offer) {
        var first = engine.confirm(offer);
        assertNotNull(first.sessionId());
        if (LocalExecutionEngine.orchestrationEnabled()) {
            assertEquals(AWAITING_APPROVAL, first.status());
        } else {
            assertEquals(RUNNING, first.status());
            assertEquals(RUNNING, engine.advance(first.sessionId()).status());
        }
        return first.sessionId();
    }

    private static LocalExecutionEngine.Status advanceApproved(LocalExecutionEngine engine, UUID id) {
        return (LocalExecutionEngine.orchestrationEnabled()
                ? engine.confirmStep(engine.nextApproval(id)) : engine.advance(id)).status();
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
