package com.desmond.gptwake.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.desmond.gptwake.GoalDependencyEngine.Block
import com.desmond.gptwake.GoalDependencyEngine.Observation
import com.desmond.gptwake.GoalDependencyEngine.State
import com.desmond.gptwake.GoalPlanAnalysis
import com.desmond.gptwake.GoalRiskEngine.Category
import com.desmond.gptwake.GoalRiskEngine.Evidence
import com.desmond.gptwake.GoalRiskEngine.Hazard
import com.desmond.gptwake.GoalRiskEngine.Severity
import com.desmond.gptwake.GoalRiskEngine.Risk
import com.desmond.gptwake.GoalStep.Id
import com.desmond.gptwake.R

@Composable
internal fun GoalPlanAnalysisPreview(analysis: GoalPlanAnalysis) {
    Text(stringResource(R.string.goal_analysis_heading), style = MaterialTheme.typography.titleSmall)
    analysis.scenarios().forEach { scenario ->
        val observation = when (scenario.observation()) {
            Observation.CAPTURED -> null
            Observation.MANUAL_AT_LEAST_MINIMUM -> R.string.goal_analysis_if_enough
            Observation.MANUAL_BELOW_MINIMUM -> R.string.goal_analysis_if_low
        }
        observation?.let { Text(stringResource(it), style = MaterialTheme.typography.titleSmall) }
        if (scenario.deadlineRevisionRequired()) Text(stringResource(R.string.goal_analysis_revise_first))
        if (scenario.recommended().isNotEmpty()) {
            Text(stringResource(R.string.goal_analysis_required_route, stepNames(scenario.recommended(), " → ")))
            Text(stringResource(R.string.goal_analysis_critical, stepNames(scenario.criticalPath(), " → ")))
        }
        if (scenario.withOptionalCheck().isNotEmpty()) {
            Text(stringResource(R.string.goal_analysis_optional_route, stepNames(scenario.withOptionalCheck(), " → ")))
            Text(stringResource(R.string.goal_analysis_tradeoff))
        }
        scenario.steps().forEach { (id, step) ->
            val title = stringResource(goalStepTitle(id))
            when (step.state()) {
                State.INACTIVE -> Unit
                State.UNREACHABLE -> Text(stringResource(R.string.goal_analysis_unreachable, title,
                    stringResource(when (step.block()) {
                        Block.INACTIVE_PREREQUISITE, Block.UNREACHABLE_PREREQUISITE -> R.string.goal_analysis_missing_dependency
                        Block.CONDITION_NOT_MET -> R.string.goal_analysis_condition_unmet
                        Block.DEADLINE -> R.string.goal_analysis_revise_first
                        Block.CHARGE_WITHOUT_MEASUREMENT -> R.string.goal_analysis_missing_measurement
                        Block.CHARGE_WITHOUT_RECHECK -> R.string.goal_analysis_missing_recheck
                        Block.NONE -> error("Unreachable step without a cause")
                    })))
                State.REACHABLE -> {
                    if (step.blockedSteps().isNotEmpty()) {
                        Text(stringResource(R.string.goal_analysis_blocks, title, stepNames(step.blockedSteps())))
                    }
                    if (step.independentSteps().isNotEmpty()) {
                        Text(stringResource(R.string.goal_analysis_independent, title, stepNames(step.independentSteps())))
                    }
                }
            }
        }
    }
    Text(stringResource(R.string.goal_analysis_risk_heading), style = MaterialTheme.typography.titleSmall)
    analysis.plan().steps().forEach { step ->
        GoalRiskDetail(step.stepId(), analysis.risks().getValue(step.stepId()))
    }
}

@Composable
internal fun GoalRiskDetail(id: Id, risk: Risk) {
    val category = stringResource(when (risk.hazard().category()) {
        Category.DEADLINE -> R.string.goal_analysis_risk_time
        Category.BATTERY -> R.string.goal_analysis_risk_battery
        Category.VERIFICATION -> R.string.goal_analysis_risk_verification
    })
    val severity = stringResource(when (risk.hazard().severity()) {
        Severity.LOW -> R.string.goal_analysis_severity_low
        Severity.MEDIUM -> R.string.goal_analysis_severity_medium
        Severity.HIGH -> R.string.goal_analysis_severity_high
    })
    val evidence = stringResource(when (risk.evidence()) {
        Evidence.CONFIRMED -> R.string.goal_analysis_risk_confirmed
        Evidence.POSSIBLE -> R.string.goal_analysis_risk_possible
        Evidence.UNKNOWN -> R.string.goal_analysis_risk_unknown
    })
    Text(stringResource(R.string.goal_analysis_risk_step,
        stringResource(goalStepTitle(id)), category, severity, evidence))
    Text(stringResource(when (risk.hazard()) {
        Hazard.EXPIRED -> R.string.goal_analysis_hazard_expired
        Hazard.SHORT_WINDOW -> R.string.goal_analysis_hazard_short_window
        Hazard.WINDOW_CAN_SHRINK -> R.string.goal_analysis_hazard_window_can_shrink
        Hazard.UNKNOWN_CHARGE -> R.string.goal_analysis_hazard_unknown_charge
        Hazard.LOW_CHARGE -> R.string.goal_analysis_hazard_low_charge
        Hazard.CONDITIONAL_LOW_CHARGE -> R.string.goal_analysis_hazard_conditional_charge
        Hazard.CHARGE_AFTER_CHARGING_UNKNOWN -> R.string.goal_analysis_hazard_recheck
        Hazard.PREMATURE_CONFIRMATION -> R.string.goal_analysis_hazard_confirmation
        Hazard.INDICATOR_DISAGREEMENT -> R.string.goal_analysis_hazard_indicator
    }))
}

@Composable
private fun stepNames(ids: List<Id>, separator: String = ", "): String =
    ids.map { stringResource(goalStepTitle(it)) }.joinToString(separator)
