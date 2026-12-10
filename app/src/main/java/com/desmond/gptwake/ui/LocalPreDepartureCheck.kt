package com.desmond.gptwake.ui

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.desmond.gptwake.CoreGoalMemory
import com.desmond.gptwake.CoreGoalSession
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.ExecutionErrorClassifier.Advice
import com.desmond.gptwake.ExecutionErrorClassifier.Failure
import com.desmond.gptwake.ExecutionErrorClassifier.Reason
import com.desmond.gptwake.LocalExecutionEngine
import com.desmond.gptwake.LocalExecutionEngine.Check
import com.desmond.gptwake.LocalExecutionEngine.Offer
import com.desmond.gptwake.LocalExecutionEngine.OperationState
import com.desmond.gptwake.LocalExecutionEngine.Outcome
import com.desmond.gptwake.LocalExecutionEngine.StepOffer
import com.desmond.gptwake.LocalExecutionEngine.Receipt
import com.desmond.gptwake.LocalExecutionEngine.Status
import com.desmond.gptwake.OutcomeEvaluation
import com.desmond.gptwake.R
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

@Composable
internal fun LocalPreDepartureCheck(activity: Activity, session: CoreGoalSession, reviewing: Boolean,
                                    inputRevision: AtomicLong) {
    val orchestrated = LocalExecutionEngine.orchestrationEnabled()
    val recovery = LocalExecutionEngine.recoveryEnabled()
    val experience = CoreGoalMemory.experienceEnabled()
    val experienceScope = remember { AtomicLong() }
    val planScope = remember(session, reviewing) { AtomicBoolean(true) }
    val engine = remember(activity, inputRevision) {
        try {
            CorePhonePlanning.localExecution(activity, inputRevision::get)
        } catch (_: RuntimeException) {
            null
        }
    }
    if (engine == null) {
        Text(stringResource(R.string.local_execution_journal_unavailable))
        return
    }
    var offer by remember { mutableStateOf<Offer?>(null) }
    var run by remember { mutableStateOf<UUID?>(null) }
    var nextApproval by remember { mutableStateOf<StepOffer?>(null) }
    var visibleSession by remember { mutableStateOf<UUID?>(null) }
    var status by remember { mutableStateOf<Status?>(null) }
    var failure by remember { mutableStateOf<Failure?>(null) }
    var legacyUnavailable by remember { mutableStateOf(false) }
    var journalVerified by remember { mutableStateOf<Boolean?>(null) }
    var history by remember { mutableStateOf<List<Receipt>>(emptyList()) }
    var monitored by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }

    fun refresh() {
        if (recovery) {
            val result = CorePhonePlanning.localRecoveryHistory(activity)
            history = result.entries()
            legacyUnavailable = result.legacyUnavailable()
            if (result.activeUnavailable()) {
                val stopped = engine.historyUnavailable()
                failure = stopped.failure()
                status = stopped.status()
                offer = null
                run = null
                nextApproval = null
                journalVerified = null
            }
            return
        }
        try {
            history = CorePhonePlanning.localExecutionHistory(activity)
        } catch (_: IOException) {
            history = emptyList()
            status = Status.JOURNAL_UNAVAILABLE
        } catch (_: RuntimeException) {
            history = emptyList()
            status = Status.JOURNAL_UNAVAILABLE
        }
    }

    fun showOutcome(outcome: Outcome) {
        status = outcome.status()
        failure = outcome.failure()
        journalVerified = null
        run = when (outcome.status()) {
            Status.RUNNING, Status.AWAITING_APPROVAL -> outcome.sessionId()
            else -> null
        }
        nextApproval = if (outcome.status() == Status.AWAITING_APPROVAL) {
            engine.nextApproval(outcome.sessionId())
        } else null
        if (orchestrated && outcome.sessionId() != null) visibleSession = outcome.sessionId()
        if ((orchestrated || showHistory) && status != Status.JOURNAL_UNAVAILABLE) refresh()
    }

    fun stop(hideHistory: Boolean = false) {
        val stopping = offer != null || run != null
        val outcome = if (hideHistory && recovery) engine.revokePermission() else engine.cancel()
        offer = null
        run = null
        nextApproval = null
        if (stopping) {
            status = outcome.status()
            failure = outcome.failure()
            journalVerified = null
        }
        if (hideHistory) {
            if (experience) experienceScope.incrementAndGet()
            failure = null
            legacyUnavailable = false
            journalVerified = null
            showHistory = false
            history = emptyList()
            visibleSession = null
        } else if (stopping && (orchestrated || showHistory) && status != Status.JOURNAL_UNAVAILABLE) {
            refresh()
        }
    }

    LifecycleResumeEffect(activity) {
        val screenOff = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stop(hideHistory = true)
            }
        }
        val registered = try {
            ContextCompat.registerReceiver(activity, screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF),
                ContextCompat.RECEIVER_NOT_EXPORTED)
            true
        } catch (_: RuntimeException) {
            false
        }
        val decor = activity.window.decorView
        val observer = decor.viewTreeObserver
        val focus = ViewTreeObserver.OnWindowFocusChangeListener { if (!it) stop(hideHistory = true) }
        observer.addOnWindowFocusChangeListener(focus)
        monitored = registered
        if (!registered) status = Status.ANDROID_UNAVAILABLE
        onPauseOrDispose {
            monitored = false
            stop(hideHistory = true)
            if (registered) activity.unregisterReceiver(screenOff)
            val activeObserver = if (observer.isAlive) observer else decor.viewTreeObserver
            activeObserver.removeOnWindowFocusChangeListener(focus)
        }
    }

    DisposableEffect(session, reviewing) {
        onDispose {
            if (experience) planScope.set(false)
            stop()
        }
    }

    LaunchedEffect(run) {
        if (orchestrated) return@LaunchedEffect
        val id = run ?: return@LaunchedEffect
        while (run == id) {
            withFrameNanos { }
            if (run != id) break
            val result = engine.advance(id)
            if (result.status() != Status.RUNNING) {
                status = result.status()
                run = null
                if (showHistory && status != Status.JOURNAL_UNAVAILABLE) refresh()
            }
        }
    }

    if (!reviewing && monitored && LocalExecutionEngine.eligible(session)) {
        if (offer == null && run == null && engine.canPropose(session)) {
            OutlinedButton(onClick = { offer = engine.propose(session) }) {
                Text(stringResource(R.string.local_execution_open))
            }
        }
        offer?.let { offered ->
            Text(stringResource(if (orchestrated) R.string.local_execution_step_scope else R.string.local_execution_scope))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    if (offer === offered) {
                        offer = null
                        if (experience) experienceScope.incrementAndGet()
                        showOutcome(engine.confirm(offered))
                    }
                }) {
                    Text(stringResource(if (orchestrated) R.string.local_execution_step_time else R.string.local_execution_confirm))
                }
                OutlinedButton(onClick = { stop() }) { Text(stringResource(R.string.local_execution_cancel)) }
            }
        }
        nextApproval?.let { approval ->
            Button(onClick = {
                if (nextApproval === approval) {
                    nextApproval = null
                    showOutcome(engine.confirmStep(approval))
                }
            }) { Text(stringResource(executionCheck(approval.check()))) }
        }
    }
    if (run != null) {
        OutlinedButton(onClick = { stop() }) { Text(stringResource(R.string.local_execution_cancel)) }
    }
    val diagnostic = failure
    if (diagnostic == null) {
        status?.let { Text(stringResource(executionStatus(it))) }
    } else if (monitored) {
        ExecutionFailure(diagnostic, journalVerified)
    }
    if (monitored && engine.journalBlocked()) {
        OutlinedButton(onClick = {
            journalVerified = engine.verifyRecoveryJournal()
            if (journalVerified == true) {
                refresh()
                if (failure == null && !engine.journalBlocked()) status = null
            }
        }) { Text(stringResource(R.string.local_execution_verify_history)) }
    }
    if (monitored && diagnostic == null && journalVerified == true) {
        Text(stringResource(R.string.local_execution_verified_history))
    }
    if (legacyUnavailable && monitored) {
        Text(stringResource(R.string.local_execution_legacy_history_unavailable))
    }
    if (monitored) {
        OutlinedButton(onClick = {
            showHistory = !showHistory
            if (showHistory) refresh()
        }) {
            Text(stringResource(if (showHistory) R.string.local_execution_history_close else R.string.local_execution_history))
        }
    }
    if (monitored && (showHistory || visibleSession != null)) {
        if (showHistory && history.isEmpty() && status != Status.JOURNAL_UNAVAILABLE) {
            Text(stringResource(R.string.local_execution_history_empty))
        }
        val formatter = remember {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
        }
        val checkpoint = diagnostic?.lastConfirmed()
        val receipts = if (showHistory) history.asReversed() else history.filter { it.sessionId() == visibleSession }
        if (checkpoint != null && (!showHistory || receipts.none { it.sessionId() == checkpoint.sessionId() })) {
            ExecutionReceipt(checkpoint, formatter, stopped = true)
        }
        if (showHistory || checkpoint == null) {
            for (receipt in receipts) {
                ExecutionReceipt(receipt, formatter)
                if (experience && showHistory && engine.outcomeCriteria(receipt.sessionId()) == null) {
                    Text(stringResource(R.string.outcome_experience_no_criteria))
                }
            }
        }
    }
    if (experience && monitored && !reviewing && session.goal() != null) {
        val epoch = experienceScope.get()
        val version = inputRevision.get()
        val criteria = visibleSession?.let { engine.outcomeCriteria(it) }
        val checkpoint = diagnostic?.lastConfirmed()
        val receipt = checkpoint ?: history.firstOrNull { it.sessionId() == visibleSession }
        val evaluation = OutcomeEvaluation.evaluate(criteria, receipt, Instant.now(), checkpoint?.status() == Status.RUNNING)
        key(epoch, version, visibleSession, planScope) {
            OutcomeExperienceCard(activity, session, evaluation, saveEvidence = {
                if (engine.journalBlocked() || diagnostic != null &&
                    (diagnostic.outcomeUnknown() && diagnostic.status() == Status.JOURNAL_UNAVAILABLE)) null
                else CorePhonePlanning.experienceEvidence(activity, session, criteria)
            }, inScope = {
                planScope.get() && experienceScope.get() == epoch && inputRevision.get() == version
            })
        }
    }
}

