package com.desmond.gptwake.ui

import android.app.Activity
import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.BuildConfig
import com.desmond.gptwake.CoreGoalMemory
import com.desmond.gptwake.CoreGoalSession
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.ExperienceCaseSelector
import com.desmond.gptwake.GoalExperience
import com.desmond.gptwake.GoalExperience.Rating
import com.desmond.gptwake.GoalExperience.Result
import com.desmond.gptwake.GoalPlan
import com.desmond.gptwake.LocalExecutionEngine
import com.desmond.gptwake.OutcomeEvaluation
import com.desmond.gptwake.OutcomeEvaluation.Evaluation
import com.desmond.gptwake.OutcomeEvaluation.Finding
import com.desmond.gptwake.R
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OutcomeExperienceCard(
    activity: Activity,
    session: CoreGoalSession,
    live: Evaluation?,
    saveEvidence: () -> Evaluation?,
    inScope: () -> Boolean,
) {
    val contextual = BuildConfig.CORE_CONTEXTUAL_EXPERIENCE && CoreGoalMemory.experienceEnabled()
    val scope = rememberCoroutineScope()
    val mounted = remember { AtomicBoolean(true) }
    DisposableEffect(mounted) { onDispose { mounted.set(false) } }
    val accessible = { mounted.get() && inScope() }
    var open by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<GoalExperience?>(null) }
    var managing by remember { mutableStateOf(false) }
    var comparedPlan by remember { mutableStateOf<GoalPlan?>(null) }
    var draft by remember { mutableStateOf(Rating.NONE) }
    var history by remember { mutableStateOf<GoalExperience.History?>(null) }
    var feedback by remember { mutableStateOf<Result?>(null) }
    var pending by remember { mutableStateOf<AtomicBoolean?>(null) }
    var delete by remember { mutableStateOf<GoalExperience?>(null) }
    var clear by remember { mutableStateOf(false) }
    val formatter = remember {
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
    }

    fun hasCurrentScopeAndSnapshot() = accessible() &&
        session.expire(SystemClock.elapsedRealtime(), ZonedDateTime.now()) === session

    fun freshComparisonPlan(): GoalPlan? =
        if (contextual && LocalExecutionEngine.eligible(session) && hasCurrentScopeAndSnapshot()) session.goalPlan()
        else null

    fun read() {
        if (busy) return
        val store = CoreGoalMemory.open(activity, accessible)
        val planAtRequest = freshComparisonPlan()
        open = true
        editing = null
        managing = false
        delete = null
        clear = false
        history = null
        feedback = null
        busy = true
        scope.launch {
            val found = withContext(Dispatchers.IO) { store?.readExperiences() }
            if (!accessible()) return@launch
            comparedPlan = planAtRequest?.takeIf { freshComparisonPlan() === it }
            history = found
            feedback = if (found == null) Result.UNAVAILABLE else null
            busy = false
        }
    }

    fun change(action: (CoreGoalMemory, () -> Boolean) -> Result) {
        if (busy) return
        val store = CoreGoalMemory.open(activity, accessible)
        if (store == null) {
            history = null
            feedback = Result.UNAVAILABLE
            return
        }
        val planAtRequest = freshComparisonPlan()
        val approval = AtomicBoolean(true)
        pending = approval
        busy = true
        history = null
        feedback = null
        editing = null
        delete = null
        clear = false
        scope.launch {
            val (result, found) = withContext(Dispatchers.IO) {
                val result = action(store) { approval.get() && accessible() }
                result to if (result == Result.UNCERTAIN) null else store.readExperiences()
            }
            if (!accessible()) return@launch
            feedback = result
            comparedPlan = planAtRequest?.takeIf { freshComparisonPlan() === it }
            history = found
            pending = null
            busy = false
            draft = Rating.NONE
        }
    }

    if (live != null) OutcomeFindings(live, formatter)
    if (!open) {
        OutlinedButton(onClick = { read() }) {
            Text(stringResource(R.string.outcome_experience_open))
        }
        return
    }

    feedback?.let { Text(stringResource(experienceMessage(it))) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = !busy, onClick = { read() }) {
            Text(stringResource(R.string.outcome_experience_check_storage))
        }
        if (busy && pending != null) {
            OutlinedButton(onClick = { pending?.set(false) }) {
                Text(stringResource(R.string.outcome_experience_cancel_save))
            }
        }
    }

    val snapshot = history ?: return
    val now = if (contextual) experienceVisibilityTime(snapshot, accessible) else 0L
    val entries = if (contextual) snapshot.entries().filter { it.current(now) } else snapshot.entries()
    val currentRun = live?.criteria()?.sessionId()
    val saved = entries.lastOrNull { it.evaluation().criteria().sessionId() == currentRun }
    if (live != null && live.saveable() && saved == null
        && live.criteria().matches(session) && hasCurrentScopeAndSnapshot()) {
        Text(stringResource(R.string.outcome_experience_assessment_draft, stringResource(ratingLabel(draft))))
        RatingButtons { draft = it }
        OutlinedButton(onClick = {
            val evidence = saveEvidence()
            if (evidence == null || evidence.criteria() != live.criteria()) {
                feedback = Result.CONFLICT
            } else {
                val chosen = draft
                change { store, allowed -> store.saveExperience(snapshot.revision(), evidence, chosen, allowed) }
            }
        }) { Text(stringResource(R.string.outcome_experience_save)) }
    }

    val comparisonPlan = comparedPlan?.takeIf { freshComparisonPlan() === it }
    val reference = previousExperience(entries, session, currentRun, contextual, comparisonPlan, now)
    val earlier = reference.entry
    PreviousExperience(reference, session, contextual, comparisonPlan, formatter)
    val manageTarget = if (contextual && earlier == null && saved == null) {
        latestPriorExperience(entries, session.goal(), currentRun)
    } else null
    if (manageTarget != null) {
        OutlinedButton(onClick = {
            managing = !managing
            editing = null
            delete = null
            clear = false
        }) { Text(stringResource(R.string.contextual_experience_manage)) }
    }
    val managed = if (managing) manageTarget else null
    val shown = saved ?: earlier ?: managed
    if (managed != null) {
        Text(stringResource(R.string.contextual_experience_managed_case,
            formatter.format(Instant.ofEpochMilli(managed.savedAtMs()))))
        ExperienceAssessment(managed, formatter)
    }
    if (shown != null) {
        if (saved != null && earlier != null) {
            Text(stringResource(R.string.outcome_experience_current_saved))
        }
        if (saved != null) ExperienceAssessment(saved, formatter)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { editing = if (editing == shown) null else shown }) {
                Text(stringResource(R.string.outcome_experience_edit))
            }
            OutlinedButton(onClick = { delete = shown }) {
                Text(stringResource(R.string.outcome_experience_delete))
            }
            if (entries.size > 1) {
                OutlinedButton(onClick = { clear = true }) {
                    Text(stringResource(R.string.outcome_experience_clear))
                }
            }
        }
        if (editing == shown) RatingButtons { rating ->
            change { store, allowed -> store.editExperience(shown, rating, allowed) }
        }
        delete?.takeIf { it == shown }?.let { expected ->
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { change { store, allowed -> store.deleteExperience(expected, allowed) } }) {
                    Text(stringResource(R.string.outcome_experience_delete_confirm))
                }
                OutlinedButton(onClick = { delete = null }) { Text(stringResource(android.R.string.cancel)) }
            }
        }
        if (clear) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    change { store, allowed -> store.clearExperiences(snapshot.revision(), allowed) }
                }) { Text(stringResource(R.string.outcome_experience_clear_confirm)) }
                OutlinedButton(onClick = { clear = false }) { Text(stringResource(android.R.string.cancel)) }
            }
        }
    } else if (snapshot.revision() > 0) {
        if (!clear) {
            OutlinedButton(onClick = { clear = true }) {
                Text(stringResource(R.string.outcome_experience_clear))
            }
        } else {
            OutlinedButton(onClick = {
                change { store, allowed -> store.clearExperiences(snapshot.revision(), allowed) }
            }) { Text(stringResource(R.string.outcome_experience_clear_confirm)) }
            OutlinedButton(onClick = { clear = false }) { Text(stringResource(android.R.string.cancel)) }
        }
    }
}

