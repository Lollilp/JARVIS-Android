package com.desmond.gptwake.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.GoalPlan
import com.desmond.gptwake.GoalStep
import com.desmond.gptwake.GoalStep.Id
import com.desmond.gptwake.R
import com.desmond.gptwake.StrategyDecision
import java.time.format.DateTimeFormatter

@Composable
internal fun GoalGraphPreview(plan: GoalPlan, previous: GoalPlan?, proposed: Boolean = false,
                              strategy: StrategyDecision? = null) {
    PlanFacts(plan.sourceSnapshot())
    Text(stringResource(R.string.goal_graph_revision, plan.version()), style = MaterialTheme.typography.titleSmall)
    val steps = strategy?.let { route ->
        val byId = plan.steps().associateBy { it.stepId() }
        route.steps().map { byId.getValue(it) }
    } ?: plan.steps()
    steps.forEachIndexed { index, step ->
        Column(Modifier.padding(vertical = 4.dp)) {
            val title = stringResource(goalStepTitle(step.title()))
            Text(stringResource(R.string.phone_plan_step_number, index + 1, title),
                style = MaterialTheme.typography.titleSmall)
            val type = stringResource(when (step.type()) {
                GoalStep.Type.REQUIRED -> R.string.goal_graph_required
                GoalStep.Type.CONDITIONAL -> R.string.goal_graph_conditional
                GoalStep.Type.OPTIONAL -> R.string.goal_graph_optional
            })
            val status = stringResource(when (step.status()) {
                GoalStep.Status.READY -> R.string.goal_graph_ready
                GoalStep.Status.WAITING -> R.string.goal_graph_waiting
                GoalStep.Status.CONDITIONAL -> R.string.goal_graph_waiting_for_check
            })
            Text(stringResource(R.string.goal_graph_step_status, type, status))
            Text(stringResource(planStepLabel(step.description())))
            val reason = when (step.rationale()) {
                GoalStep.Rationale.REVIEW_TIME -> R.string.goal_graph_reason_review
                GoalStep.Rationale.REVISE_TIME -> R.string.goal_graph_reason_revise
                GoalStep.Rationale.UNKNOWN_CHARGE -> R.string.phone_plan_unknown
                GoalStep.Rationale.LOW_CHARGE -> if (step.type() == GoalStep.Type.CONDITIONAL)
                    R.string.goal_graph_reason_low_conditional else R.string.phone_plan_low
                GoalStep.Rationale.CHECK_AFTER_CHARGING -> R.string.goal_graph_reason_recheck
                GoalStep.Rationale.CONFIRM_READINESS -> R.string.goal_graph_reason_confirm
                GoalStep.Rationale.SECOND_OPINION -> R.string.goal_graph_reason_optional
            }
            Text(stringResource(reason))
            if (step.dependencies().isNotEmpty()) {
                val dependencies = step.dependencies().map { dependency ->
                    val name = stringResource(goalStepTitle(dependency.stepId()))
                    if (dependency.onlyIfActive()) stringResource(R.string.goal_graph_dependency_if_active, name) else name
                }
                Text(stringResource(R.string.goal_graph_after, dependencies.joinToString()))
            }
            if (step.activationCondition() == GoalStep.Condition.MANUAL_CHECK_BELOW_MINIMUM) {
                Text(stringResource(R.string.goal_graph_only_if_low))
            }
            if (step.readinessCondition() == GoalStep.Condition.VALID_DEADLINE_AND_FRESH_SUFFICIENT_CHARGE) {
                Text(stringResource(R.string.goal_graph_confirm_condition))
            }
        }
    }
    if (previous != null) GoalRevisionSummary(plan, previous, proposed)
}

@Composable
internal fun GoalHistoricalSnapshot(plan: GoalPlan, heading: Int) {
    val old = plan.sourceSnapshot()
    Text(stringResource(heading, plan.version()), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(R.string.phone_plan_snapshot, DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(old.capturedAt())))
    Text(stringResource(R.string.phone_plan_departure_value, DateTimeFormatter.ISO_OFFSET_DATE_TIME.format(old.departure())))
    val charge = old.observedCharge()
    Text(if (charge.isPresent) stringResource(R.string.phone_plan_charge, charge.asInt, old.minimum())
        else stringResource(R.string.phone_plan_charge_unavailable, old.minimum()))
}

@Composable
private fun GoalRevisionSummary(plan: GoalPlan, previous: GoalPlan, proposed: Boolean) {
    GoalHistoricalSnapshot(previous, if (proposed) R.string.goal_adaptive_base else R.string.goal_graph_previous)
    val changes = plan.changesFrom(previous)
    val changedInputs = buildList {
        if (changes.departure()) add(stringResource(R.string.phone_plan_departure_input))
        if (changes.minimum()) add(stringResource(R.string.phone_plan_minimum_input))
        if (changes.observedCharge()) add(stringResource(R.string.goal_graph_title_check_charge))
    }
    if (changedInputs.isNotEmpty()) {
        Text(stringResource(R.string.goal_graph_inputs_changed, changedInputs.joinToString()))
    }
    if (changes.warnings()) Text(stringResource(R.string.goal_graph_warnings_changed))
    GoalChangedSteps(R.string.goal_graph_steps_added, changes.added())
    GoalChangedSteps(R.string.goal_graph_steps_removed, changes.removed())
    GoalChangedSteps(R.string.goal_graph_steps_changed, changes.changed())
    if (changes.added().isEmpty() && changes.removed().isEmpty() && changes.changed().isEmpty()) {
        Text(stringResource(R.string.goal_graph_same_steps))
    }
}

@Composable
private fun GoalChangedSteps(label: Int, steps: List<Id>) {
    if (steps.isNotEmpty()) {
        val names = steps.map { stringResource(goalStepTitle(it)) }
        Text(stringResource(label, names.joinToString()))
    }
}

internal fun goalStepTitle(id: Id): Int = when (id) {
    Id.REVIEW_DEADLINE -> R.string.goal_graph_title_review_deadline
    Id.REVISE_DEADLINE -> R.string.goal_graph_title_revise_deadline
    Id.CHECK_CHARGE -> R.string.goal_graph_title_check_charge
    Id.CHARGE -> R.string.goal_graph_title_charge
    Id.CHARGE_IF_BELOW -> R.string.goal_graph_title_charge_if_below
    Id.RECHECK_CHARGE -> R.string.goal_graph_title_recheck
    Id.CONFIRM_MANUALLY -> R.string.goal_graph_title_confirm
    Id.VERIFY_INDICATOR -> R.string.goal_graph_title_verify_indicator
}
