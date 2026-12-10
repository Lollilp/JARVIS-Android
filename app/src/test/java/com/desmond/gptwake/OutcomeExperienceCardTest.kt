package com.desmond.gptwake

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.desmond.gptwake.LocalExecutionEngine.Status.CHARGE_BLOCKED
import com.desmond.gptwake.ui.OutcomeFindings
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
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
}
