package com.desmond.gptwake.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.ViewTreeObserver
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.desmond.gptwake.CoreConfirmedAction
import com.desmond.gptwake.CoreConfirmedAction.Outcome
import com.desmond.gptwake.CoreConfirmedAction.Proposal
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.CorePhonePlanning.Draft
import com.desmond.gptwake.DeparturePlanner
import com.desmond.gptwake.DeparturePlanner.InputError
import com.desmond.gptwake.DeparturePlanner.Step
import com.desmond.gptwake.DeparturePlanner.Warning
import com.desmond.gptwake.R
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.delay

private val snapshotFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss xxx", Locale.ROOT)

@Composable
internal fun PhonePlanningCard(activity: Activity, listening: Boolean) {
    if (CorePhonePlanning.goalSessionEnabled()) {
        GoalSessionCard(activity)
        return
    }
    var draft by remember(activity, listening) { mutableStateOf(Draft.empty()) }
    val action = remember(activity, listening) {
        if (CoreConfirmedAction.enabled()) CoreConfirmedAction(activity) else null
    }
    var proposal by remember(action) { mutableStateOf<Proposal?>(null) }
    var actionOutcome by remember(activity, listening) { mutableStateOf<Outcome?>(null) }
    fun updateDraft(next: Draft, keepSent: Boolean = false) {
        draft = next
        action?.replacePlan(next.result()?.plan())
        proposal = null
        if (!keepSent || actionOutcome != Outcome.SENT) actionOutcome = null
    }

    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (!focused) updateDraft(Draft.empty(), keepSent = true)
    }
    LaunchedEffect(proposal) {
        val pending = proposal ?: return@LaunchedEffect
        val session = action ?: return@LaunchedEffect
        var remaining = session.remainingMs(pending)
        while (remaining > 0) {
            delay(remaining)
            remaining = session.remainingMs(pending)
        }
        if (session.expire(pending)) {
            proposal = null
            actionOutcome = Outcome.EXPIRED
        }
    }
    LifecycleResumeEffect(activity, listening) {
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) updateDraft(Draft.empty(), keepSent = true)
            }
        }
        val decor = activity.window.decorView
        val observer = decor.viewTreeObserver
        val windowFocus = ViewTreeObserver.OnWindowFocusChangeListener {
            if (!it) updateDraft(Draft.empty(), keepSent = true)
        }
        if (action != null) observer.addOnWindowFocusChangeListener(windowFocus)
        ContextCompat.registerReceiver(activity, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        onPauseOrDispose {
            updateDraft(Draft.empty(), keepSent = true)
            if (action != null) {
                val activeObserver = if (observer.isAlive) observer else decor.viewTreeObserver
                activeObserver.removeOnWindowFocusChangeListener(windowFocus)
            }
            activity.unregisterReceiver(screenOff)
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.phone_plan_goal), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = draft.departure(),
                onValueChange = { if (it.length <= 32) updateDraft(draft.editDeparture(it)) },
                label = { Text(stringResource(R.string.phone_plan_departure_input)) },
                supportingText = { Text(stringResource(R.string.phone_plan_departure_format)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.minimum(),
                onValueChange = { if (it.length <= 6) updateDraft(draft.editMinimum(it)) },
                label = { Text(stringResource(R.string.phone_plan_minimum_input)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { updateDraft(draft.generate(activity)) },
                    enabled = focused && draft.departure().isNotBlank() && draft.minimum().isNotBlank()) {
                    Text(stringResource(R.string.phone_plan_generate))
                }
                OutlinedButton(onClick = { updateDraft(Draft.empty()) },
                    enabled = draft.departure().isNotEmpty() || draft.minimum().isNotEmpty()) {
                    Text(stringResource(R.string.phone_plan_discard))
                }
            }
            if (focused) draft.result()?.let { result ->
                val plan = result.plan()
                if (plan != null) {
                    PlanPreview(plan)
                    if (action != null && Warning.LOW_CHARGE in plan.warnings() &&
                        !CoreConfirmedAction.canOffer(plan)) {
                        ActionStatus(Outcome.TOO_LATE)
                    }
                    if (action?.canRequest(plan) == true) {
                        val pending = proposal
                        if (pending == null) {
                            OutlinedButton(
                                onClick = {
                                    val offer = action.propose(draft.result()?.plan())
                                    proposal = offer.proposal()
                                    actionOutcome = offer.outcome().takeUnless { it == Outcome.READY }
                                },
                            ) {
                                Text(stringResource(R.string.phone_action_offer))
                            }
                        } else {
                            Text(stringResource(R.string.phone_action_confirmation, CoreConfirmedAction.TIMER_MINUTES))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(onClick = {
                                    if (proposal === pending) {
                                        val outcome = action.confirm(pending)
                                        if (outcome == Outcome.REGENERATE) {
                                            updateDraft(Draft(draft.departure(), draft.minimum(), null))
                                        }
                                        proposal = null
                                        actionOutcome = outcome
                                    }
                                }) {
                                    Text(stringResource(R.string.phone_action_send))
                                }
                                OutlinedButton(onClick = {
                                    if (action.cancel(pending)) {
                                        proposal = null
                                        actionOutcome = Outcome.CANCELLED
                                    }
                                }) {
                                    Text(stringResource(R.string.phone_action_cancel))
                                }
                            }
                        }
                    }
                } else {
                    PlanError(result.error())
                }
            }
            if (focused) actionOutcome?.let { ActionStatus(it) }
        }
    }
}

