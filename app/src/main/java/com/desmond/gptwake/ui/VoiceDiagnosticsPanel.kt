package com.desmond.gptwake.ui

import androidx.annotation.StringRes
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.desmond.gptwake.R
import com.desmond.gptwake.VoiceDiagnostics.Capture
import com.desmond.gptwake.VoiceDiagnostics.Event
import com.desmond.gptwake.VoiceDiagnostics.Stage
import com.desmond.gptwake.VoiceDiagnostics.Timing
import com.desmond.gptwake.WakeService

@Composable
internal fun VoiceDiagnosticsEntry(russian: Boolean) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = true }) { Text(stringResource(R.string.voice_diag_title)) }
    if (open) {
        val ui by rememberVoiceDiagnostics()
        val context = LocalContext.current
        val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            if (uri != null) {
                val report = WakeService.controller()?.shadowReport()
                if (report != null) {
                    try {
                        context.contentResolver.openOutputStream(uri)?.use { it.write(report.toByteArray(Charsets.UTF_8)) }
                    } catch (_: java.io.IOException) {
                        android.widget.Toast.makeText(context, R.string.hybrid_shadow_export_error, android.widget.Toast.LENGTH_SHORT).show()
                    } catch (_: SecurityException) {
                        android.widget.Toast.makeText(context, R.string.hybrid_shadow_export_error, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        VoiceDiagnosticsPanel(
            ui = ui,
            russian = russian,
            onToggle = { WakeService.controller()?.setVoiceDiagnostics(it) },
            onReset = { WakeService.controller()?.resetVoiceDiagnostics() },
            onClose = { open = false },
            onMarkTrial = { WakeService.controller()?.markVoiceDiagnosticTrial() },
            onShadowToggle = { WakeService.controller()?.setHybridShadow(it) },
            onShadowExport = { export.launch("jarvis-${com.desmond.gptwake.BuildConfig.VERSION_NAME}-voice.json") },
        )
    }
}

@Composable
internal fun VoiceDiagnosticsPanel(
    ui: VoiceDiagnosticsUiState,
    russian: Boolean,
    onToggle: (Boolean) -> Unit,
    onReset: () -> Unit,
    onClose: () -> Unit,
    onMarkTrial: () -> Unit = {},
    onShadowToggle: (Boolean) -> Unit = {},
    onShadowExport: () -> Unit = {},
) {
    val snapshot = ui.snapshot
    var expanded by remember { mutableStateOf<Stage?>(null) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.voice_diag_title)) },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.voice_diag_close)) } },
        dismissButton = {
            TextButton(onClick = onReset, enabled = snapshot != null) {
                Text(stringResource(R.string.voice_diag_reset))
            }
        },
        text = {
            Column(
                Modifier.heightIn(max = 460.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Switch(
                        checked = snapshot != null,
                        onCheckedChange = onToggle,
                        enabled = ui.controllerAvailable,
                        modifier = Modifier.testTag("voiceDiagnosticsToggle"),
                    )
                    Text(stringResource(R.string.voice_diag_collection))
                }
                if (!ui.controllerAvailable) Text(stringResource(R.string.voice_diag_start_listening))
                Text(stringResource(R.string.voice_diag_capture, stringResource(captureLabel(ui.capture))))
                if (ui.microphoneFault.isNotEmpty()) Text(stringResource(R.string.voice_diag_mic_fault, ui.microphoneFault))
                if (snapshot == null) {
                    Text(stringResource(R.string.voice_diag_off))
                } else {
                    if (russian) {
                        val shadow = ui.shadow
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Switch(
                                checked = shadow?.enabled() == true,
                                onCheckedChange = onShadowToggle,
                                enabled = ui.controllerAvailable,
                                modifier = Modifier.testTag("hybridShadowToggle"),
                            )
                            Text(stringResource(R.string.hybrid_shadow_title))
                        }
                        if (shadow?.unavailable() == true) Text(stringResource(R.string.hybrid_shadow_unavailable))
                        if (shadow?.enabled() == true) {
                            Text(stringResource(R.string.hybrid_shadow_counts,
                                shadow.comparisons(), shadow.disagreements(), shadow.dispatches()))
                        }
                        TextButton(onClick = onMarkTrial, enabled = !snapshot.trialActive()) {
                            Text(stringResource(if (snapshot.trialActive()) R.string.voice_diag_trial_active
                                                else R.string.voice_diag_trial_start))
                        }
                    }
                    TextButton(onClick = onShadowExport) { Text(stringResource(R.string.hybrid_shadow_export)) }
                    for (stage in Stage.values()) {
                        val applicable = russian || stage in listOf(Stage.MIC, Stage.SOUND, Stage.REACQUIRE)
                        val event = snapshot.last(stage)
                        val status = when {
                            !applicable -> stringResource(R.string.voice_diag_not_applicable)
                            event == null && stage == Stage.VAD -> stringResource(R.string.voice_diag_no_segment)
                            event == null -> stringResource(R.string.voice_diag_no_event)
                            else -> stringResource(
                                R.string.voice_diag_count,
                                stringResource(eventLabel(event)),
                                snapshot.count(event),
                            )
                        }
                        TextButton(onClick = { expanded = if (expanded == stage) null else stage }, enabled = applicable) {
                            Text(stringResource(R.string.voice_diag_summary, stringResource(stageLabel(stage)), status))
                        }
                        if (applicable && expanded == stage) {
                            if (stage == Stage.INBOX) {
                                Text(when (ui.vocabulary) {
                                    -2 -> stringResource(R.string.voice_diag_vocab_error)
                                    -1 -> stringResource(R.string.voice_diag_vocab_pending)
                                    else -> stringResource(R.string.voice_diag_vocab, ui.vocabulary)
                                })
                            }
                            for (timing in Timing.values()) {
                                val samples = snapshot.timingCount(timing)
                                if (timing.stage() != stage || samples == 0L) continue
                                val p50 = bucketLabel(snapshot.timingUpperMs(timing, 50))
                                val p95 = bucketLabel(snapshot.timingUpperMs(timing, 95))
                                Text(stringResource(R.string.voice_diag_histogram,
                                    stringResource(timingLabel(timing)), p50, p95, samples))
                            }
                            for (entry in Event.values()) {
                                val relevant = entry.stage() == stage ||
                                    (stage == Stage.ASR && entry == Event.VAD_BUSY)
                                if (!relevant || snapshot.count(entry) == 0L) continue
                                val label = stringResource(eventLabel(entry))
                                val count = snapshot.count(entry)
                                val elapsed = snapshot.durationMs(entry)
                                Text(if (elapsed < 0) stringResource(R.string.voice_diag_count, label, count)
                                     else stringResource(R.string.voice_diag_timed, label, count, elapsed))
                            }
                        }
                    }
                }
            }
        },
    )
}