private fun latestPriorExperience(entries: List<GoalExperience>, goal: CoreGoalSession.Goal?, run: UUID?) =
    entries.lastOrNull { it.evaluation().criteria().goal() == goal && it.evaluation().criteria().sessionId() != run }

@Composable
private fun experienceVisibilityTime(snapshot: GoalExperience.History, accessible: () -> Boolean): Long {
    var visibleAt by remember(snapshot) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(snapshot) {
        while (accessible()) {
            val now = System.currentTimeMillis()
            visibleAt = now
            val next = snapshot.entries().filter { it.current(now) }.minOfOrNull { it.visibleUntilMs() } ?: break
            delay((next - now).coerceAtLeast(1L))
        }
    }
    return maxOf(visibleAt, System.currentTimeMillis())
}

internal data class ExperienceReference(val entry: GoalExperience?, val match: ExperienceCaseSelector.Match?)

internal fun previousExperience(
    entries: List<GoalExperience>,
    session: CoreGoalSession,
    currentRun: UUID?,
    contextual: Boolean,
    comparisonPlan: GoalPlan?,
    nowMs: Long,
): ExperienceReference {
    if (!contextual) return ExperienceReference(latestPriorExperience(entries, session.goal(), currentRun), null)
    val match = ExperienceCaseSelector.select(comparisonPlan, session.latestStrategy()?.route(), entries, currentRun, nowMs)
    return ExperienceReference(match?.entry(), match)
}

