package com.desmond.gptwake

import android.app.KeyguardManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.os.UserManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import com.desmond.gptwake.GoalExperience.Rating
import com.desmond.gptwake.LocalExecutionEngine.Source.DEVICE_CLOCK
import com.desmond.gptwake.LocalExecutionEngine.Status.CANCELLED
import com.desmond.gptwake.OutcomeEvaluation.Criteria
import com.desmond.gptwake.OutcomeEvaluation.Evaluation
import com.desmond.gptwake.OutcomeEvaluation.Measurement
import com.desmond.gptwake.ui.OutcomeExperienceCard
import com.desmond.gptwake.ui.previousExperience
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class ContextualExperienceCardTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val directory = TemporaryFolder()

    @Test
    fun selectsExpectedRecordAndReloadsAfterEditDeleteAndPlanChange() {
        val battery = mock(BatteryManager::class.java)
        val activity = foregroundActivity(battery)

        val now = System.currentTimeMillis()
        val day = 86_400_000L
        val b = ExperienceCaseSelectorTest.experience(ExperienceCaseSelectorTest.B, 1, now - 2 * day,
            60, 690, 74, Rating.NOT_READY)
        val a = ExperienceCaseSelectorTest.experience(ExperienceCaseSelectorTest.A, 2, now - day,
            85, 2580, 90, Rating.READY)
        val file = directory.root.toPath().resolve(CoreGoalMemory.FILE_NAME)
        val commit = LocalExecutionJournal.FileCommit()
        fun memory(clock: Clock) = CoreGoalMemory(file, clock, AtomicLong(), { true }, true, commit)
        assertEquals(GoalExperience.Result.SAVED,
            memory(Clock.fixed(Instant.ofEpochMilli(b.savedAtMs()), ZoneOffset.UTC))
                .saveExperience(0, b.evaluation(), Rating.NOT_READY) { true })
        assertEquals(GoalExperience.Result.SAVED,
            memory(Clock.fixed(Instant.ofEpochMilli(a.savedAtMs()), ZoneOffset.UTC))
                .saveExperience(1, a.evaluation(), Rating.READY) { true })

        val contextual = BuildConfig.CORE_CONTEXTUAL_EXPERIENCE
        val at = ZonedDateTime.now()
        val session = ExperienceCaseSelectorTest.approvedAt(at, SystemClock.elapsedRealtime(), 720, 60, 75)
        val current = mutableStateOf(session)
        val reference = previousExperience(listOf(b, a), session, null, contextual, session.goalPlan(), now)
        val expected = if (contextual) b else a
        assertEquals(expected.evaluation().criteria().sessionId(), reference.entry?.evaluation()?.criteria()?.sessionId())
        if (contextual) assertEquals(30L, reference.match?.timeDifferenceSeconds())
        else assertNull(reference.match)

        compose.setContent {
            key(current.value) {
                MaterialTheme {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        OutcomeExperienceCard(activity, current.value, null, { null }, { true })
                    }
                }
            }
        }
        click(R.string.outcome_experience_open)
        awaitText(string(R.string.local_execution_history_passed))
        compose.onNodeWithText(string(R.string.local_execution_passed)).assertDoesNotExist()
        if (contextual) {
            awaitText(string(R.string.contextual_experience_difference, 30, 1))
            awaitText(string(R.string.contextual_experience_only_match))
            awaitText(string(R.string.outcome_experience_compare_window, 690, 720))
            awaitText(string(R.string.contextual_experience_unknown_reason))
            awaitText(string(R.string.outcome_experience_rating_not_ready), substring = true)
        } else {
            awaitText(string(R.string.outcome_experience_compare_window, 2580, 720))
            compose.onNodeWithText(string(R.string.contextual_experience_difference, 30, 1)).assertDoesNotExist()
        }
        click(R.string.outcome_experience_edit)
        click(R.string.outcome_experience_rating_unsure)
        awaitText(string(R.string.outcome_experience_saved))
        awaitText(string(R.string.outcome_experience_rating_unsure), substring = true)
        compose.onNodeWithText(string(R.string.contextual_experience_unknown_reason)).assertDoesNotExist()
        val corrected = memory(Clock.systemUTC()).readExperiences().entries()
            .single { it.evaluation().criteria().sessionId() == expected.evaluation().criteria().sessionId() }
        assertEquals(Rating.UNSURE, corrected.rating())
        assertEquals(expected.evaluation(), corrected.evaluation())
        if (contextual) awaitText(string(R.string.contextual_experience_difference, 30, 1))

        click(R.string.outcome_experience_delete)
        click(R.string.outcome_experience_delete_confirm)
        awaitText(string(R.string.outcome_experience_deleted))
        if (contextual) {
            awaitText(string(R.string.contextual_experience_no_match))
            compose.onNodeWithText(string(R.string.outcome_experience_compare_window, 2580, 720)).assertDoesNotExist()
            click(R.string.contextual_experience_manage)
            awaitText(string(R.string.outcome_experience_rating_ready), substring = true)
        } else {
            awaitText(string(R.string.outcome_experience_compare_window, 690, 720))
        }
        val reopened = memory(Clock.systemUTC()).readExperiences()
        assertEquals(1, reopened.entries().size)
        assertEquals(if (contextual) a else b, reopened.entries().single())
        compose.runOnIdle {
            assertEquals(session, current.value)
            current.value = session.editMinimum("65")
        }
        click(R.string.outcome_experience_open)
        if (contextual) awaitText(string(R.string.contextual_experience_context_unavailable))
        else awaitText(string(R.string.outcome_experience_compare_unknown))
        compose.onNodeWithText(string(R.string.outcome_experience_rating_unsure), substring = true).assertDoesNotExist()
        verifyNoInteractions(battery)
        assertNotNull(session.goalPlan())
        assertEquals(60, session.goalPlan().sourceSnapshot().minimum())
    }

    @Test
    fun partialFindingsRemainVisibleWhenPlanExpiresOrIsReplacedButSaveIsUnavailable() {
        val activity = foregroundActivity(mock(BatteryManager::class.java))
        val now = ZonedDateTime.now()
        val current = ExperienceCaseSelectorTest.approvedAt(now.minusSeconds(2),
            SystemClock.elapsedRealtime(), 720, 60, 75)
        val expired = ExperienceCaseSelectorTest.approvedAt(now.minusMinutes(2),
            SystemClock.elapsedRealtime(), 720, 60, 75)
        val replacement = ExperienceCaseSelectorTest.approvedAt(now.minusSeconds(2),
            SystemClock.elapsedRealtime(), 720, 60, 75)
        fun terminal(session: CoreGoalSession): Evaluation {
            val criteria = Criteria.from(session, UUID.randomUUID())
            return Evaluation(criteria, CANCELLED, criteria.capturedAtMs() + 1_000,
                Measurement(DEVICE_CLOCK, criteria.capturedAtMs() + 500, 719), null, false, false)
        }
        val live = terminal(current)
        val displayed = mutableStateOf(current to live)
        compose.setContent {
            MaterialTheme {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutcomeExperienceCard(activity, displayed.value.first, displayed.value.second,
                        { error("Reading the card must not request save evidence") }, { true })
                }
            }
        }
        click(R.string.outcome_experience_open)
        awaitText(string(R.string.outcome_experience_save))

        for (observation in listOf(expired to terminal(expired), replacement to live)) {
            compose.runOnIdle { displayed.value = observation }
            compose.onNodeWithText(string(R.string.outcome_experience_save)).assertDoesNotExist()
            awaitText(string(R.string.outcome_experience_time, DeparturePlanner.REVIEW_MINUTES,
                string(R.string.outcome_experience_met)))
            awaitText(string(R.string.outcome_experience_battery, string(R.string.outcome_experience_unknown)))
        }
    }

    private fun foregroundActivity(battery: BatteryManager): ComponentActivity {
        val activity = mock(ComponentActivity::class.java)
        val keyguard = mock(KeyguardManager::class.java)
        val power = mock(PowerManager::class.java)
        val user = mock(UserManager::class.java)
        val lifecycle = LifecycleRegistry.createUnsafe(activity)
        lifecycle.currentState = Lifecycle.State.RESUMED
        `when`(activity.lifecycle).thenReturn(lifecycle)
        `when`(activity.hasWindowFocus()).thenReturn(true)
        `when`(activity.applicationContext).thenReturn(activity)
        `when`(activity.noBackupFilesDir).thenReturn(directory.root)
        `when`(activity.getSystemService(KeyguardManager::class.java)).thenReturn(keyguard)
        `when`(activity.getSystemService(PowerManager::class.java)).thenReturn(power)
        `when`(activity.getSystemService(UserManager::class.java)).thenReturn(user)
        `when`(activity.getSystemService(BatteryManager::class.java)).thenReturn(battery)
        `when`(user.isUserUnlocked).thenReturn(true)
        `when`(power.isInteractive).thenReturn(true)
        return activity
    }

    private fun click(resource: Int) = compose.onNodeWithText(string(resource)).performScrollTo().performClick()

    private fun awaitText(text: String, substring: Boolean = false) {
        compose.waitUntil(timeoutMillis = 8_000) {
            compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun string(resource: Int, vararg format: Any): String =
        RuntimeEnvironment.getApplication().getString(resource, *format)
}
