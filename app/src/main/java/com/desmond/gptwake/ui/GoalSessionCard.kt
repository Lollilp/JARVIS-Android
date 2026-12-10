package com.desmond.gptwake.ui

import android.app.Activity
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.desmond.gptwake.CoreGoalSession
import com.desmond.gptwake.CoreGoalSession.Goal
import com.desmond.gptwake.CoreGoalSession.Question
import com.desmond.gptwake.CoreGoalMemory
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.GoalDecompositionEngine
import com.desmond.gptwake.GoalPlanAnalysis
import com.desmond.gptwake.R
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay

/** Local planning only. This card never creates a confirmation or an executor. */
@Composable
internal fun GoalSessionCard(activity: Activity) {
    var session by remember(activity) { mutableStateOf(CoreGoalSession.empty()) }
    var loaded by remember(activity) { mutableStateOf(false) }
    var resumed by remember(activity) { mutableStateOf(false) }
    var storageUnavailable by remember(activity) { mutableStateOf(false) }
    val inputRevision = remember(activity) { AtomicLong() }
    val focused = LocalWindowInfo.current.isWindowFocused
    val decompositionEnabled = GoalDecompositionEngine.enabled()

    fun update(next: CoreGoalSession) {
        if (next === session || !CorePhonePlanning.goalSessionAvailable(activity)) return
        inputRevision.incrementAndGet()
        storageUnavailable = !CorePhonePlanning.saveGoalSession(activity, next)
        session = next
    }

    LifecycleResumeEffect(activity) {
        resumed = true
        onPauseOrDispose {
            inputRevision.incrementAndGet()
            resumed = false
            loaded = false
            session = session.suspend()
        }
    }
    LaunchedEffect(activity, focused, resumed) {
        if (!focused || !resumed) {
            loaded = false
            session = session.suspend()
        } else if (!loaded && CorePhonePlanning.goalSessionAvailable(activity)) {
            session = CorePhonePlanning.restoreGoalSession(activity)
            loaded = true
        }
    }
    LaunchedEffect(activity, focused, resumed, session) {
        while (focused && resumed && session.result()?.plan() != null) {
            delay(1000)
            session = if (CorePhonePlanning.goalSessionAvailable(activity)) {
                session.expire(SystemClock.elapsedRealtime(), ZonedDateTime.now())
            } else {
                session.suspend()
            }
        }
    }

    if (!loaded || !resumed) return
    val question = session.question()
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.phone_plan_goal), style = MaterialTheme.typography.titleMedium)
            if (storageUnavailable) {
                Text(stringResource(R.string.goal_session_storage_unavailable), color = MaterialTheme.colorScheme.error)
            }
            if (!focused) return@Column
            if (question == Question.GOAL) {
                Button(onClick = { update(CoreGoalSession.start(Goal.PREPARE_PHONE)) }) {
                    Text(stringResource(R.string.goal_session_begin))
                }
                return@Column
            }
            if (question == Question.DEPARTURE) {
                Text(stringResource(R.string.goal_session_ask_departure))
                if (decompositionEnabled && Question.MINIMUM in GoalDecompositionEngine.missingParameters(session)) {
                    Text(stringResource(R.string.goal_graph_minimum_also_required))
                }
            }
            OutlinedTextField(
                value = session.departure(),
                onValueChange = { update(session.editDeparture(it)) },
                label = { Text(stringResource(R.string.phone_plan_departure_input)) },
                supportingText = { Text(stringResource(R.string.phone_plan_departure_format)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            if (question != Question.DEPARTURE) {
                if (question == Question.MINIMUM) Text(stringResource(R.string.goal_session_ask_minimum))
                OutlinedTextField(
                    value = session.minimum(),
                    onValueChange = { update(session.editMinimum(it)) },
                    label = { Text(stringResource(R.string.phone_plan_minimum_input)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                if (CoreGoalMemory.enabled()) {
                    GoalBatteryPreference(activity, session.minimum(), inputRevision) { minimum ->
                        if (session.question() == Question.MINIMUM) {
                            update(session.editMinimum(minimum.toString()))
                        }
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { update(CorePhonePlanning.requestGoalPlan(activity, session)) },
                    enabled = question == Question.NONE,
                ) {
                    Text(stringResource(if (session.refreshRequired() || session.result()?.plan() != null) {
                        R.string.goal_session_refresh
                    } else {
                        R.string.phone_plan_generate
                    }))
                }
                OutlinedButton(onClick = { update(CoreGoalSession.empty()) }) {
                    Text(stringResource(R.string.phone_plan_discard))
                }
            }
            if (session.refreshRequired()) Text(stringResource(R.string.goal_session_stale))
            if (decompositionEnabled) session.historicalGoalPlan()?.let { stored ->
                GoalHistoricalSnapshot(stored, R.string.goal_graph_saved_version)
                session.previousGoalPlan()?.let { GoalHistoricalSnapshot(it, R.string.goal_graph_previous) }
            }
            session.result()?.let { result ->
                val plan = result.plan()
                if (plan == null) {
                    PlanError(result.error())
                } else {
                    session.nextStep()?.let { step ->
                        Text(
                            stringResource(R.string.goal_session_next_step, stringResource(planStepLabel(step))),
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    val graph = session.goalPlan()
                    if (decompositionEnabled && graph != null) {
                        GoalGraphPreview(graph, session.previousGoalPlan())
                        remember(session) { GoalPlanAnalysis.forSession(session) }?.let { GoalPlanAnalysisPreview(it) }
                    } else {
                        PlanPreview(plan)
                    }
                }
            }
        }
    }
}