@Composable
private fun PreviousExperience(
    reference: ExperienceReference,
    session: CoreGoalSession,
    contextual: Boolean,
    comparisonPlan: GoalPlan?,
    formatter: DateTimeFormatter,
) {
    val earlier = reference.entry
    val match = reference.match
    val route = session.latestStrategy()?.route()
    if (earlier == null) {
        Text(stringResource(when {
            !contextual -> R.string.outcome_experience_no_prior
            comparisonPlan == null || comparisonPlan.sourceSnapshot().observedCharge().isEmpty ->
                R.string.contextual_experience_context_unavailable
            else -> R.string.contextual_experience_no_match
        }))
        return
    }
    val past = earlier.evaluation()
    Text(stringResource(R.string.outcome_experience_prior, formatter.format(Instant.ofEpochMilli(earlier.savedAtMs()))))
    Text(stringResource(historicalExecutionStatus(past.status())))
    OutcomeFindings(past, formatter)
    val current = (if (contextual) comparisonPlan else session.goalPlan())?.sourceSnapshot()
    if (current == null) {
        Text(stringResource(R.string.outcome_experience_compare_unknown))
    } else {
        val prior = past.criteria()
        Text(stringResource(R.string.outcome_experience_compare_min, prior.minimum(), current.minimum(),
            stringResource(if (prior.minimum() == current.minimum()) R.string.outcome_experience_equal
                else R.string.outcome_experience_different)))
        Text(stringResource(R.string.outcome_experience_compare_deadline,
            summaryDeparture(prior.departure(), contextual),
            summaryDeparture(current.departure(), contextual),
            stringResource(if (prior.departure() == current.departure()) R.string.outcome_experience_equal
                else R.string.outcome_experience_different)))
        Text(stringResource(when (route) {
            prior.route() -> R.string.outcome_experience_route_equal
            null -> R.string.outcome_experience_route_unknown
            else -> R.string.outcome_experience_route_different
        }))
        past.time()?.let { time ->
            val nowWindow = match?.currentWindowSeconds()
                ?: Duration.between(current.capturedAt(), current.departure()).seconds
            Text(stringResource(R.string.outcome_experience_compare_window, time.value(), nowWindow))
        } ?: Text(stringResource(R.string.outcome_experience_window_unknown))
    }
    if (match != null) {
        Text(stringResource(contextualReason(match.reason())))
        Text(stringResource(R.string.contextual_experience_difference, match.timeDifferenceSeconds(),
            match.chargeDifference()))
        Text(stringResource(R.string.contextual_experience_current_sample, match.currentCharge(),
            formatter.format(requireNotNull(current).capturedAt().toInstant())))
        if (earlier.rating() == Rating.NOT_READY) {
            Text(stringResource(R.string.contextual_experience_unknown_reason))
        }
    }
    ExperienceAssessment(earlier, formatter)
}