@Composable
private fun ExecutionReceipt(receipt: Receipt, formatter: DateTimeFormatter, stopped: Boolean = false) {
    val status = if (receipt.orchestrated() && receipt.status() == Status.RUNNING) {
        Status.AWAITING_APPROVAL
    } else receipt.status()
    if (!stopped) {
        Text(stringResource(R.string.local_execution_version, receipt.version(), stringResource(executionStatus(status))))
    }
    if (receipt.orchestrated()) {
        for (operation in receipt.operations()) {
            val state = if (stopped && operation.state() == OperationState.RUNNING) {
                OperationState.FAILED
            } else if (stopped && operation.state() == OperationState.READY) {
                OperationState.PENDING
            } else operation.state()
            Text(stringResource(R.string.local_execution_operation_status, stringResource(executionCheck(operation.check())),
                stringResource(operationState(state))))
        }
        val evidence = receipt.operations().last().observation()
        if (evidence.source() != null) {
            Text(stringResource(R.string.local_execution_evidence_receipt,
                formatter.format(Instant.ofEpochMilli(evidence.receivedAtMs()))))
        }
    }
    val time = receipt.departure()
    if (time.source() != null) {
        Text(stringResource(R.string.local_execution_clock_receipt, time.value(),
            formatter.format(Instant.ofEpochMilli(time.receivedAtMs()))))
    }
    val battery = receipt.battery()
    if (battery.source() != null) {
        Text(stringResource(R.string.local_execution_battery_receipt, battery.value(),
            formatter.format(Instant.ofEpochMilli(battery.receivedAtMs()))))
    }
}

