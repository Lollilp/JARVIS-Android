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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.desmond.gptwake.CoreGoalSession
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.LocalExecutionEngine
import com.desmond.gptwake.LocalExecutionEngine.Offer
import com.desmond.gptwake.LocalExecutionEngine.Receipt
import com.desmond.gptwake.LocalExecutionEngine.Status
import com.desmond.gptwake.R
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.UUID

@Composable
internal fun LocalPreDepartureCheck(activity: Activity, session: CoreGoalSession, reviewing: Boolean) {
    val engine = remember(activity) {
        try {
            CorePhonePlanning.localExecution(activity)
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
    var status by remember { mutableStateOf<Status?>(null) }
    var history by remember { mutableStateOf<List<Receipt>>(emptyList()) }
    var monitored by remember { mutableStateOf(false) }
    var showHistory by remember { mutableStateOf(false) }

    fun refresh() {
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

    fun stop(hideHistory: Boolean = false) {
        val stopping = offer != null || run != null
        val outcome = engine.cancel()
        offer = null
        run = null
        if (stopping) status = outcome.status()
        if (hideHistory) {
            showHistory = false
            history = emptyList()
        } else if (stopping && showHistory) {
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
        onDispose { stop() }
    }

    LaunchedEffect(run) {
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
        if (offer == null && run == null) {
            OutlinedButton(onClick = { offer = engine.propose(session) }) {
                Text(stringResource(R.string.local_execution_open))
            }
        }
        offer?.let { offered ->
            Text(stringResource(R.string.local_execution_scope))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    val result = engine.confirm(offered)
                    if (result.status() == Status.RUNNING) run = result.sessionId()
                    status = result.status()
                    offer = null
                }) { Text(stringResource(R.string.local_execution_confirm)) }
                OutlinedButton(onClick = { stop() }) { Text(stringResource(R.string.local_execution_cancel)) }
            }
        }
    }
    if (run != null) {
        OutlinedButton(onClick = { stop() }) { Text(stringResource(R.string.local_execution_cancel)) }
    }
    status?.let { Text(stringResource(executionStatus(it))) }
    if (monitored) {
        OutlinedButton(onClick = {
            showHistory = !showHistory
            if (showHistory) refresh()
        }) {
            Text(stringResource(if (showHistory) R.string.local_execution_history_close else R.string.local_execution_history))
        }
    }
    if (showHistory) {
        if (history.isEmpty() && status != Status.JOURNAL_UNAVAILABLE) {
            Text(stringResource(R.string.local_execution_history_empty))
        }
        val formatter = remember {
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT).withZone(ZoneId.systemDefault())
        }
        history.asReversed().forEach { receipt ->
            Text(stringResource(R.string.local_execution_version, receipt.version(), stringResource(executionStatus(receipt.status()))))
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
    }
}

private fun executionStatus(status: Status): Int = when (status) {
    Status.RUNNING -> R.string.local_execution_running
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