@Composable
private fun ActionStatus(outcome: Outcome) {
    val label = when (outcome) {
        Outcome.READY -> return
        Outcome.SENT -> R.string.phone_action_sent
        Outcome.DISABLED, Outcome.INELIGIBLE -> R.string.phone_action_unavailable
        Outcome.TOO_LATE -> R.string.phone_action_too_late
        Outcome.EXPIRED -> R.string.phone_action_expired
        Outcome.STALE -> R.string.phone_action_stale
        Outcome.REGENERATE -> R.string.phone_action_regenerate
        Outcome.CANCELLED -> R.string.phone_action_cancelled
        Outcome.UI_UNAVAILABLE -> R.string.phone_action_ui_unavailable
        Outcome.LISTENING_REQUIRED -> R.string.phone_action_listening_required
        Outcome.COMMUNICATION -> R.string.phone_action_communication
        Outcome.COMMUNICATION_UNAVAILABLE -> R.string.phone_action_communication_unavailable
        Outcome.TIMER_DISABLED -> R.string.phone_action_timer_disabled
        Outcome.PERMISSION -> R.string.phone_action_permission
        Outcome.CLOCK_UNAVAILABLE -> R.string.phone_action_clock_unavailable
        Outcome.DUPLICATE -> R.string.phone_action_duplicate
        Outcome.FAILED -> R.string.phone_action_failed
    }
    Text(if (outcome == Outcome.TOO_LATE) {
        stringResource(label, CoreConfirmedAction.MINIMUM_REMAINING_MINUTES)
    } else stringResource(label))
}

@Composable
internal fun PlanError(error: InputError?) {
    val label = when (error) {
        InputError.DEADLINE -> R.string.phone_plan_bad_deadline
        InputError.NON_UNIQUE_DEADLINE -> R.string.phone_plan_non_unique_deadline
        InputError.MINIMUM -> R.string.phone_plan_bad_minimum
        InputError.UNAVAILABLE, null -> R.string.phone_plan_unavailable
    }
    Text(stringResource(label), color = MaterialTheme.colorScheme.error)
}

internal fun planStepLabel(step: Step): Int = when (step) {
    Step.REVIEW_DEADLINE -> R.string.phone_plan_step_deadline
    Step.REVISE_DEADLINE -> R.string.phone_plan_step_revise
    Step.CHECK_CHARGE -> R.string.phone_plan_step_check
    Step.CHARGE -> R.string.phone_plan_step_charge
    Step.CHARGE_IF_BELOW -> R.string.phone_plan_step_charge_if
    Step.RECHECK_CHARGE -> R.string.phone_plan_step_recheck
    Step.CONFIRM_MANUALLY -> R.string.phone_plan_step_confirm
}

@Composable
internal fun PlanPreview(plan: DeparturePlanner.Plan) {
    PlanFacts(plan)
    for ((index, step) in plan.steps().withIndex()) {
        if (step == null) continue
        Text(stringResource(R.string.phone_plan_step_number, index + 1, stringResource(planStepLabel(step))))
    }
}

@Composable
internal fun PlanFacts(plan: DeparturePlanner.Plan) {
    Text(stringResource(R.string.phone_plan_proposal), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.phone_plan_snapshot, snapshotFormat.format(plan.capturedAt())))
    Text(stringResource(R.string.phone_plan_departure_value, snapshotFormat.format(plan.departure())))
    val charge = plan.observedCharge()
    Text(if (charge.isPresent) stringResource(R.string.phone_plan_charge, charge.asInt, plan.minimum())
        else stringResource(R.string.phone_plan_charge_unavailable, plan.minimum()))
    for (warning in plan.warnings()) {
        val message = when (warning) {
            Warning.EXPIRED -> stringResource(R.string.phone_plan_expired)
            Warning.SHORT_REVIEW_WINDOW -> stringResource(R.string.phone_plan_short_window, DeparturePlanner.REVIEW_MINUTES)
            Warning.UNKNOWN_CHARGE -> stringResource(R.string.phone_plan_unknown)
            Warning.LOW_CHARGE -> stringResource(R.string.phone_plan_low)
            null -> continue
        }
        Text(message, color = MaterialTheme.colorScheme.error)
    }
}
