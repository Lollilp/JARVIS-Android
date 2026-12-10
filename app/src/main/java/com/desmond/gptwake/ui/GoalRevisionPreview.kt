package com.desmond.gptwake.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.AdaptivePlanningEngine.Candidate
import com.desmond.gptwake.AdaptivePlanningEngine.Status
import com.desmond.gptwake.GoalDependencyEngine.Observation
import com.desmond.gptwake.GoalStep.Id
import com.desmond.gptwake.SelectiveReplanning.Kind
import com.desmond.gptwake.R

@Composable
internal fun GoalRevisionPreview(candidate: Candidate, confirm: () -> Unit, cancel: () -> Unit) {
    Text(stringResource(R.string.goal_adaptive_preview), style = MaterialTheme.typography.titleMedium)
    val diff = candidate.difference()
    GoalGraphPreview(candidate.analysis().plan(), candidate.base(), proposed = true)
    val selective = candidate.selectiveComparison()
    if (selective == null) {
        if (diff.affected().isNotEmpty()) RevisionSteps(R.string.goal_adaptive_affected, diff.affected())
        if (diff.dependenciesChanged().isNotEmpty()) RevisionSteps(R.string.goal_adaptive_dependencies, diff.dependenciesChanged())
        if (diff.risksChanged().isNotEmpty()) RevisionSteps(R.string.goal_adaptive_risks, diff.risksChanged())
    } else {
        if (selective.retained().isNotEmpty()) RevisionSteps(R.string.goal_selective_retained, selective.retained())
        if (selective.modified().isNotEmpty()) RevisionSteps(R.string.goal_graph_steps_changed, selective.modified())
        val events = selective.changes()
        val triggers = events.filter { it.step() == null }
        events.forEach { change ->
            val label = stringResource(selectiveReason(change.kind()))
            val id = change.step()
            if (id == null) {
                Text(label)
            } else {
                val title = stringResource(goalStepTitle(id))
                val scenario = when (change.observation()) {
                    Observation.MANUAL_AT_LEAST_MINIMUM -> R.string.goal_analysis_if_enough
                    Observation.MANUAL_BELOW_MINIMUM -> R.string.goal_analysis_if_low
                    else -> null
                }
                val relevant = triggers.filter { trigger ->
                    when (id) {
                        Id.REVIEW_DEADLINE, Id.REVISE_DEADLINE ->
                            trigger.kind() == Kind.DEPARTURE || trigger.kind() == Kind.DEADLINE_CONSTRAINT
                        else -> trigger.kind() != Kind.DEPARTURE || id == Id.CONFIRM_MANUALLY
                    }
                }.map { stringResource(selectiveReason(it.kind())) }
                val reason = when {
                    scenario != null -> stringResource(R.string.goal_selective_detail, label, stringResource(scenario))
                    relevant.isNotEmpty() -> stringResource(R.string.goal_selective_detail, label, relevant.joinToString())
                    else -> label
                }
                Text(stringResource(R.string.goal_selective_detail, title, reason))
            }
        }
    }
    if (diff.criticalPathChanged()) Text(stringResource(R.string.goal_adaptive_critical))
    if (diff.alternativesChanged()) Text(stringResource(R.string.goal_adaptive_alternatives))
    if ((selective?.changes()?.isEmpty() ?: diff.affected().isEmpty()) && !diff.changes().warnings()) Text(stringResource(R.string.goal_adaptive_same))
    GoalPlanAnalysisPreview(candidate.analysis())
    val blocker = candidate.blocker()
    blocker?.let { goalRevisionMessage(it)?.let { message -> Text(stringResource(message)) } }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = confirm, enabled = blocker == null) { Text(stringResource(R.string.goal_adaptive_accept)) }
        OutlinedButton(onClick = cancel) { Text(stringResource(R.string.goal_adaptive_cancel)) }
    }
}

@Composable
private fun RevisionSteps(label: Int, ids: List<Id>) {
    val titles = ids.map { stringResource(goalStepTitle(it)) }.joinToString()
    Text(stringResource(label, titles))
}

private fun selectiveReason(kind: Kind): Int = when (kind) {
    Kind.DEPARTURE -> R.string.goal_selective_departure
    Kind.MINIMUM -> R.string.goal_selective_minimum
    Kind.CHARGE -> R.string.goal_selective_charge
    Kind.DEADLINE_CONSTRAINT -> R.string.goal_selective_deadline
    Kind.CHARGE_CONSTRAINT -> R.string.goal_selective_threshold
    Kind.SNAPSHOT_STALE -> R.string.goal_adaptive_stale
    Kind.STEP_ADDED -> R.string.goal_selective_added
    Kind.STEP_REMOVED -> R.string.goal_selective_removed
    Kind.STEP_CHANGED -> R.string.goal_selective_changed
    Kind.ACTIVATION -> R.string.goal_selective_activation
    Kind.AVAILABILITY -> R.string.goal_selective_availability
    Kind.DEPENDENCY -> R.string.goal_selective_prerequisites
    Kind.RISK -> R.string.goal_selective_risk
}

internal fun goalRevisionMessage(status: Status): Int? = when (status) {
    Status.PREVIEW, Status.CANCELLED, Status.INVALID_INPUT -> null
    Status.ACCEPTED -> R.string.goal_adaptive_accepted
    Status.UNAVAILABLE -> R.string.goal_adaptive_unavailable
    Status.INVALID_CANDIDATE -> R.string.goal_adaptive_invalid
    Status.STALE -> R.string.goal_adaptive_stale
    Status.CONTEXT_CHANGED -> R.string.goal_adaptive_context_changed
    Status.CONFLICT -> R.string.goal_adaptive_conflict
    Status.NEEDS_CHARGE -> R.string.goal_adaptive_needs_charge
    Status.NEEDS_DEADLINE -> R.string.goal_adaptive_needs_deadline
    Status.STORAGE_UNAVAILABLE -> R.string.goal_session_storage_unavailable
}