@Composable
private fun ExecutionFailure(failure: Failure, journalVerified: Boolean?) {
    Text(stringResource(recoveryReason(failure.reason())))
    failure.precedingReason()?.let { Text(stringResource(recoveryReason(it))) }
    failure.operation()?.let { check ->
        Text(stringResource(R.string.local_execution_stopped_at, stringResource(executionCheck(check))))
    }
    if (failure.outcomeUnknown()) Text(stringResource(R.string.local_execution_unknown_result))
    if (journalVerified == true) {
        Text(stringResource(R.string.local_execution_verified_history))
        return
    }
    Text(stringResource(when (failure.advice()) {
        Advice.START_NEW -> R.string.local_execution_recovery_new
        Advice.RESTORE_ACCESS -> R.string.local_execution_recovery_access
        Advice.REVIEW_PLAN -> R.string.local_execution_recovery_plan
        Advice.VERIFY_JOURNAL -> R.string.local_execution_verify_history_failed
        Advice.STOP -> R.string.local_execution_recovery_stop
    }))
}

private fun recoveryReason(reason: Reason): Int = when (reason) {
    Reason.CLOCK_UNAVAILABLE -> R.string.local_execution_clock_unavailable
    Reason.BATTERY_UNAVAILABLE -> R.string.local_execution_battery_unavailable
    Reason.ANDROID_ACCESS_LOST -> R.string.local_execution_no_access
    Reason.USER_CANCELLED -> R.string.local_execution_cancelled
    Reason.PLAN_CHANGED, Reason.SNAPSHOT_STALE -> R.string.local_execution_stale
    Reason.DEADLINE_CHANGED -> R.string.local_execution_deadline_blocked
    Reason.BATTERY_CHANGED -> R.string.local_execution_charge_blocked
    Reason.JOURNAL_STAGE_FAILED -> R.string.local_execution_journal_stage_failed
    Reason.JOURNAL_REPLACEMENT_UNCERTAIN, Reason.JOURNAL_READBACK_FAILED -> R.string.local_execution_journal_unavailable
    Reason.JOURNAL_UNREADABLE -> R.string.local_execution_journal_unreadable
    Reason.JOURNAL_CONFLICT -> R.string.local_execution_journal_conflict
    Reason.EVIDENCE_INVALID -> R.string.local_execution_evidence_invalid
    Reason.VALIDATION_UNAVAILABLE, Reason.UNSPECIFIED -> R.string.local_execution_recovery_unknown
}