private fun summaryDeparture(date: ZonedDateTime, includeZone: Boolean): String {
    val label = date.format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
    return if (includeZone) "$label (${date.zone.id})" else label
}

private fun contextualReason(reason: ExperienceCaseSelector.Reason): Int = when (reason) {
    ExperienceCaseSelector.Reason.ONLY_MATCH -> R.string.contextual_experience_only_match
    ExperienceCaseSelector.Reason.TIME -> R.string.contextual_experience_closest_time
    ExperienceCaseSelector.Reason.CHARGE -> R.string.contextual_experience_closest_charge
    ExperienceCaseSelector.Reason.SAVED_AT -> R.string.contextual_experience_most_recent
    ExperienceCaseSelector.Reason.SESSION_ID -> R.string.contextual_experience_session_order
}

@Composable
private fun ExperienceAssessment(entry: GoalExperience, formatter: DateTimeFormatter) {
    if (entry.rating() == Rating.NONE) {
        Text(stringResource(R.string.outcome_experience_assessment_none))
    } else {
        Text(stringResource(R.string.outcome_experience_assessment,
            stringResource(ratingLabel(entry.rating())), formatter.format(Instant.ofEpochMilli(entry.ratedAtMs()))))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RatingButtons(select: (Rating) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (rating in Rating.values()) {
            OutlinedButton(onClick = { select(rating) }) { Text(stringResource(ratingLabel(rating))) }
        }
    }
}

@Composable
internal fun OutcomeFindings(evaluation: Evaluation, formatter: DateTimeFormatter) {
    val criteria = evaluation.criteria()
    Text(stringResource(R.string.outcome_experience_criteria, criteria.version(), criteria.minimum(),
        criteria.departure().format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))))
    val time = evaluation.timeCondition()
    val battery = evaluation.batteryCondition()
    Text(stringResource(R.string.outcome_experience_time, criteria.reviewMinutes(), stringResource(findingLabel(time))))
    time.measurement()?.let { value ->
        Text(stringResource(R.string.local_execution_clock_receipt, value.value(),
            formatter.format(Instant.ofEpochMilli(value.receivedAtMs()))))
    }
    Text(stringResource(R.string.outcome_experience_battery, stringResource(findingLabel(battery))))
    battery.measurement()?.let { value ->
        Text(stringResource(R.string.local_execution_battery_receipt, value.value(),
            formatter.format(Instant.ofEpochMilli(value.receivedAtMs()))))
    }
    if (evaluation.beforeDeparture() && battery.state() == OutcomeEvaluation.State.NOT_MET) {
        Text(stringResource(R.string.outcome_experience_before_deadline))
    }
    Text(stringResource(R.string.outcome_experience_deadline_unknown))
}

private fun findingLabel(finding: Finding): Int = if (finding.awaiting()) {
    R.string.outcome_experience_waiting
} else when (finding.state()) {
    OutcomeEvaluation.State.CONFIRMED -> R.string.outcome_experience_met
    OutcomeEvaluation.State.NOT_MET -> R.string.outcome_experience_not_met
    OutcomeEvaluation.State.UNKNOWN -> R.string.outcome_experience_unknown
}

private fun ratingLabel(rating: Rating): Int = when (rating) {
    Rating.NONE -> R.string.outcome_experience_rating_none
    Rating.READY -> R.string.outcome_experience_rating_ready
    Rating.NOT_READY -> R.string.outcome_experience_rating_not_ready
    Rating.UNSURE -> R.string.outcome_experience_rating_unsure
}

private fun experienceMessage(result: Result): Int = when (result) {
    Result.SAVED -> R.string.outcome_experience_saved
    Result.UNCHANGED -> R.string.outcome_experience_unchanged
    Result.DELETED -> R.string.outcome_experience_deleted
    Result.CONFLICT -> R.string.outcome_experience_conflict
    Result.DENIED -> R.string.outcome_experience_denied
    Result.UNAVAILABLE -> R.string.outcome_experience_unavailable
    Result.UNCERTAIN -> R.string.outcome_experience_uncertain
}
