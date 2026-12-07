package com.desmond.gptwake.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
import com.desmond.gptwake.CorePhonePlanning.Draft
import com.desmond.gptwake.DeparturePlanner
import com.desmond.gptwake.DeparturePlanner.InputError
import com.desmond.gptwake.DeparturePlanner.Step
import com.desmond.gptwake.DeparturePlanner.Warning
import com.desmond.gptwake.R
import java.time.format.DateTimeFormatter
import java.util.Locale

private val snapshotFormat = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm:ss xxx", Locale.ROOT)

@Composable
internal fun PhonePlanningCard(activity: Activity, listening: Boolean) {
    var draft by remember(activity, listening) { mutableStateOf(Draft.empty()) }
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(focused) {
        if (!focused) draft = Draft.empty()
    }
    LifecycleResumeEffect(activity, listening) {
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) draft = Draft.empty()
            }
        }
        ContextCompat.registerReceiver(activity, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        onPauseOrDispose {
            draft = Draft.empty()
            activity.unregisterReceiver(screenOff)
        }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.phone_plan_goal), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(
                value = draft.departure(),
                onValueChange = { if (it.length <= 32) draft = draft.editDeparture(it) },
                label = { Text(stringResource(R.string.phone_plan_departure_input)) },
                supportingText = { Text(stringResource(R.string.phone_plan_departure_format)) },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            OutlinedTextField(
                value = draft.minimum(),
                onValueChange = { if (it.length <= 6) draft = draft.editMinimum(it) },
                label = { Text(stringResource(R.string.phone_plan_minimum_input)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { draft = draft.generate(activity) },
                    enabled = focused && draft.departure().isNotBlank() && draft.minimum().isNotBlank()) {
                    Text(stringResource(R.string.phone_plan_generate))
                }
                OutlinedButton(onClick = { draft = Draft.empty() },
                    enabled = draft.departure().isNotEmpty() || draft.minimum().isNotEmpty()) {
                    Text(stringResource(R.string.phone_plan_discard))
                }
            }
            if (focused) draft.result()?.let { result ->
                val plan = result.plan()
                if (plan != null) {
                    PlanPreview(plan)
                } else {
                    val error = when (result.error()) {
                        InputError.DEADLINE -> R.string.phone_plan_bad_deadline
                        InputError.NON_UNIQUE_DEADLINE -> R.string.phone_plan_non_unique_deadline
                        InputError.MINIMUM -> R.string.phone_plan_bad_minimum
                        InputError.UNAVAILABLE, null -> R.string.phone_plan_unavailable
                    }
                    Text(stringResource(error), color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun PlanPreview(plan: DeparturePlanner.Plan) {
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
    for ((index, step) in plan.steps().withIndex()) {
        val label = when (step) {
            Step.REVIEW_DEADLINE -> R.string.phone_plan_step_deadline
            Step.REVISE_DEADLINE -> R.string.phone_plan_step_revise
            Step.CHECK_CHARGE -> R.string.phone_plan_step_check
            Step.CHARGE -> R.string.phone_plan_step_charge
            Step.CHARGE_IF_BELOW -> R.string.phone_plan_step_charge_if
            Step.RECHECK_CHARGE -> R.string.phone_plan_step_recheck
            Step.CONFIRM_MANUALLY -> R.string.phone_plan_step_confirm
            null -> continue
        }
        Text(stringResource(R.string.phone_plan_step_number, index + 1, stringResource(label)))
    }
}
