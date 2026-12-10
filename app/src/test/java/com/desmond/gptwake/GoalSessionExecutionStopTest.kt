package com.desmond.gptwake

import android.app.KeyguardManager
import android.os.BatteryManager
import android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY
import android.os.PowerManager
import android.os.UserManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleRegistry
import com.desmond.gptwake.LocalExecutionEngine.OperationState
import com.desmond.gptwake.LocalExecutionEngine.Status
import com.desmond.gptwake.ui.GoalSessionCard
import java.nio.file.Files
import java.time.Duration
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.mockito.Mockito.clearInvocations
import org.mockito.Mockito.mock
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class GoalSessionExecutionStopTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    @get:Rule val directory = TemporaryFolder()

    private val activity = mock(ComponentActivity::class.java)
    private val battery = mock(BatteryManager::class.java)
    private val power = mock(PowerManager::class.java)
    private val mounted = mutableIntStateOf(0)

    @Before
    fun openAndStartPlan() {
        assumeTrue(LocalExecutionEngine.orchestrationEnabled())
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("core_goal_session", 0)
        assertTrue(prefs.edit().clear().commit())
        val lifecycle = LifecycleRegistry.createUnsafe(activity)
        lifecycle.currentState = Lifecycle.State.RESUMED
        val user = mock(UserManager::class.java)
        `when`(activity.lifecycle).thenReturn(lifecycle)
        `when`(activity.hasWindowFocus()).thenReturn(true)
        `when`(activity.window).thenReturn(compose.activity.window)
        `when`(activity.applicationContext).thenReturn(activity)
        `when`(activity.noBackupFilesDir).thenReturn(directory.root)
        `when`(activity.getSharedPreferences("core_goal_session", 0)).thenReturn(prefs)
        `when`(activity.getSystemService(KeyguardManager::class.java)).thenReturn(mock(KeyguardManager::class.java))
        `when`(activity.getSystemService(PowerManager::class.java)).thenReturn(power)
        `when`(activity.getSystemService(UserManager::class.java)).thenReturn(user)
        `when`(activity.getSystemService(BatteryManager::class.java)).thenReturn(battery)
        `when`(user.isUserUnlocked).thenReturn(true)
        `when`(power.isInteractive()).thenReturn(true)
        `when`(battery.getIntProperty(BATTERY_PROPERTY_CAPACITY)).thenReturn(75)
        compose.runOnIdle {
            val deadline = ZonedDateTime.now().plusMinutes(12)
                .format(DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT))
            val draft = CoreGoalSession.start(CoreGoalSession.Goal.PREPARE_PHONE)
                .editDeparture(deadline).editMinimum("60")
            assertTrue(CorePhonePlanning.saveGoalSession(activity, draft))
        }
        val window = object : WindowInfo {
            override val isWindowFocused: Boolean get() = true
        }
        compose.setContent {
            CompositionLocalProvider(LocalWindowInfo provides window) {
                key(mounted.intValue) {
                    MaterialTheme {
                        Column(Modifier.verticalScroll(rememberScrollState())) { GoalSessionCard(activity) }
                    }
                }
            }
        }
        click(R.string.phone_plan_generate)
        click(R.string.goal_adaptive_preview_request)
        click(R.string.goal_strategy_required)
        click(R.string.goal_strategy_confirm)
        click(R.string.local_execution_open)
        click(R.string.local_execution_step_time)
    }

    @Test
    fun parentTimerExpiresAfterConfirmedTimeWithoutReadingBattery() {
        val before = journal().single()
        assertEquals(OperationState.READY, before.operations()[1].state())
        clearInvocations(battery)
        expireThroughParent()
        val stopped = assertStopped(before, Status.STALE, R.string.local_execution_stale)
        assertNull(stopped.battery().source())
        finishAndReopen(stopped, R.string.local_execution_step_battery)
        verifyNoInteractions(battery)
    }

    @Test
    fun parentTimerExpiresAfterBothMeasurementsWithoutRereadingBattery() {
        click(R.string.local_execution_step_battery)
        val before = journal().single()
        assertEquals(OperationState.READY, before.operations()[2].state())
        assertEquals(75L, before.battery().value())
        clearInvocations(battery)
        expireThroughParent()
        val stopped = assertStopped(before, Status.STALE, R.string.local_execution_stale)
        finishAndReopen(stopped, R.string.local_execution_step_evidence)
        verifyNoInteractions(battery)
    }

    @Test
    fun explicitCancelStopsOnceAsUserCancelled() {
        val before = journal().single()
        clearInvocations(battery)
        click(R.string.local_execution_cancel)
        val stopped = assertStopped(before, Status.CANCELLED, R.string.local_execution_cancelled)
        finishAndReopen(stopped, R.string.local_execution_step_battery)
        verifyNoInteractions(battery)
    }

    @Test
    fun changingTheDraftStopsTheCurrentRunBeforeReplacingThePlan() {
        val before = journal().single()
        clearInvocations(battery)
        compose.onAllNodes(hasSetTextAction())[1].performScrollTo().performTextReplacement("65")
        compose.waitForIdle()
        val stopped = assertStopped(before, Status.PLAN_CHANGED, R.string.local_execution_stale)
        finishAndReopen(stopped, R.string.local_execution_step_battery)
        verifyNoInteractions(battery)
    }

    @Test
    fun losingAndroidAccessStopsWithTheConfirmedPrefix() {
        val before = journal().single()
        clearInvocations(battery)
        `when`(power.isInteractive()).thenReturn(false)
        compose.mainClock.advanceTimeBy(1_100L)
        compose.waitForIdle()
        assertEquals(Status.ANDROID_UNAVAILABLE, journal().single().status())
        `when`(power.isInteractive()).thenReturn(true)
        val stopped = journal().single()
        assertEquals(before.departure(), stopped.departure())
        assertNull(stopped.battery().source())
        finishAndReopen(stopped, R.string.local_execution_step_battery)
        verifyNoInteractions(battery)
    }

    private fun expireThroughParent() {
        compose.runOnIdle { ShadowSystemClock.advanceBy(Duration.ofMillis(CoreGoalSession.MAX_AGE_MS + 1)) }
        compose.mainClock.advanceTimeBy(1_100L)
        compose.waitForIdle()
    }

    private fun journal(): List<LocalExecutionEngine.Receipt> =
        LocalExecutionJournal(directory.root.toPath().resolve("predeparture-v2.bin"), true).readHistory()

    private fun assertStopped(before: LocalExecutionEngine.Receipt, status: Status, label: Int): LocalExecutionEngine.Receipt {
        val stopped = journal().single()
        assertEquals(status, stopped.status())
        assertEquals(before.sessionId(), stopped.sessionId())
        assertEquals(before.planId(), stopped.planId())
        assertEquals(before.departure(), stopped.departure())
        if (before.battery().source() != null) assertEquals(before.battery(), stopped.battery())
        assertNull(stopped.operations()[2].observation().source())
        assertTrue(compose.onAllNodes(hasText(string(label))).fetchSemanticsNodes().isNotEmpty())
        return stopped
    }

    private fun finishAndReopen(stopped: LocalExecutionEngine.Receipt, next: Int) {
        val path = directory.root.toPath().resolve("predeparture-v2.bin")
        val bytes = Files.readAllBytes(path)
        compose.runOnIdle { mounted.intValue++ }
        compose.waitForIdle()
        compose.onNodeWithText(string(next)).assertDoesNotExist()
        compose.onNodeWithText(string(R.string.local_execution_open)).assertDoesNotExist()
        click(R.string.local_execution_history)
        assertEquals(listOf(stopped), journal())
        assertTrue(bytes.contentEquals(Files.readAllBytes(path)))
        assertFalse(journal().any { it.status() == Status.RUNNING })
    }

    private fun click(resource: Int) = actionable(resource).performScrollTo().performClick()

    private fun actionable(resource: Int) = compose.onNode(hasText(string(resource)) and hasClickAction())

    private fun string(resource: Int) = RuntimeEnvironment.getApplication().getString(resource)
}
