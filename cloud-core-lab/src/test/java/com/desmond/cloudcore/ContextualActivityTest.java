package com.desmond.cloudcore;

import static com.desmond.cloudcore.ContextualDialogue.End.*;
import static com.desmond.cloudcore.ContextualDialogue.Event.*;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

import android.Manifest;
import android.app.AlertDialog;
import android.os.Looper;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.Spinner;
import android.widget.TextView;
import java.time.Duration;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowAudioRecord;
import org.robolectric.shadows.ShadowAlertDialog;
import org.robolectric.util.ReflectionHelpers;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class ContextualActivityTest {
    public static class TestLabActivity extends CloudLabActivity {
        volatile String decoded;
        volatile CountDownLatch decoding;
        volatile CountDownLatch resumeAsr;
        volatile byte[] localPcm;
        volatile int reviewCalls;
        volatile boolean locked;
        volatile TrialRunner.Error verificationFailure;
        volatile CountDownLatch reviewStarted;
        volatile CountDownLatch releaseReview;
        volatile CountDownLatch dualDecodeEntered;
        volatile CountDownLatch releaseDualDecode;
        volatile CountDownLatch adaptiveDecodeEntered;
        volatile CountDownLatch releaseAdaptiveDecode;
        volatile boolean adaptiveFailure;
        volatile boolean systemLowMemory;
        volatile int adaptiveOpened, adaptiveClosed, localCalls;

        @Override boolean lowMemory(android.content.Context context) {
            return systemLowMemory;
        }

        @Override boolean screenAvailable() { return !locked; }

        @Override CloudVerification.Transport reviewTransport(CloudClient client) {
            return (pcm, request, timeoutMs, stopped) -> {
                reviewCalls++;
                assertTrue(timeoutMs > 0 && timeoutMs <= ContextualDialogue.TTL_MS);
                if (verificationFailure != null) throw new TrialRunner.CloudFailure(verificationFailure);
                byte[] captured = new byte[pcm.length];
                pcm.copyChunk(0, captured);
                assertArrayEquals(localPcm, captured);
                if (releaseReview != null) {
                    reviewStarted.countDown();
                    try {
                        if (!releaseReview.await(10, TimeUnit.SECONDS)) throw new TrialRunner.CloudFailure(TrialRunner.Error.TIMEOUT);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new TrialRunner.CloudFailure(TrialRunner.Error.OFFLINE);
                    }
                }
                return new CloudVerification.Reply(CloudVerification.VERSION, request.id(),
                        new TrialRunner.CloudReply("джарвис сообщения", false, 50, 90, 0, false, 0));
            };
        }

        @Override DualAsr.Session openComparisonEngine(DualAsr.Engine engine, BooleanSupplier stopped) {
            return new DualAsr.Session() {
                @Override public String decode(PcmClip pcm, BooleanSupplier cancelled) throws Exception {
                    if (releaseDualDecode != null) {
                        dualDecodeEntered.countDown();
                        if (!releaseDualDecode.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test ASR stalled");
                    }
                    return engine == DualAsr.Engine.VOSK ? "джарвис сообщения" : "джарвис без сообщений";
                }
                @Override public void close() {}
            };
        }

        @Override DualAsr.Session openAdaptiveZipformer(BooleanSupplier stopped) {
            assertEquals(adaptiveOpened, adaptiveClosed);
            adaptiveOpened++;
            return new DualAsr.Session() {
                @Override public String decode(PcmClip pcm, BooleanSupplier cancelled) throws Exception {
                    if (releaseAdaptiveDecode != null) {
                        adaptiveDecodeEntered.countDown();
                        if (!releaseAdaptiveDecode.await(10, TimeUnit.SECONDS)) {
                            throw new IllegalStateException("Adaptive test ASR stalled");
                        }
                    }
                    if (adaptiveFailure) throw new java.io.IOException("Simulated native decoder failure");
                    return decoded;
                }

                @Override public void close() { adaptiveClosed++; }
            };
        }

        @Override String recognizeLocal(PcmClip clip, BooleanSupplier cancelled) throws Exception {
            localCalls++;
            assertTrue(clip.length >= PcmClip.MIN_BYTES);
            localPcm = new byte[clip.length];
            clip.copyChunk(0, localPcm);
            String result = decoded;
            var resume = resumeAsr;
            if (resume != null) {
                decoding.countDown();
                if (!resume.await(10, TimeUnit.SECONDS)) throw new IllegalStateException("Test decoder stalled");
            }
            return result;
        }
    }

    private ActivityController<TestLabActivity> controller;
    private TestLabActivity activity;

    @Before public void setup() throws Exception {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO);
        ShadowAudioRecord.setSource(new ShadowAudioRecord.AudioRecordSource() {
            @Override public int readInShortArray(short[] data, int offset, int size, boolean blocking) {
                Arrays.fill(data, offset, offset + size, (short) 1200);
                LockSupport.parkNanos(1_000_000);
                return size;
            }
        });
        controller = Robolectric.buildActivity(TestLabActivity.class).setup();
        activity = controller.get();
        ReflectionHelpers.setField(activity, "intentEngine", ContextualDialogueTest.activeV7());
        CheckBox optIn = field("useContext");
        assertFalse(optIn.isChecked());
        optIn.setChecked(true);
    }

    @After public void close() {
        if (activity != null && activity.resumeAsr != null) activity.resumeAsr.countDown();
        if (activity != null && activity.releaseReview != null) activity.releaseReview.countDown();
        if (activity != null && activity.releaseDualDecode != null) activity.releaseDualDecode.countDown();
        if (activity != null && activity.releaseAdaptiveDecode != null) activity.releaseAdaptiveDecode.countDown();
        if (controller != null) controller.close();
        ShadowAudioRecord.clearSource();
    }

    @Test public void captureAndDecoderUseTheActualWordsAcrossCategoryChangesAndShowTheCountdown() throws Exception {
        var wrongQuestionLabel = LabScore.Scenario.CONTEXT_UNKNOWN;
        speak(wrongQuestionLabel, LabScore.Scenario.CONTEXT_TIME_DATE.reference);
        assertEquals(OPENED, result().event());
        TextView status = field("dialogueStatus");
        assertTrue(status.getText().toString().contains("20 с"));
        advance(1_000);
        assertTrue(status.getText().toString().contains("19 с"));
        var wrongReplyLabel = LabScore.Scenario.CONTEXT_SELECT_BATTERY;
        speak(wrongReplyLabel, LabScore.Scenario.CONTEXT_SELECT_DATE.reference);
        assertEquals(ContextualDialogue.Event.RESOLVED, result().event());
        assertEquals("SHOW_DATE", result().decision().intent().id());
        assertEquals(1, stats(wrongReplyLabel).contextual.intentTrials);
        assertEquals(0, stats(wrongReplyLabel).contextual.intentCorrect);
        var trace = dialogue().trace();
        assertEquals(1L, trace.endings().get(ContextualDialogue.End.RESOLVED).longValue());
        assertEquals(1, trace.events().stream().map(ContextualDialogue.Entry::sessionId).distinct().count());
        assertTrue(trace.events().stream().anyMatch(event -> event.phase() == ContextualDialogue.Phase.CAPTURE_READY));
        assertTrue(trace.events().stream().anyMatch(event -> event.phase() == ContextualDialogue.Phase.ASR_STARTED));
        assertTrue(trace.events().stream().anyMatch(event -> event.phase() == ContextualDialogue.Phase.RESULTS));
    }

    @Test public void lateAsrWithinGraceIsAcceptedAndAnUnstartedReplyExpires() throws Exception {
        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        advance(19_000);
        var date = LabScore.Scenario.CONTEXT_SELECT_DATE;
        record(date);
        startDecoding(date.reference, true);
        advance(1_001);
        TextView status = field("dialogueStatus");
        assertTrue(status.getText().toString().startsWith("Завершите начатый ответ"));
        releaseDecoder();
        assertEquals(ContextualDialogue.Event.RESOLVED, result().event());
        assertEquals(1, stats(date).contextual.intentCorrect);

        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        advance(20_000);
        assertEquals("Время уточнения истекло.", status.getText().toString());
        speak(LabScore.Scenario.CONTEXT_EXPIRED_REPLY);
        assertEquals(NO_PENDING_REPLY, result().event());
        assertEquals(TIMEOUT, result().priorEnd());
        assertEquals(1, stats(LabScore.Scenario.CONTEXT_EXPIRED_REPLY).contextual.timeoutCorrect);
    }

    @Test public void spokenCancellationAndManualResetHaveDifferentProof() throws Exception {
        speak(LabScore.Scenario.CONTEXT_CANCEL);
        assertEquals(NO_PENDING_REPLY, result().event());
        assertEquals(0, stats(LabScore.Scenario.CONTEXT_CANCEL).contextual.cancelCorrect);
        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        speak(LabScore.Scenario.CONTEXT_CANCEL);
        assertEquals(ContextualDialogue.Event.CANCELLED, result().event());
        assertEquals(1, stats(LabScore.Scenario.CONTEXT_CANCEL).contextual.cancelCorrect);

        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        click("cancelDialogue");
        speak(LabScore.Scenario.CONTEXT_NO_PENDING);
        assertEquals(MANUAL_RESET, result().priorEnd());
        assertEquals(1, stats(LabScore.Scenario.CONTEXT_NO_PENDING).contextual.afterResetCorrect);
        speak(LabScore.Scenario.CONTEXT_NO_PENDING);
        assertNull(result().priorEnd());
        assertEquals(1, stats(LabScore.Scenario.CONTEXT_NO_PENDING).contextual.afterResetCorrect);
    }

    @Test public void aQueuedResultAfterForegroundResetCannotReopenOrResolveTheDialogue() throws Exception {
        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        record(LabScore.Scenario.CONTEXT_SELECT_DATE);
        startDecoding(LabScore.Scenario.CONTEXT_DEVICE.reference, true);
        click("cancelDialogue");
        releaseDecoder();
        assertEquals(STALE_REPLY, result().event());
        assertEquals(IntentEngine.Disposition.REJECT, result().decision().disposition());
        assertEquals(1, dialogue().trace().endings().get(MANUAL_RESET).longValue());
        assertEquals(1, dialogue().trace().events().stream()
                .filter(event -> event.phase() == ContextualDialogue.Phase.OPENED).count());
    }

    @Test public void backgroundDropsOldAsrAndModeSwitchEndsAnyNewDialogue() throws Exception {
        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        var date = LabScore.Scenario.CONTEXT_SELECT_DATE;
        record(date);
        startDecoding(date.reference, true);
        controller.pause();
        releaseDecoder();
        assertNull(result());
        assertNull(stats(date));
        assertEquals(1, dialogue().trace().endings().get(BACKGROUND).longValue());
        controller.resume();
        speak(LabScore.Scenario.CONTEXT_NO_PENDING);
        assertEquals(BACKGROUND, result().priorEnd());

        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        Spinner mode = field("mode");
        mode.setSelection(CloudVerification.Mode.CLOUD_VERIFICATION.ordinal());
        idle();
        mode.setSelection(CloudVerification.Mode.LOCAL_ONLY.ordinal());
        idle();
        speak(LabScore.Scenario.CONTEXT_NO_PENDING);
        assertEquals(MODE_CHANGED, result().priorEnd());
        assertEquals(2, stats(LabScore.Scenario.CONTEXT_NO_PENDING).contextual.afterResetCorrect);
    }

    @Test public void hybridRejectsABoundAsrResultAtTheHardDeadline() throws Exception {
        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        assertEquals(HybridIntelligenceRouter.Disposition.CLARIFICATION_REQUIRED, hybrid().disposition());
        advance(19_000);
        var late = LabScore.Scenario.CONTEXT_HARD_DEADLINE;
        record(late);
        startDecoding(late.reference, true);
        advance(6_000);
        releaseDecoder();
        assertEquals(STALE_REPLY, result().event());
        assertEquals(TIMEOUT, result().priorEnd());
        assertEquals(HybridIntelligenceRouter.Disposition.REJECT, hybrid().disposition());
        assertEquals(HybridIntelligenceRouter.Reason.CONTEXT_REFUSED, hybrid().reason());
        assertEquals(1, stats(late).contextual.timeoutCorrect);
        assertEquals(25_000, dialogue().trace().events().stream()
                .filter(event -> event.end() == TIMEOUT).findFirst().orElseThrow().offsetMs());
    }

    @Test public void optionalCloudRequiresASecondExplicitActionAndReusesTheExactPcm() throws Exception {
        assertEquals(CloudVerification.Mode.LOCAL_ONLY.ordinal(), ((Spinner) field("mode")).getSelectedItemPosition());
        configureReview();
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        assertEquals(HybridIntelligenceRouter.Disposition.NEEDS_CLOUD, hybrid().disposition());
        assertEquals(0, activity.reviewCalls);
        click("reviewCloud");
        assertEquals(0, activity.reviewCalls);
        AlertDialog confirmation = ShadowAlertDialog.getLatestAlertDialog();
        assertTrue(confirmation.getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        await(() -> field("active") == null);
        assertEquals(1, activity.reviewCalls);
        assertEquals(HybridIntelligenceRouter.Reason.CLOUD_CONFIRMED, hybrid().reason());
        assertNull(field("reviewAudio"));
        assertEquals(1L, stats(LabScore.Scenario.SEMANTIC_INBOX).hybrid.cloud
                .get(HybridIntelligenceRouter.Disposition.ACCEPT).longValue());
    }

    @Test public void theCloudCandidateExpiresWithoutARequestAndCannotBeReused() throws Exception {
        configureReview();
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        assertNotNull(field("reviewAudio"));
        click("reviewCloud");
        AlertDialog confirmation = ShadowAlertDialog.getLatestAlertDialog();
        advance(ContextualDialogue.TTL_MS);
        assertFalse(confirmation.isShowing());
        assertNull(field("reviewAudio"));
        assertEquals(0, activity.reviewCalls);
        Button cloud = field("reviewCloud");
        assertFalse(cloud.isEnabled());
    }

    @Test public void localDefaultNeverKeepsAPcmCopyAndEvenOptInDoesNotSendAGuardRejection() throws Exception {
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        assertEquals(HybridIntelligenceRouter.Reason.LOCAL_SEMANTIC, hybrid().reason());
        assertNull(field("reviewAudio"));
        assertEquals(0, activity.reviewCalls);
        click("clear");
        configureReview();
        speak(LabScore.Scenario.SEMANTIC_INBOX, "дарвис открой список сообщений");
        assertEquals(HybridIntelligenceRouter.Disposition.REJECT, hybrid().disposition());
        assertEquals(IntentEngine.Reason.NAME_REQUIRED, hybrid().detail());
        assertEquals(0, activity.reviewCalls);
        assertNull(field("reviewAudio"));
    }

    @Test public void leavingTheActivityInvalidatesAnInFlightCloudConfirmation() throws Exception {
        configureReview();
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        activity.reviewStarted = new CountDownLatch(1);
        activity.releaseReview = new CountDownLatch(1);
        click("reviewCloud");
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        idle();
        assertTrue(activity.reviewStarted.await(5, TimeUnit.SECONDS));
        controller.pause();
        activity.releaseReview.countDown();
        await(() -> field("active") == null);
        assertNull(hybrid());
        assertNull(field("reviewAudio"));
        assertTrue(stats(LabScore.Scenario.SEMANTIC_INBOX).hybrid.cloud.isEmpty());
        assertEquals(1, verificationEvents(CloudVerification.Event.CANCELLED));
        assertEquals(1, verificationEvents(CloudVerification.Event.LATE_RESPONSE));
    }

    @Test public void mockRunsOfflineAndOrdinaryLocalCommandsNeverOfferVerification() throws Exception {
        selectVerification(CloudVerification.Mode.CLOUD_MOCK);
        speak(LabScore.Scenario.INBOX);
        assertEquals(HybridIntelligenceRouter.Reason.LOCAL_MORPHOLOGY, hybrid().reason());
        assertEquals(0, verificationEvents(CloudVerification.Event.PROPOSED));
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        acceptVerification();
        await(() -> field("active") == null);
        assertEquals(HybridIntelligenceRouter.Disposition.NEEDS_CLOUD, hybrid().disposition());
        assertEquals(HybridIntelligenceRouter.Reason.CLOUD_MOCK, hybrid().reason());
        assertEquals(1, verificationEvents(CloudVerification.Event.MOCK_REQUEST));
        assertEquals(0, verificationEvents(CloudVerification.Event.REAL_REQUEST));
        assertEquals(0, activity.reviewCalls);
        assertNull(field("reviewAudio"));
    }

    @Test public void declineAndLockBeforeConsentNeverStartTransport() throws Exception {
        configureReview();
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        click("reviewCloud");
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_NEGATIVE).performClick());
        idle();
        assertEquals(1, verificationEvents(CloudVerification.Event.DECLINED));
        assertNull(field("reviewAudio"));
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        click("reviewCloud");
        activity.locked = true;
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        idle();
        assertEquals(0, activity.reviewCalls);
        assertEquals(1, verificationEvents(CloudVerification.Event.BLOCKED));
    }

    @Test public void lockDuringRequestDiscardsResponseAndRecordsLifecycle() throws Exception {
        startBlockedVerification();
        activity.locked = true;
        android.content.BroadcastReceiver screen = field("screenOff");
        screen.onReceive(activity, new android.content.Intent(android.content.Intent.ACTION_SCREEN_OFF));
        finishBlockedVerification();
        var v = (CloudVerification) field("verification");
        assertTrue(v.trace().events().stream().anyMatch(e -> e.cause() == CloudVerification.Cause.LOCKED));
        assertNull(hybrid());
        assertEquals(1, verificationEvents(CloudVerification.Event.LATE_RESPONSE));
    }

    @Test public void userCancellationAndResetDuringRequestRetainOnlyTheLocalDecision() throws Exception {
        startBlockedVerification();
        click("cancelVerification");
        finishBlockedVerification();
        assertEquals(1, verificationEvents(CloudVerification.Event.CANCELLED));
        assertEquals(1, verificationEvents(CloudVerification.Event.LATE_RESPONSE));
        assertEquals(HybridIntelligenceRouter.Reason.SEMANTIC_REVIEW, hybrid().reason());

        startBlockedVerification();
        click("clear");
        finishBlockedVerification();
        assertNull(hybrid());
        assertEquals(2, activity.reviewCalls);
        assertEquals(0, verificationEvents(CloudVerification.Event.REAL_REQUEST));
    }

    @Test public void expiredInFlightResponseDoesNotExtendTheLocalWindow() throws Exception {
        startBlockedVerification();
        advance(ContextualDialogue.TTL_MS);
        finishBlockedVerification();
        assertEquals(HybridIntelligenceRouter.Reason.SEMANTIC_REVIEW, hybrid().reason());
        assertEquals(1, verificationEvents(CloudVerification.Event.EXPIRED));
        assertEquals(1, verificationEvents(CloudVerification.Event.LATE_RESPONSE));
        assertEquals(0, verificationEvents(CloudVerification.Event.LOCAL_RECHECK_PASSED));
    }

    @Test public void networkAndBudgetErrorsDoNotRetryOrChangeLocalDecision() throws Exception {
        configureReview();
        for (var error : new TrialRunner.Error[]{TrialRunner.Error.TIMEOUT, TrialRunner.Error.OFFLINE, TrialRunner.Error.BUDGET}) {
            activity.verificationFailure = error;
            speak(LabScore.Scenario.SEMANTIC_INBOX);
            acceptVerification();
            await(() -> field("active") == null);
            assertEquals(HybridIntelligenceRouter.Reason.SEMANTIC_REVIEW, hybrid().reason());
        }
        assertEquals(3, activity.reviewCalls);
        assertEquals(3, verificationEvents(CloudVerification.Event.NETWORK_ERROR));
    }

    private void startBlockedVerification() throws Exception {
        configureReview();
        speak(LabScore.Scenario.SEMANTIC_INBOX);
        activity.reviewStarted = new CountDownLatch(1);
        activity.releaseReview = new CountDownLatch(1);
        acceptVerification();
        assertTrue(activity.reviewStarted.await(5, TimeUnit.SECONDS));
    }

    private void finishBlockedVerification() throws Exception {
        activity.releaseReview.countDown();
        await(() -> field("active") == null);
    }

    private void acceptVerification() {
        click("reviewCloud");
        assertTrue(ShadowAlertDialog.getLatestAlertDialog().getButton(AlertDialog.BUTTON_POSITIVE).performClick());
        idle();
    }

    private long verificationEvents(CloudVerification.Event event) {
        return ((CloudVerification) field("verification")).trace().counts().getOrDefault(event, 0L);
    }

    @Test public void pairedActivityRunExportsOneRecordingAndIndependentLaneDiagnostics() throws Exception {
        Spinner selection = field("voiceExperiment");
        selection.setSelection(VoiceExperiment.Selection.PCM.ordinal());
        idle();
        var scenario = LabScore.Scenario.NEGATION;
        speak(scenario, "Джарвис, сообщения");
        VoiceMetrics.Mic capture = field("micStats");
        assertEquals(1, capture.recordings);
        assertEquals(1, capture.signal.clips);
        assertTrue(dialogue().trace().events().isEmpty());
        assertEquals(0, activity.reviewCalls);
        EnumMap<LabScore.Scenario, TrialStats[]> table = field("stats");
        var lanes = table.get(scenario);
        var raw = lanes[VoiceExperiment.Lane.PAIRED_ORIGINAL.ordinal()];
        var padded = lanes[VoiceExperiment.Lane.EDGE_PADDED.ordinal()];
        assertEquals(1, raw.done);
        assertEquals(1, padded.pair.completed);
        assertEquals(1, padded.pair.wordErrorsTied);
        assertEquals(550, padded.signal.durationMs - raw.signal.durationMs);
        assertEquals(1, padded.hybrid.local.get(HybridIntelligenceRouter.Disposition.ACCEPT).longValue());
        TestSeries series = field("testSeries");
        var report = DiagnosticReport.create(table, series, 85, dialogue().trace(), capture, java.util.Map.of(), null);
        assertFalse(report.contains("Джарвис, сообщения"));
        assertFalse(report.contains("джарвис без сообщений"));
        var json = new org.json.JSONObject(report);
        assertEquals(1, json.getJSONObject("micCapture").getInt("recordings"));
        assertEquals(4, json.getJSONArray("rows").length());
        var last = json.getJSONArray("rows").getJSONObject(3);
        assertEquals("EDGE_PADDED", last.getString("lane"));
        assertEquals(1, last.getJSONObject("pairVsOriginal").getInt("wordErrorsTied"));
    }

    @Test public void dualActivityExportsBothEngineLanesAndAlternatesOrderWithoutContextOrCloud() throws Exception {
        Spinner selection = field("voiceExperiment");
        selection.setSelection(VoiceExperiment.Selection.DUAL_ASR.ordinal());
        idle();
        speak(LabScore.Scenario.NEGATION);
        speak(LabScore.Scenario.NEGATION);
        assertTrue(dialogue().trace().events().isEmpty());
        assertEquals(0, activity.reviewCalls);
        EnumMap<LabScore.Scenario, TrialStats[]> table = field("stats");
        var lanes = table.get(LabScore.Scenario.NEGATION);
        var vosk = lanes[VoiceExperiment.Lane.DUAL_VOSK.ordinal()];
        var zip = lanes[VoiceExperiment.Lane.DUAL_ZIPFORMER.ordinal()];
        assertEquals(2, vosk.dual.evaluated);
        assertEquals(0, vosk.dual.guardRejected);
        assertEquals(2, zip.dual.guardRejected);
        assertEquals(2, zip.pair.completed);
        assertEquals(1, zip.dual.first.passes);
        assertEquals(1, zip.dual.second.passes);
        assertEquals(1, vosk.dual.first.passes);
        assertEquals(1, vosk.dual.second.passes);
        assertEquals(100, (int) field("dualProgress"));
        TestSeries series = field("testSeries");
        String report = DiagnosticReport.create(table, series, 85, dialogue().trace(), field("micStats"), field("dualEndings"), null);
        assertFalse(report.contains("джарвис без сообщений"));
        var exported = new org.json.JSONObject(report);
        assertEquals(2, exported.getJSONObject("dualAsrEndings").getInt("COMPLETE"));
        var row = exported.getJSONArray("rows").getJSONObject(1);
        assertEquals("DUAL_ZIPFORMER", row.getString("lane"));
        assertEquals(2, row.getJSONObject("dualAsr").getInt("guardRejected"));
        assertEquals(1, row.getJSONObject("dualAsr").getJSONObject("firstEngine").getInt("passes"));
    }

    @Test public void cancellingTheDualUiDiscardsAnInFlightNativeResult() throws Exception {
        Spinner selection = field("voiceExperiment");
        selection.setSelection(VoiceExperiment.Selection.DUAL_ASR.ordinal());
        idle();
        activity.dualDecodeEntered = new CountDownLatch(1);
        activity.releaseDualDecode = new CountDownLatch(1);
        record(LabScore.Scenario.INBOX);
        PcmClip original = field("clip");
        click("run");
        assertTrue(activity.dualDecodeEntered.await(5, TimeUnit.SECONDS));
        idle();
        android.widget.ProgressBar bar = field("dualBar");
        assertEquals(android.view.View.VISIBLE, bar.getVisibility());
        assertTrue(bar.getProgress() > 0 && bar.getProgress() < 100);
        click("cancelDual");
        activity.releaseDualDecode.countDown();
        await(() -> field("active") == null);
        assertNull(stats(LabScore.Scenario.INBOX));
        assertEquals(0, original.sample(0));
        EnumMap<DualAsr.End, Long> endings = field("dualEndings");
        assertEquals(java.util.Map.of(DualAsr.End.CANCELLED, 1L), endings);
        assertEquals(android.view.View.GONE, bar.getVisibility());
    }

    @Test public void adaptiveActivityReusesZipformerAndFallsBackOnlyAfterTechnicalFailure() throws Exception {
        selectAdaptive();
        speak(LabScore.Scenario.NEGATION);
        assertEquals(HybridIntelligenceRouter.Disposition.REJECT, hybrid().disposition());
        speak(LabScore.Scenario.INBOX, "");
        assertEquals(HybridIntelligenceRouter.Disposition.REJECT, hybrid().disposition());
        assertEquals(1, activity.adaptiveOpened);
        assertEquals(1, runtime().snapshot().reuses());
        assertEquals(0, activity.localCalls);

        activity.adaptiveFailure = true;
        speak(LabScore.Scenario.INBOX);
        assertEquals(1, activity.adaptiveClosed);
        assertEquals(1, activity.localCalls);
        assertEquals(HybridIntelligenceRouter.Disposition.ACCEPT, hybrid().disposition());
        EnumMap<LabScore.Scenario, TrialStats[]> table = field("stats");
        var inbox = table.get(LabScore.Scenario.INBOX);
        assertEquals(1, inbox[VoiceExperiment.Lane.LOCAL_FALLBACK.ordinal()].done);
        assertEquals(AdaptiveAsrRuntime.State.FAILED, runtime().snapshot().state());

        activity.adaptiveFailure = false;
        click("retryZip");
        await(() -> !Boolean.TRUE.equals(field("zipPreloading")));
        speak(LabScore.Scenario.CONTEXT_TIME_DATE);
        speak(LabScore.Scenario.CONTEXT_SELECT_DATE);
        assertEquals(ContextualDialogue.Event.RESOLVED, result().event());
        assertEquals(2, activity.adaptiveOpened);
        RuntimeTelemetry telemetry = field("runtimeTelemetry");
        assertEquals(5, telemetry.endToEnd.count);
        var series = (TestSeries) field("testSeries");
        var report = DiagnosticReport.create(table, series, 85, dialogue().trace(),
                field("micStats"), field("dualEndings"), new RuntimeTelemetry.Report(runtime().snapshot(),
                        telemetry, field("preloadTelemetry")));
        var json = new org.json.JSONObject(report).getJSONObject("adaptiveAsr");
        assertEquals(2, json.getInt("loads"));
        assertEquals(1, json.getJSONObject("outcomes").getInt("VOSK_FALLBACK"));
        assertFalse(report.contains("джарвис без сообщений"));
    }

    @SuppressWarnings("deprecation")
    @Test public void memoryPressureCancelsAnActiveDecodeAndRequiresAnExplicitReload() throws Exception {
        selectAdaptive();
        var pcm = startBlockedAdaptive();
        activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW);
        assertEquals(0, activity.adaptiveClosed);
        finishBlockedAdaptive();
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.SUSPENDED);
        assertEquals(1, activity.adaptiveClosed);
        assertEquals(0, activity.localCalls);
        assertNull(hybrid());
        assertEquals(0, pcm.sample(0));
        click("retryZip");
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.IDLE && !Boolean.TRUE.equals(field("zipPreloading")));
        speak(LabScore.Scenario.INBOX);
        assertEquals(2, activity.adaptiveOpened);
        assertEquals(0, activity.localCalls);
        assertEquals(HybridIntelligenceRouter.Disposition.ACCEPT, hybrid().disposition());
    }

    @Test public void platformMemoryQueryBlocksPreloadEvenWithoutATrimCallback() throws Exception {
        activity.systemLowMemory = true;
        Spinner selection = field("voiceExperiment");
        selection.setSelection(VoiceExperiment.Selection.LOCAL_ZIPFORMER.ordinal());
        idle();
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.SUSPENDED
                && !Boolean.TRUE.equals(field("zipPreloading")));
        assertEquals(0, activity.adaptiveOpened);
        speak(LabScore.Scenario.INBOX);
        assertEquals(0, activity.localCalls);
        assertEquals(HybridIntelligenceRouter.Disposition.REJECT, hybrid().disposition());
        assertEquals(HybridIntelligenceRouter.Reason.LOCAL_ASR_ERROR, hybrid().reason());
        activity.systemLowMemory = false;
        click("retryZip");
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.IDLE
                && !Boolean.TRUE.equals(field("zipPreloading")));
        assertEquals(1, activity.adaptiveOpened);
    }

    @Test public void screenOffAndBackgroundDiscardAnInFlightResultAndReleaseOnlyOnceEach() throws Exception {
        selectAdaptive();
        var pcm = startBlockedAdaptive();
        android.content.BroadcastReceiver receiver = field("screenOff");
        receiver.onReceive(activity, new android.content.Intent(android.content.Intent.ACTION_SCREEN_OFF));
        controller.pause();
        assertEquals(0, activity.adaptiveClosed);
        finishBlockedAdaptive();
        await(() -> runtime().snapshot().signals().containsKey(AdaptiveAsrRuntime.Release.SCREEN_OFF));
        assertNull(hybrid());
        assertEquals(1, activity.adaptiveClosed);
        assertEquals(0, activity.localCalls);
        assertEquals(0, pcm.sample(0));

        controller.resume();
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.IDLE && !Boolean.TRUE.equals(field("zipPreloading")));
        startBlockedAdaptive();
        controller.pause();
        finishBlockedAdaptive();
        await(() -> runtime().snapshot().signals().containsKey(AdaptiveAsrRuntime.Release.BACKGROUND));
        assertEquals(2, activity.adaptiveClosed);
        assertNull(hybrid());
        controller.resume();
    }

    @Test public void cancelButtonDiscardsLateZipformerResultWithoutStartingVosk() throws Exception {
        selectAdaptive();
        var pcm = startBlockedAdaptive();
        click("cancelZip");
        assertEquals(0, activity.adaptiveClosed);
        finishBlockedAdaptive();
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.UNLOADED);
        assertEquals(1, activity.adaptiveClosed);
        assertEquals(0, activity.localCalls);
        assertEquals(0, pcm.sample(0));
        assertNull(hybrid());
        RuntimeTelemetry telemetry = field("runtimeTelemetry");
        assertEquals(1L, telemetry.outcomes.get(AdaptiveAsrRuntime.Outcome.CANCELLED).longValue());
    }

    private void selectAdaptive() throws Exception {
        Spinner selection = field("voiceExperiment");
        selection.setSelection(VoiceExperiment.Selection.LOCAL_ZIPFORMER.ordinal());
        idle();
        await(() -> runtime().snapshot().state() == AdaptiveAsrRuntime.State.IDLE && !Boolean.TRUE.equals(field("zipPreloading")));
    }

    private AdaptiveAsrRuntime runtime() { return field("adaptive"); }

    private PcmClip startBlockedAdaptive() throws Exception {
        activity.adaptiveDecodeEntered = new CountDownLatch(1);
        activity.releaseAdaptiveDecode = new CountDownLatch(1);
        record(LabScore.Scenario.INBOX);
        PcmClip pcm = field("clip");
        startDecoding(LabScore.Scenario.INBOX.reference, false);
        assertTrue(activity.adaptiveDecodeEntered.await(5, TimeUnit.SECONDS));
        idle();
        return pcm;
    }

    private void finishBlockedAdaptive() throws Exception {
        activity.releaseAdaptiveDecode.countDown();
        await(() -> field("active") == null);
        activity.releaseAdaptiveDecode = null;
    }

    private void configureReview() {
        android.widget.EditText origin = field("origin");
        origin.setText("https://mock.example");
        ReflectionHelpers.setField(activity, "gatewayToken", "ab".repeat(32));
        selectVerification(CloudVerification.Mode.CLOUD_VERIFICATION);
    }

    private void selectVerification(CloudVerification.Mode selection) {
        ((Spinner) field("mode")).setSelection(selection.ordinal());
        idle();
    }

    private HybridIntelligenceRouter.Decision hybrid() { return field("lastHybrid"); }

    private void speak(LabScore.Scenario scenario) throws Exception {
        speak(scenario, scenario.reference);
    }

    private void speak(LabScore.Scenario scenario, String decoded) throws Exception {
        record(scenario);
        startDecoding(decoded, false);
        await(() -> field("active") == null);
    }

    private void record(LabScore.Scenario scenario) throws Exception {
        Spinner category = field("condition");
        assertTrue(category.isEnabled());
        category.setSelection(scenario.ordinal());
        idle();
        click("record");
        await(() -> Boolean.TRUE.equals(field("captureReady")));
        click("record");
        await(() -> field("clip") != null && field("capture") == null);
    }

    private void startDecoding(String decoded, boolean block) throws Exception {
        activity.decoded = decoded;
        activity.decoding = new CountDownLatch(1);
        activity.resumeAsr = block ? new CountDownLatch(1) : null;
        click("run");
        if (block) assertTrue(activity.decoding.await(5, TimeUnit.SECONDS));
    }

    private void releaseDecoder() throws Exception {
        activity.resumeAsr.countDown();
        await(() -> field("active") == null);
    }

    private void click(String name) {
        Button button = field(name);
        assertTrue(name, button.isEnabled());
        assertTrue(name, button.performClick());
        idle();
    }

    private static void idle() { shadowOf(Looper.getMainLooper()).idle(); }

    private static void advance(long ms) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); }

    private static void await(BooleanSupplier condition) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            idle();
            if (condition.getAsBoolean()) return;
            Thread.sleep(5);
        }
        fail("Android callback did not reach the expected state");
    }

    private ContextualDialogue.Result result() { return field("lastContextual"); }
    private ContextualDialogue dialogue() { return field("dialogue"); }

    private TrialStats stats(LabScore.Scenario scenario) {
        EnumMap<LabScore.Scenario, TrialStats[]> table = field("stats");
        var lanes = table.get(scenario);
        return lanes == null ? null : lanes[0];
    }

    private <T> T field(String name) { return ReflectionHelpers.getField(activity, name); }
}
