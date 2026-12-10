package com.desmond.gptwake

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.desmond.gptwake.LocalExecutionEngine.Check.BATTERY
import com.desmond.gptwake.LocalExecutionEngine.Check.VERIFY_LOCAL_EVIDENCE
import com.desmond.gptwake.LocalExecutionEngine.Observation
import com.desmond.gptwake.LocalExecutionEngine.Operation
import com.desmond.gptwake.LocalExecutionEngine.OperationState
import com.desmond.gptwake.LocalExecutionEngine.Receipt
import com.desmond.gptwake.LocalExecutionEngine.Source.LOCAL_JOURNAL
import com.desmond.gptwake.LocalExecutionEngine.Status
import com.desmond.gptwake.LocalExecutionEngine.Status.CHARGE_BLOCKED
import com.desmond.gptwake.ui.ExecutionReceipt
import com.desmond.gptwake.ui.OutcomeFindings
import com.desmond.gptwake.ui.historicalExecutionStatus
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32])
class OutcomeExperienceCardTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun showsMeasuredFailureSeparatelyFromUnknownDepartureOutcome() {
        val criteria = OutcomeEvaluationTest.criteria(UUID.randomUUID(), 60, 2)
        val receipt = OutcomeEvaluationTest.receipt(criteria, CHARGE_BLOCKED,
            OutcomeEvaluationTest.time(301), OutcomeEvaluationTest.battery(54, false))
        val evaluation = OutcomeEvaluation.evaluate(criteria, receipt, OutcomeEvaluationTest.NOW, false)
        compose.setContent {
            MaterialTheme {
                OutcomeFindings(evaluation, DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC))
            }
        }
        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(context.getString(R.string.outcome_experience_battery,
            context.getString(R.string.outcome_experience_not_met))).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.outcome_experience_before_deadline)).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.outcome_experience_deadline_unknown)).assertIsDisplayed()
    }

    @Test
    fun journalExplainsHistoricalStopWithoutChangingActiveInstructions() {
        val criteria = OutcomeEvaluationTest.criteria(UUID.randomUUID(), 60, 2)
        val stale = OutcomeEvaluationTest.receipt(criteria, Status.STALE, OutcomeEvaluationTest.time(320),
            Operation(BATTERY, OperationState.BLOCKED, 0, Observation.pending()))
        val current = Receipt(UUID.randomUUID(), criteria.planId(), 3, Status.CHECKS_PASSED,
            listOf(OutcomeEvaluationTest.time(320), OutcomeEvaluationTest.battery(75, true),
                Operation(VERIFY_LOCAL_EVIDENCE, OperationState.COMPLETED, OutcomeEvaluationTest.START + 2_500,
                    Observation.measured(LOCAL_JOURNAL, OutcomeEvaluationTest.NOW.atZone(ZoneOffset.UTC), 0, true))),
            false)
        val formatter = DateTimeFormatter.ISO_INSTANT.withZone(ZoneOffset.UTC)
        compose.setContent {
            MaterialTheme {
                Column {
                    ExecutionReceipt(stale, formatter, historical = true)
                    ExecutionReceipt(current, formatter, historical = false)
                }
            }
        }
        val context = RuntimeEnvironment.getApplication()
        fun label(resource: Int, vararg arguments: Any) = context.getString(resource, *arguments)
        compose.onNodeWithText(label(R.string.local_execution_version, 2,
            label(R.string.local_execution_history_stale))).assertExists()
        compose.onNodeWithText(label(R.string.local_execution_version, 2,
            label(R.string.local_execution_stale))).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.local_execution_operation_status,
            label(R.string.local_execution_history_battery), label(R.string.local_execution_operation_blocked))).assertExists()
        compose.onNodeWithText(label(R.string.local_execution_operation_status,
            label(R.string.local_execution_step_battery), label(R.string.local_execution_operation_blocked))).assertDoesNotExist()
        compose.onNodeWithText(label(R.string.local_execution_version, 3,
            label(R.string.local_execution_passed))).assertExists()

        val terminalReasons = mapOf(
            Status.CHECKS_PASSED to R.string.local_execution_history_passed,
            Status.CANCELLED to R.string.local_execution_history_cancelled,
            Status.PLAN_CHANGED to R.string.local_execution_history_plan_changed,
            Status.CLOCK_UNAVAILABLE to R.string.local_execution_history_clock_unavailable,
            Status.CHARGE_UNAVAILABLE to R.string.local_execution_history_charge_unavailable,
            Status.DEADLINE_BLOCKED to R.string.local_execution_history_deadline_blocked,
            Status.CHARGE_BLOCKED to R.string.local_execution_history_charge_blocked,
            Status.JOURNAL_UNAVAILABLE to R.string.local_execution_history_save_unverified,
            Status.INTERRUPTED to R.string.local_execution_history_interrupted,
            Status.ANDROID_UNAVAILABLE to R.string.local_execution_history_android_unavailable,
        )
        terminalReasons.forEach { (status, expected) -> assertEquals(expected, historicalExecutionStatus(status)) }
    }
}