@StringRes
private fun stageLabel(stage: Stage): Int = when (stage) {
    Stage.MIC -> R.string.voice_diag_mic
    Stage.VAD -> R.string.voice_diag_vad
    Stage.ASR -> R.string.voice_diag_asr
    Stage.GATE -> R.string.voice_diag_gate
    Stage.INBOX -> R.string.voice_diag_inbox
    Stage.SOUND -> R.string.voice_diag_sound
    Stage.REACQUIRE -> R.string.voice_diag_reacquire
}

@StringRes
private fun captureLabel(capture: Capture): Int = when (capture) {
    Capture.UNKNOWN -> R.string.voice_diag_capture_unknown
    Capture.ABSENT -> R.string.voice_diag_capture_absent
    Capture.SILENCED -> R.string.voice_diag_capture_silenced
    Capture.LIVE -> R.string.voice_diag_capture_live
}

@StringRes
private fun eventLabel(event: Event): Int = when (event) {
    Event.MIC_START -> R.string.voice_diag_mic_start
    Event.MIC_FIRST_FRAME -> R.string.voice_diag_mic_first_frame
    Event.MIC_MIN_BUFFER -> R.string.voice_diag_mic_min_buffer
    Event.MIC_INIT_ERROR -> R.string.voice_diag_mic_init_error
    Event.MIC_START_ERROR -> R.string.voice_diag_mic_start_error
    Event.MIC_READ_ERROR -> R.string.voice_diag_mic_read_error
    Event.MIC_PERMISSION -> R.string.voice_diag_mic_permission
    Event.MIC_ERROR -> R.string.voice_diag_mic_error
    Event.MIC_STOP -> R.string.voice_diag_mic_stop
    Event.MIC_STALE_CALLBACK -> R.string.voice_diag_mic_stale_callback
    Event.MIC_RECOVERY_ATTEMPT -> R.string.voice_diag_mic_retry
    Event.VAD_ACCEPTED -> R.string.voice_diag_vad_accepted
    Event.VAD_SHORT -> R.string.voice_diag_vad_short
    Event.VAD_LONG -> R.string.voice_diag_vad_long
    Event.VAD_BUSY -> R.string.voice_diag_vad_busy
    Event.TRIAL_MARKED -> R.string.voice_diag_trial_marked
    Event.TRIAL_NO_SEGMENT -> R.string.voice_diag_trial_no_segment
    Event.TRIAL_ONE_SEGMENT -> R.string.voice_diag_trial_one_segment
    Event.TRIAL_MULTIPLE_SEGMENTS -> R.string.voice_diag_trial_multiple_segments
    Event.VAD_ERROR -> R.string.voice_diag_vad_error
    Event.ASR_SUBMITTED -> R.string.voice_diag_asr_submitted
    Event.ASR_RUNNING -> R.string.voice_diag_asr_running
    Event.ASR_DONE -> R.string.voice_diag_asr_done
    Event.ASR_ERROR -> R.string.voice_diag_asr_error
    Event.ASR_STALE -> R.string.voice_diag_asr_stale
    Event.FREE_START -> R.string.voice_diag_free_start
    Event.FREE_EMPTY -> R.string.voice_diag_free_empty
    Event.FREE_TEXT -> R.string.voice_diag_free_text
    Event.FREE_ERROR -> R.string.voice_diag_free_error
    Event.GRAMMAR_START -> R.string.voice_diag_grammar_start
    Event.GRAMMAR_EMPTY -> R.string.voice_diag_grammar_empty
    Event.GRAMMAR_TEXT -> R.string.voice_diag_grammar_text
    Event.GRAMMAR_ERROR -> R.string.voice_diag_grammar_error
    Event.GATE_CANDIDATE -> R.string.voice_diag_gate_candidate
    Event.GATE_MATCH -> R.string.voice_diag_gate_match
    Event.GATE_MISMATCH -> R.string.voice_diag_gate_mismatch
    Event.GATE_NO_RULE -> R.string.voice_diag_gate_no_rule
    Event.HIT_IGNORED -> R.string.voice_diag_hit_ignored
    Event.HIT_REPEAT -> R.string.voice_diag_hit_repeat
    Event.HIT_STANDBY -> R.string.voice_diag_hit_standby
    Event.HIT_EVAL -> R.string.voice_diag_hit_eval
    Event.HIT_CALL -> R.string.voice_diag_hit_call
    Event.HIT_ACCEPTED -> R.string.voice_diag_hit_accepted
    Event.INBOX_EXACT -> R.string.voice_diag_inbox_exact
    Event.INBOX_FALLBACK -> R.string.voice_diag_inbox_fallback
    Event.INBOX_REJECTED -> R.string.voice_diag_inbox_rejected
    Event.INBOX_PHRASE_UNAVAILABLE -> R.string.voice_diag_inbox_phrase_unavailable
    Event.INBOX_CONFLICT -> R.string.voice_diag_inbox_conflict
    Event.INBOX_DISPATCH -> R.string.voice_diag_inbox_dispatch
    Event.INBOX_ALLOWED -> R.string.voice_diag_inbox_allowed
    Event.INBOX_DISABLED -> R.string.voice_diag_inbox_disabled
    Event.INBOX_LOCKED -> R.string.voice_diag_inbox_locked
    Event.INBOX_SERVICE -> R.string.voice_diag_inbox_service
    Event.INBOX_CONTROLLER -> R.string.voice_diag_inbox_controller
    Event.INBOX_TDLIB -> R.string.voice_diag_inbox_tdlib
    Event.INBOX_SYNC -> R.string.voice_diag_inbox_sync
    Event.INBOX_PARTIAL -> R.string.voice_diag_inbox_partial
    Event.INBOX_READY -> R.string.voice_diag_inbox_ready
    Event.SOUND_INBOX -> R.string.voice_diag_sound_inbox
    Event.SOUND_NEURAL -> R.string.voice_diag_sound_neural
    Event.SOUND_CLIP -> R.string.voice_diag_sound_clip
    Event.SOUND_ARRIVAL_CLIP -> R.string.voice_diag_sound_arrival
    Event.SOUND_DISABLED -> R.string.voice_diag_sound_disabled
    Event.SOUND_SILENT -> R.string.voice_diag_sound_silent
    Event.SOUND_UNAVAILABLE -> R.string.voice_diag_sound_unavailable
    Event.SOUND_RENDER_ERROR -> R.string.voice_diag_sound_render_error
    Event.SOUND_RENDER_TIMEOUT -> R.string.voice_diag_sound_render_timeout
    Event.SOUND_RENDERED -> R.string.voice_diag_sound_rendered
    Event.SOUND_ASSET_ERROR -> R.string.voice_diag_sound_asset_error
    Event.SOUND_FOCUS_DENIED -> R.string.voice_diag_sound_focus_denied
    Event.SOUND_FOCUS_LOST -> R.string.voice_diag_sound_focus_lost
    Event.SOUND_TRACK_INIT -> R.string.voice_diag_sound_track_init
    Event.SOUND_TRACK_WRITE -> R.string.voice_diag_sound_track_write
    Event.SOUND_STARTED -> R.string.voice_diag_sound_started
    Event.SOUND_DONE -> R.string.voice_diag_sound_done
    Event.SOUND_INTERRUPTED -> R.string.voice_diag_sound_interrupted
    Event.SOUND_REPORT_CHANGED -> R.string.voice_diag_sound_report_changed
    Event.SOUND_TIMEOUT -> R.string.voice_diag_sound_timeout
    Event.SOUND_ERROR -> R.string.voice_diag_sound_error
    Event.SOUND_UNKNOWN -> R.string.voice_diag_sound_unknown
    Event.MIC_RELEASED -> R.string.voice_diag_mic_released
    Event.MIC_RELEASE_PENDING -> R.string.voice_diag_mic_release_pending
    Event.RETURN_START -> R.string.voice_diag_return_start
    Event.RETURN_WAIT_CALL -> R.string.voice_diag_return_wait_call
    Event.RETURN_OK -> R.string.voice_diag_return_ok
    Event.RETURN_CAPTURE_ERROR -> R.string.voice_diag_return_capture_error
    Event.RETURN_TIMEOUT -> R.string.voice_diag_return_timeout
    Event.RETURN_CANCELLED -> R.string.voice_diag_return_cancelled
}

@Composable
private fun bucketLabel(upper: Int): String =
    if (upper == -2) stringResource(R.string.voice_diag_bucket_overflow)
    else stringResource(R.string.voice_diag_bucket, upper)

@StringRes
private fun timingLabel(timing: Timing): Int = when (timing) {
    Timing.VAD_END_ESTIMATE -> R.string.voice_diag_timing_vad_end_estimate
    Timing.VAD_SEGMENT_LENGTH -> R.string.voice_diag_segment_length
    Timing.ASR_QUEUE -> R.string.voice_diag_timing_asr_queue
    Timing.ASR_RESULT -> R.string.voice_diag_timing_asr_result
    Timing.CONTROLLER_QUEUE -> R.string.voice_diag_timing_controller_queue
    Timing.SOUND_START -> R.string.voice_diag_timing_sound_start
    Timing.TTS_RENDER -> R.string.voice_diag_tts_render
    Timing.SOUND_PLAYBACK -> R.string.voice_diag_sound_playback
    Timing.MIC_RETURN -> R.string.voice_diag_timing_mic_return
}
