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
import com.desmond.gptwake.AdaptivePlanningEngine
import com.desmond.gptwake.AdaptivePlanningEngine.Status
import com.desmond.gptwake.CoreGoalSession
import com.desmond.gptwake.CoreGoalSession.Goal
import com.desmond.gptwake.CoreGoalSession.Question
import com.desmond.gptwake.CoreGoalMemory
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.DeparturePlanner.InputError
import com.desmond.gptwake.GoalDecompositionEngine
import com.desmond.gptwake.GoalPlanAnalysis
import com.desmond.gptwake.LocalExecutionEngine
import com.desmond.gptwake.R
import com.desmond.gptwake.StrategyEvaluationEngine
import com.desmond.gptwake.GoalStep.Id
import com.desmond.gptwake.ui.LocalExecutionControl.Cause
import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.delay

/** The review confirms local plan storage. Planning steps remain manual. */
@Composable
internal fun GoalSessionCard(activity: Activity) {
    var session by remember(activity) { mutableStateOf(CoreGoalSession.empty()) }
    var loaded by remember(activity) { mutableStateOf(false) }
    var resumed by remember(activity) { mutableStateOf(false) }
    var storageUnavailable by remember(activity) { mutableStateOf(false) }
    val inputRevision = remember(activity) { AtomicLong() }
    val executionControl = remember(activity) { LocalExecutionControl() }
    val focused = LocalWindowInfo.current.isWindowFocused
    val decompositionEnabled = GoalDecompositionEngine.enabled()
    val adaptive = AdaptivePlanningEngine.enabled()
    val showStrategies = StrategyEvaluationEngine.enabled()
    val review = remember(activity) { AdaptivePlanningEngine.Review() }
    var candidate by remember(activity) { mutableStateOf<AdaptivePlanningEngine.Candidate?>(null) }
    var revisionStatus by remember(activity) { mutableStateOf<Status?>(null) }
    var revisionError by remember(activity) { mutableStateOf<InputError?>(null) }

    fun cancelRevision(leavingCard: Boolean = false) {
        if (leavingCard) review.reset() else review.cancel()
        candidate = null
        revisionStatus = null
        revisionError = null
    }

    fun showRevision(outcome: AdaptivePlanningEngine.Outcome) {
        candidate = review.candidate()
        revisionStatus = outcome.status()
        revisionError = outcome.error()
        if (outcome.status() == Status.ACCEPTED) {
            executionControl.revoke(Cause.PLAN_CHANGED)
            inputRevision.incrementAndGet()
            storageUnavailable = false
            session = outcome.session()
        } else if (outcome.status() == Status.CONFLICT && CorePhonePlanning.goalSessionAvailable(activity)) {
            executionControl.revoke(Cause.PLAN_CHANGED)
            inputRevision.incrementAndGet()
            session = CorePhonePlanning.restoreGoalSession(activity)
        }
    }

    fun update(next: CoreGoalSession) {
        if (next === session || !CorePhonePlanning.goalSessionAvailable(activity)) return
        executionControl.revoke(Cause.PLAN_CHANGED)
        inputRevision.incrementAndGet()
        cancelRevision()
        if (adaptive) {
            val saved = CorePhonePlanning.saveAdaptiveDraft(activity, session, next)
            storageUnavailable = saved == Status.STORAGE_UNAVAILABLE
            if (saved == Status.ACCEPTED) {
                session = next
            } else {
                revisionStatus = saved
                if (saved == Status.CONFLICT) session = CorePhonePlanning.restoreGoalSession(activity)
            }
        } else {
            storageUnavailable = !CorePhonePlanning.saveGoalSession(activity, next)
            session = next
        }
    }

    LifecycleResumeEffect(activity) {
        resumed = true
        onPauseOrDispose {
            executionControl.revoke(Cause.ANDROID_ACCESS_LOST)
            cancelRevision(leavingCard = true)
            inputRevision.incrementAndGet()
            resumed = false
            loaded = false
            session = session.suspend()
        }
    }
    LaunchedEffect(activity, focused, resumed) {
        if (!focused || !resumed) {
            executionControl.revoke(Cause.ANDROID_ACCESS_LOST)
            cancelRevision(leavingCard = true)
            loaded = false
            session = session.suspend()
        } else if (!loaded && CorePhonePlanning.goalSessionAvailable(activity)) {
            session = CorePhonePlanning.restoreGoalSession(activity)
            loaded = true
        }
    }
    LaunchedEffect(activity, focused, resumed, session, candidate) {
        while (focused && resumed && (session.result()?.plan() != null || candidate != null)) {
            delay(1000)
            if (CorePhonePlanning.goalSessionAvailable(activity)) {
                val tick = SystemClock.elapsedRealtime()
                val now = ZonedDateTime.now()
                if (candidate != null && review.expire(tick, now)) {
                    candidate = null
                    revisionStatus = Status.STALE
                }
                val expired = session.expire(tick, now)
                if (expired !== session) {
                    executionControl.revoke(Cause.PLAN_EXPIRED)
                    inputRevision.incrementAndGet()
                    session = expired
                }
            } else {
                executionControl.revoke(Cause.ANDROID_ACCESS_LOST)
                cancelRevision(leavingCard = true)
                session = session.suspend()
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
            if (LocalExecutionEngine.enabled()) {
                LocalPreDepartureCheck(activity, session, candidate != null, inputRevision, executionControl)
            }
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
                    onClick = {
                        if (CorePhonePlanning.canPreviewRevision(session)) {
                            executionControl.revoke(Cause.PLAN_CHANGED)
                            if (LocalExecutionEngine.orchestrationEnabled()) inputRevision.incrementAndGet()
                            showRevision(CorePhonePlanning.previewGoalRevision(activity, review, session))
                        } else {
                            update(CorePhonePlanning.requestGoalPlan(activity, session))
                        }
                    },
                    enabled = question == Question.NONE && candidate == null,
                ) {
                    Text(stringResource(when {
                        CorePhonePlanning.canPreviewRevision(session) -> R.string.goal_adaptive_preview_request
                        session.refreshRequired() || session.result()?.plan() != null -> R.string.goal_session_refresh
                        else -> R.string.phone_plan_generate
                    }))
                }
                OutlinedButton(onClick = { update(CoreGoalSession.empty()) }) {
                    Text(stringResource(R.string.phone_plan_discard))
                }
            }
            if (session.refreshRequired()) Text(stringResource(R.string.goal_session_stale))
            if (decompositionEnabled) session.historicalGoalPlan()?.let { stored ->
                GoalHistoricalSnapshot(stored, R.string.goal_graph_saved_version)
                if (showStrategies) session.latestStrategy()?.let {
                    Text(stringResource(R.string.goal_strategy_saved, stringResource(strategyTitle(it.route()))))
                }
                session.previousGoalPlan()?.let {
                    GoalHistoricalSnapshot(it, R.string.goal_graph_previous)
                    if (showStrategies) session.previousStrategy()?.let { strategy ->
                        Text(stringResource(R.string.goal_strategy_saved, stringResource(strategyTitle(strategy.route()))))
                    }
                }
            }
            session.result()?.let { result ->
                val plan = result.plan()
                if (plan == null) {
                    PlanError(result.error())
                } else {
                    val selected = if (showStrategies) session.latestStrategy() else null
                    val nextStep = selected?.steps()?.firstOrNull { it != Id.REVIEW_DEADLINE }?.let(::goalStepTitle)
                        ?: session.nextStep()?.let(::planStepLabel)
                    nextStep?.let { step ->
                        Text(stringResource(R.string.goal_session_next_step, stringResource(step)),
                            style = MaterialTheme.typography.titleSmall)
                    }
                    val graph = session.goalPlan()
                    if (decompositionEnabled && graph != null) {
                        if (selected != null) {
                            Text(stringResource(R.string.goal_strategy_saved, stringResource(strategyTitle(selected.route()))))
                        }
                        GoalGraphPreview(graph, session.previousGoalPlan(), strategy = selected)
                        if (selected == null) {
                            remember(session) { GoalPlanAnalysis.forSession(session) }?.let { GoalPlanAnalysisPreview(it) }
                        }
                    } else {
                        PlanPreview(plan)
                    }
                }
            }
            revisionError?.takeUnless { it == InputError.UNAVAILABLE }
                ?.let { PlanError(it) }
            revisionStatus?.let { status -> goalRevisionMessage(status)?.let { Text(stringResource(it)) } }
            candidate?.let { reviewCandidate ->
                GoalRevisionPreview(reviewCandidate,
                    select = { route -> CorePhonePlanning.selectGoalStrategy(activity, review, reviewCandidate.id(), route) },
                    confirm = { choice -> showRevision(CorePhonePlanning.confirmGoalRevision(activity, review,
                        reviewCandidate.id(), choice, session)) },
                    cancel = { cancelRevision() })
            }
        }
    }
}
