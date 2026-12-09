package com.desmond.gptwake.ui

import android.app.Activity
import android.os.SystemClock
import android.view.ViewTreeObserver
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.CoreGoalMemory
import com.desmond.gptwake.CoreGoalMemory.Change
import com.desmond.gptwake.CoreGoalMemory.Snapshot
import com.desmond.gptwake.CoreGoalMemory.Status
import com.desmond.gptwake.CorePhonePlanning
import com.desmond.gptwake.R
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CONFIRMATION_MS = 60_000L

private data class MemoryConfirmation(val previous: Snapshot, val minimum: Int?, val openedAt: Long) {
    fun active(): Boolean = SystemClock.elapsedRealtime() - openedAt in 0 until CONFIRMATION_MS
}

@Composable
internal fun GoalBatteryPreference(
    activity: Activity,
    minimum: String,
    inputRevision: AtomicLong,
    onUse: (Int) -> Unit,
) {
    val view = LocalView.current
    val revision = inputRevision.get()
    var focusRevision by remember(view) { mutableIntStateOf(0) }
    val inScope = remember(view, revision, focusRevision) { AtomicBoolean(view.hasWindowFocus()) }
    DisposableEffect(view, inScope) {
        val observer = view.viewTreeObserver
        val listener = ViewTreeObserver.OnWindowFocusChangeListener { focused ->
            if (!focused) inScope.set(false)
            else if (!inScope.get()) focusRevision++
        }
        observer.addOnWindowFocusChangeListener(listener)
        onDispose {
            inScope.set(false)
            if (observer.isAlive) observer.removeOnWindowFocusChangeListener(listener)
        }
    }
    val stillCurrent = { inScope.get() && inputRevision.get() == revision }
    val scope = rememberCoroutineScope()
    var memory by remember(inScope) { mutableStateOf<CoreGoalMemory?>(null) }
    var snapshot by remember(inScope) { mutableStateOf<Snapshot?>(null) }
    var status by remember(inScope) { mutableStateOf<Status?>(null) }
    var approval by remember(inScope) { mutableStateOf<MemoryConfirmation?>(null) }
    var feedback by remember(inScope) { mutableStateOf<Change?>(null) }
    var busy by remember(inScope) { mutableStateOf(false) }
    var skipped by remember(inScope) { mutableStateOf(false) }

    LaunchedEffect(activity, inScope) {
        val store = CoreGoalMemory.open(activity, stillCurrent)
        val found = withContext(Dispatchers.IO) { store?.read() }
        if (!stillCurrent()) return@LaunchedEffect
        memory = store
        snapshot = found
        status = store?.status(found) ?: Status.UNAVAILABLE
    }
    LaunchedEffect(memory, snapshot, status) {
        val current = snapshot ?: return@LaunchedEffect
        while (status == Status.CURRENT && stillCurrent()) {
            delay(1000)
            status = memory?.status(current)
        }
    }
    LaunchedEffect(approval) {
        val pending = approval ?: return@LaunchedEffect
        delay(CONFIRMATION_MS)
        if (approval === pending) approval = null
    }

    if (status == Status.UNAVAILABLE && feedback != Change.UNAVAILABLE) {
        Text(stringResource(R.string.goal_memory_unavailable))
    }
    feedback?.let {
        Text(stringResource(when (it) {
            Change.SAVED -> R.string.goal_memory_saved
            Change.DELETED -> R.string.goal_memory_deleted
            Change.UNCHANGED -> R.string.goal_memory_unchanged
            Change.CONFLICT, Change.DENIED -> R.string.goal_memory_changed
            Change.UNAVAILABLE -> R.string.goal_memory_unavailable
        }))
    }
    val store = memory ?: return
    val entry = snapshot ?: return
    val currentStatus = status ?: return
    val typed = CoreGoalMemory.parseMinimum(minimum)
    val pending = approval
    if (pending != null) {
        val old = pending.previous.minimum()
        Text(when {
            pending.minimum == null -> stringResource(R.string.goal_memory_confirm_delete, old)
            pending.minimum == old -> stringResource(R.string.goal_memory_confirm_save, old)
            old >= 0 -> stringResource(R.string.goal_memory_confirm_replace, old, pending.minimum)
            else -> stringResource(R.string.goal_memory_confirm_save, pending.minimum)
        })
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = {
                if (approval !== pending) return@OutlinedButton
                approval = null
                if (!pending.active() || !stillCurrent() || !CorePhonePlanning.goalSessionAvailable(activity)) {
                    return@OutlinedButton
                }
                busy = true
                scope.launch {
                    val (result, latest) = withContext(Dispatchers.IO) {
                        val result = store.change(pending.previous, pending.minimum) {
                            stillCurrent() && pending.active()
                        }
                        result to store.read()
                    }
                    if (!stillCurrent()) return@launch
                    snapshot = latest
                    status = store.status(latest)
                    feedback = result
                    busy = false
                }
            }) { Text(stringResource(R.string.goal_memory_confirm)) }
            OutlinedButton(onClick = { approval = null }) {
                Text(stringResource(R.string.goal_memory_cancel))
            }
        }
        return
    }
    if (currentStatus == Status.CURRENT && (minimum.isNotEmpty() || !skipped)) {
        Text(stringResource(R.string.goal_memory_value, entry.minimum()))
    } else if (currentStatus == Status.STALE) {
        Text(stringResource(R.string.goal_memory_stale, entry.minimum()))
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (currentStatus == Status.CURRENT && minimum.isEmpty() && !skipped) {
            OutlinedButton(enabled = !busy, onClick = {
                if (busy || !stillCurrent() || !CorePhonePlanning.goalSessionAvailable(activity)) {
                    return@OutlinedButton
                }
                busy = true
                scope.launch {
                    val (canUse, latest) = withContext(Dispatchers.IO) {
                        if (store.canUse(entry, minimum, stillCurrent)) true to entry else false to store.read()
                    }
                    if (!stillCurrent()) return@launch
                    busy = false
                    if (canUse && store.status(entry) == Status.CURRENT) onUse(entry.minimum())
                    else {
                        snapshot = latest
                        status = store.status(latest)
                        feedback = Change.CONFLICT
                    }
                }
            }) { Text(stringResource(R.string.goal_memory_use)) }
            OutlinedButton(onClick = { skipped = true }, enabled = !busy) {
                Text(stringResource(R.string.goal_memory_manual))
            }
        }
        if (typed != null && (typed != entry.minimum() || currentStatus == Status.STALE)) {
            OutlinedButton(enabled = !busy, onClick = {
                approval = MemoryConfirmation(entry, typed, SystemClock.elapsedRealtime())
            }) { Text(stringResource(R.string.goal_memory_remember)) }
        }
        if (entry.minimum() >= 0) {
            OutlinedButton(enabled = !busy, onClick = {
                approval = MemoryConfirmation(entry, null, SystemClock.elapsedRealtime())
            }) { Text(stringResource(R.string.goal_memory_forget)) }
        }
    }
}