private fun executionCheck(check: Check): Int = when (check) {
    Check.DEPARTURE_TIME -> R.string.local_execution_step_time
    Check.BATTERY -> R.string.local_execution_step_battery
    Check.VERIFY_LOCAL_EVIDENCE -> R.string.local_execution_step_evidence
}

private fun operationState(state: OperationState): Int = when (state) {
    OperationState.PENDING -> R.string.local_execution_operation_pending
    OperationState.READY -> R.string.local_execution_waiting
    OperationState.RUNNING -> R.string.local_execution_running
    OperationState.COMPLETED -> R.string.local_execution_operation_completed
    OperationState.FAILED -> R.string.local_execution_operation_failed
    OperationState.BLOCKED -> R.string.local_execution_operation_blocked
    OperationState.CANCELLED -> R.string.local_execution_cancelled
}

internal fun executionStatus(status: Status): Int = when (status) {
    Status.RUNNING -> R.string.local_execution_running
    Status.AWAITING_APPROVAL -> R.string.local_execution_waiting
    Status.CHECKS_PASSED -> R.string.local_execution_passed
    Status.CANCELLED -> R.string.local_execution_cancelled
    Status.STALE, Status.PLAN_CHANGED -> R.string.local_execution_stale
    Status.CLOCK_UNAVAILABLE -> R.string.local_execution_clock_unavailable
    Status.CHARGE_UNAVAILABLE -> R.string.local_execution_battery_unavailable
    Status.DEADLINE_BLOCKED -> R.string.local_execution_deadline_blocked
    Status.CHARGE_BLOCKED -> R.string.local_execution_charge_blocked
    Status.JOURNAL_UNAVAILABLE -> R.string.local_execution_journal_unavailable
    Status.INTERRUPTED -> R.string.local_execution_interrupted
    Status.BUSY -> R.string.local_execution_busy
    Status.ANDROID_UNAVAILABLE, Status.DISABLED, Status.NO_GRANT -> R.string.local_execution_no_access
}
