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
import java.util.HashMap;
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
    private final AdaptivePlanningEngine.Review review = new AdaptivePlanningEngine.Review(AdaptivePlanningEngine.selectiveEnabled(), false);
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
                new AdaptivePlanningEngine.Review(AdaptivePlanningEngine.selectiveEnabled(), false), proposal.id(), restored).status());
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

    @Test public void failedConfirmationAndFailedRecoveryRestoreThePreviousDurablePair() {
        assertReopenAfterDoubleWriteFailure(false);
    }

    @Test public void lostCommitAcknowledgmentAndFailedRecoveryRestoreACompletePair() {
        assertReopenAfterDoubleWriteFailure(true);
    }

    private void assertReopenAfterDoubleWriteFailure(boolean persistUnacknowledgedWrite) {
        assumeTrue(AdaptivePlanningEngine.enabled());
        var base = storedBase();
        var storage = new FailingGoalStorage(prefs, persistUnacknowledgedWrite);
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(storage.cache);
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, review, base).status());
        var proposal = review.candidate();
        var result = CorePhonePlanning.confirmGoalRevision(activity, review, proposal.id(), base);
        assertEquals(STORAGE_UNAVAILABLE, result.status());
        assertSame(base, result.session());
        assertNull(review.candidate());
        assertEquals(2, storage.commits);
        assertNotEquals(base.saveHistory(), storage.cache.getString("plan_history_v1", null));

        // The Android cache contains the failed write. Reopening the screen must not show it.
        var reopened = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals(base.goalPlan(), reopened.historicalGoalPlan());
        assertNull(reopened.goalPlan());
        assertEquals(2, storage.commits);

        // A fresh process would read the durable preference file without the failed cache.
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(prefs);
        var restarted = CorePhonePlanning.restoreGoalSession(activity);
        assertNull(restarted.goalPlan());
        if (persistUnacknowledgedWrite) {
            assertEquals(proposal.analysis().plan(), restarted.historicalGoalPlan());
            assertEquals(base.goalPlan(), restarted.previousGoalPlan());
        } else {
            assertEquals(base.goalPlan(), restarted.historicalGoalPlan());
            assertNull(restarted.previousGoalPlan());
        }
        assertTrue(restarted.refreshRequired());
        assertEquals(INVALID_CANDIDATE, CorePhonePlanning.confirmGoalRevision(activity,
                new AdaptivePlanningEngine.Review(AdaptivePlanningEngine.selectiveEnabled(), false), proposal.id(), restarted).status());

        // A later explicit write can repair the cache and proceed against the original pair.
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(storage.cache);
        assertEquals(ACCEPTED, CorePhonePlanning.saveAdaptiveDraft(activity, reopened, reopened.editMinimum("55")));
        assertEquals(4, storage.commits);
        var repaired = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals("55", repaired.minimum());
        assertEquals(base.goalPlan(), repaired.historicalGoalPlan());
        assertEquals(repaired.saveHistory(), prefs.getString("plan_history_v1", null));
        assertEquals(repaired.save(), prefs.getString("draft", null));
    }

    @Test public void realStrategyFlagControlsPreviewAndTwoExplicitChoicesSurviveRestore() {
        assumeTrue(AdaptivePlanningEngine.enabled());
        var base = storedBase();
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(75);
        var strategyReview = new AdaptivePlanningEngine.Review();
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, strategyReview, base).status());
        var candidate = strategyReview.candidate();
        if (!StrategyEvaluationEngine.enabled()) {
            assertNull(candidate.strategies());
            assertNull(CorePhonePlanning.selectGoalStrategy(activity, strategyReview, candidate.id(),
                    StrategyEvaluationEngine.Route.WITH_CHECK));
            return;
        }
        assertEquals(2, candidate.strategies().options().size());
        assertNull(prefs.getString("strategy_decisions_v1", null));
        assertEquals(AdaptivePlanningEngine.Status.STRATEGY_SELECTION_REQUIRED,
                CorePhonePlanning.confirmGoalRevision(activity, strategyReview, candidate.id(), base).status());
        var second = acceptStrategy(strategyReview, base, StrategyEvaluationEngine.Route.WITH_CHECK);
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, strategyReview, second).status());
        var third = acceptStrategy(strategyReview, second, StrategyEvaluationEngine.Route.REQUIRED);

        var restarted = CorePhonePlanning.restoreGoalSession(activity);
        assertNull(restarted.goalPlan());
        assertEquals(third.goalPlan(), restarted.historicalGoalPlan());
        assertEquals(second.goalPlan(), restarted.previousGoalPlan());
        assertEquals(third.latestStrategy(), restarted.latestStrategy());
        assertEquals(second.latestStrategy(), restarted.previousStrategy());
        var malformed = CoreGoalSession.restore(restarted.save(), restarted.saveHistory(), "unknown");
        assertEquals(restarted.historicalGoalPlan(), malformed.historicalGoalPlan());
        assertNull(malformed.latestStrategy());
    }

    @Test public void strategyRollbackAndReopenKeepThePreviousPlanAndChoice() {
        assumeTrue(StrategyEvaluationEngine.enabled());
        var base = storedBase();
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(75);
        var strategyReview = new AdaptivePlanningEngine.Review();
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, strategyReview, base).status());
        var accepted = acceptStrategy(strategyReview, base, StrategyEvaluationEngine.Route.WITH_CHECK);
        var storage = new FailingGoalStorage(prefs, false);
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(storage.cache);
        assertEquals(PREVIEW, CorePhonePlanning.previewGoalRevision(activity, strategyReview, accepted).status());
        var candidate = strategyReview.candidate();
        var choice = CorePhonePlanning.selectGoalStrategy(activity, strategyReview, candidate.id(),
                StrategyEvaluationEngine.Route.REQUIRED);
        var failed = CorePhonePlanning.confirmGoalRevision(activity, strategyReview, candidate.id(), choice.id(), accepted);
        assertEquals(STORAGE_UNAVAILABLE, failed.status());
        assertSame(accepted, failed.session());
        var reopened = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals(accepted.goalPlan(), reopened.historicalGoalPlan());
        assertEquals(accepted.latestStrategy(), reopened.latestStrategy());
        when(activity.getSharedPreferences("core_goal_session", Context.MODE_PRIVATE)).thenReturn(prefs);
        var restarted = CorePhonePlanning.restoreGoalSession(activity);
        assertEquals(accepted.goalPlan(), restarted.historicalGoalPlan());
        assertEquals(accepted.latestStrategy(), restarted.latestStrategy());
    }

    private CoreGoalSession acceptStrategy(AdaptivePlanningEngine.Review review, CoreGoalSession base,
                                            StrategyEvaluationEngine.Route route) {
        var candidate = review.candidate();
        var selection = CorePhonePlanning.selectGoalStrategy(activity, review, candidate.id(), route);
        assertNotNull(selection);
        var result = CorePhonePlanning.confirmGoalRevision(activity, review, candidate.id(), selection.id(), base);
        assertEquals(ACCEPTED, result.status());
        assertEquals(route, result.session().latestStrategy().route());
        return result.session();
    }

    /** Models cache and disk separately while using a real preference file for durable pairs. */
    private static final class FailingGoalStorage {
        final SharedPreferences cache = mock(SharedPreferences.class);
        private final HashMap<String, String> memory = new HashMap<>();
        int commits;

        FailingGoalStorage(SharedPreferences disk, boolean persistUnacknowledgedWrite) {
            for (String key : new String[]{"draft", "plan_history_v1", "strategy_decisions_v1"}) memory.put(key, disk.getString(key, null));
            when(cache.getString(anyString(), isNull())).thenAnswer(call -> memory.get(call.getArgument(0)));
            when(cache.edit()).thenAnswer(call -> {
                var staged = new HashMap<String, String>();
                var editor = mock(SharedPreferences.Editor.class);
                when(editor.putString(anyString(), nullable(String.class))).thenAnswer(put -> {
                    staged.put(put.getArgument(0), put.getArgument(1));
                    return editor;
                });
                when(editor.commit()).thenAnswer(commit -> {
                    commits++;
                    if (commits == 2) throw new IllegalStateException("Recovery editor unavailable");
                    memory.putAll(staged);
                    if (commits != 1 || persistUnacknowledgedWrite) {
                        var durable = disk.edit();
                        staged.forEach(durable::putString);
                        assertTrue(durable.commit());
                    }
                    return commits != 1;
                });
                return editor;
            });
        }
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
