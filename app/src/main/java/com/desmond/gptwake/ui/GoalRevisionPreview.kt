package com.desmond.gptwake.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.AdaptivePlanningEngine.Candidate
import com.desmond.gptwake.AdaptivePlanningEngine.Selection
import com.desmond.gptwake.AdaptivePlanningEngine.Status
import com.desmond.gptwake.GoalDependencyEngine.Observation
import com.desmond.gptwake.GoalStep.Id
import com.desmond.gptwake.SelectiveReplanning.Kind
import com.desmond.gptwake.R
import com.desmond.gptwake.StrategyEvaluationEngine.Comparison
import com.desmond.gptwake.StrategyEvaluationEngine.Constraint
import com.desmond.gptwake.StrategyEvaluationEngine.Route
import com.desmond.gptwake.StrategyEvaluationEngine.Verdict
import java.util.UUID

@Composable
internal fun GoalRevisionPreview(
    candidate: Candidate,
    select: (Route) -> Selection?,
    confirm: (UUID?) -> Unit,
    cancel: () -> Unit,
) {
    var selection by remember(candidate.id()) { mutableStateOf<Selection?>(null) }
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
    val strategies = candidate.strategies()
    if (strategies == null || strategies.options().isEmpty()) GoalPlanAnalysisPreview(candidate.analysis())
    if (strategies != null) {
        StrategyComparisonPreview(strategies, selection?.route()) { route -> selection = select(route) }
    }
    val blocker = candidate.blocker()
    if (blocker != Status.STRATEGY_UNAVAILABLE) {
        blocker?.let { goalRevisionMessage(it)?.let { message -> Text(stringResource(message)) } }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = { confirm(selection?.id()) },
            enabled = blocker == null && (strategies == null || selection != null)) {
            Text(stringResource(if (strategies == null) R.string.goal_adaptive_accept else R.string.goal_strategy_confirm))
        }
        OutlinedButton(onClick = cancel) { Text(stringResource(R.string.goal_adaptive_cancel)) }
    }
}

internal fun strategyTitle(route: Route): Int = when (route) {
    Route.REQUIRED -> R.string.goal_strategy_required
    Route.WITH_CHECK -> R.string.goal_strategy_extra
}

@Composable
private fun StrategyComparisonPreview(comparison: Comparison, selected: Route?, select: (Route) -> Unit) {
    if (comparison.options().isEmpty()) {
        Text(stringResource(when (comparison.blocker()) {
            Constraint.DEADLINE -> R.string.goal_adaptive_needs_deadline
            Constraint.MEASUREMENT_REQUIRED -> R.string.goal_adaptive_needs_charge
            Constraint.CHARGING_REQUIRED -> R.string.goal_strategy_charging
            else -> R.string.goal_strategy_ineligible
        }))
        return
    }
    Text(stringResource(R.string.goal_strategy_window_unknown_duration, comparison.reviewWindow().toMinutes()))
    Text(stringResource(when (comparison.verdict()) {
        Verdict.TRADE_OFF -> R.string.goal_strategy_tradeoff
        Verdict.ONLY_ELIGIBLE -> R.string.goal_strategy_only
        Verdict.EQUIVALENT -> R.string.goal_strategy_equivalent
        Verdict.NO_ELIGIBLE -> R.string.goal_strategy_ineligible
    }))
    comparison.options().forEach { option ->
        val title = stringResource(strategyTitle(option.route()))
        Text(title, style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.goal_strategy_actions, option.steps().size))
        if (option.extraCheck() || comparison.verdict() == Verdict.TRADE_OFF) Text(stringResource(if (option.extraCheck()) R.string.goal_strategy_extra_tradeoff
            else R.string.goal_strategy_required_tradeoff))
        option.steps().forEach { step ->
            val stepTitle = stringResource(goalStepTitle(step.id()))
            if (step.prerequisites().isNotEmpty()) {
                val prerequisites = step.prerequisites().map { stringResource(goalStepTitle(it)) }.joinToString()
                Text(stringResource(R.string.goal_selective_detail, stepTitle,
                    stringResource(R.string.goal_graph_after, prerequisites)))
            }
            GoalRiskDetail(step.id(), step.risk())
        }
        FilterChip(selected = selected == option.route(), onClick = { select(option.route()) },
            label = { Text(title) })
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
    Status.STRATEGY_UNAVAILABLE -> R.string.goal_strategy_ineligible
    Status.STRATEGY_SELECTION_REQUIRED -> R.string.goal_strategy_choose
}
