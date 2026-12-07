package com.desmond.gptwake.ui

import android.app.Activity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.desmond.gptwake.CoreAddressMemory
import com.desmond.gptwake.CoreAddressMemory.Change
import com.desmond.gptwake.CoreAddressMemory.Form
import com.desmond.gptwake.CoreAddressMemory.State
import com.desmond.gptwake.R

@Composable
internal fun AddressMemoryCard(activity: Activity) {
    var snapshot by remember(activity) { mutableStateOf<CoreAddressMemory.Snapshot?>(null) }
    var selected by remember(activity) { mutableStateOf(Form.SIR) }
    var lastChange by remember(activity) { mutableStateOf<Change?>(null) }

    fun refresh() {
        val value = CoreAddressMemory.view(activity)
        snapshot = value
        selected = value.form() ?: Form.SIR
    }

    LifecycleResumeEffect(activity) {
        refresh()
        onPauseOrDispose {
            snapshot = null
            lastChange = null
        }
    }
    val current = snapshot ?: return
    val canChoose = current.state() != State.UNAVAILABLE
    val canClear = current.state() == State.SAVED || current.state() == State.INVALID

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.address_memory_title), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.address_memory_scope), style = MaterialTheme.typography.bodySmall)
            Text(
                when (current.state()) {
                    State.DEFAULT -> stringResource(R.string.address_memory_default)
                    State.SAVED -> stringResource(
                        R.string.address_memory_saved, stringResource(addressFormLabel(current.form())),
                    )
                    State.INVALID -> stringResource(R.string.address_memory_invalid)
                    State.UNAVAILABLE, null -> stringResource(R.string.address_memory_unavailable)
                },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (form in Form.values()) {
                    FilterChip(
                        selected = form == selected,
                        onClick = {
                            selected = form
                            lastChange = null
                        },
                        enabled = canChoose,
                        label = { Text(stringResource(addressFormLabel(form))) },
                    )
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        lastChange = CoreAddressMemory.save(activity, selected)
                        if (lastChange == Change.DONE) refresh()
                    },
                    enabled = canChoose && selected != current.form(),
                ) { Text(stringResource(R.string.address_memory_save)) }
                OutlinedButton(
                    onClick = {
                        lastChange = CoreAddressMemory.clear(activity)
                        if (lastChange == Change.DONE) refresh()
                    },
                    enabled = canClear,
                ) { Text(stringResource(R.string.address_memory_clear)) }
            }
            if (lastChange == Change.DENIED || lastChange == Change.FAILED) {
                val message = if (lastChange == Change.DENIED) R.string.address_memory_denied
                    else R.string.address_memory_failure
                Text(stringResource(message), color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

private fun addressFormLabel(form: Form): Int = when (form) {
    Form.SIR -> R.string.address_memory_sir
    Form.NEUTRAL -> R.string.address_memory_neutral
}
