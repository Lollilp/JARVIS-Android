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
import com.desmond.gptwake.GoalStep.Id
import com.desmond.gptwake.R

@Composable
internal fun GoalRevisionPreview(candidate: Candidate, confirm: () -> Unit, cancel: () -> Unit) {
    Text(stringResource(R.string.goal_adaptive_preview), style = MaterialTheme.typography.titleMedium)
    val diff = candidate.difference()
    GoalGraphPreview(candidate.analysis().plan(), candidate.base(), proposed = true)
    if (diff.affected().isNotEmpty()) RevisionSteps(R.string.goal_adaptive_affected, diff.affected())
    if (diff.dependenciesChanged().isNotEmpty()) RevisionSteps(R.string.goal_adaptive_dependencies, diff.dependenciesChanged())
    if (diff.risksChanged().isNotEmpty()) RevisionSteps(R.string.goal_adaptive_risks, diff.risksChanged())
    if (diff.criticalPathChanged()) Text(stringResource(R.string.goal_adaptive_critical))
    if (diff.alternativesChanged()) Text(stringResource(R.string.goal_adaptive_alternatives))
    if (diff.affected().isEmpty() && !diff.changes().warnings()) Text(stringResource(R.string.goal_adaptive_same))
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
