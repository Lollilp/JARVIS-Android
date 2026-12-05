package com.desmond.voicecore;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.Debug;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** Foreground-only capture. The only events leaving the recorder are numeric diagnostics. */
final class RecorderSession implements Runnable {
    enum Mode { COMPARE, ONLY_KWS, SHADOW_VOSK }
    enum State { LOADING, LISTENING, DRAINING, STOPPED, ERROR }
    private static final int FRAME = 1280;
    private final Context context;
    private final Mode mode;
    private final AtomicBoolean active = new AtomicBoolean(true);
    private final AtomicLong greetings = new AtomicLong(), inboxPhrases = new AtomicLong();
    private final AtomicLong decoded = new AtomicLong(), decodeErrors = new AtomicLong(), decodeNanos = new AtomicLong();
    private volatile State state = State.LOADING;
    private volatile long hits, skipped, samples, matcherCpuNanos;
    private volatile TrialMark currentTrial;
    private AudioRecord recorder;

    record Snapshot(State state, long hits, long greetings, long inboxPhrases, long decoded, long decodeErrors,
                    long skipped, long samples, long matcherCpuNanos, long decodeNanos) {}

    static final class TrialMark {
        volatile boolean kws, greeting;
    }

    RecorderSession(Context context, Mode mode) {
        this.context = context.getApplicationContext();
        this.mode = mode;
    }

    Snapshot snapshot() {
        return new Snapshot(state, hits, greetings.get(), inboxPhrases.get(), decoded.get(), decodeErrors.get(),
                skipped, samples, matcherCpuNanos, decodeNanos.get());
    }

    synchronized void stop() {
        active.set(false);
        currentTrial = null;
        if (state != State.STOPPED && state != State.ERROR) state = State.DRAINING;
        if (recorder != null && recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
            try { recorder.stop(); } catch (IllegalStateException ignored) {}
        }
    }

    TrialMark startTrial() {
        TrialMark mark = new TrialMark();
        currentTrial = mark;
        return mark;
    }

    void finishTrial(TrialMark mark) {
        if (currentTrial == mark) currentTrial = null;
    }

    @Override public void run() {
        WakeWordEngine detector = null;
        VoskComparison vosk = null;
        CommandWindow window = mode == Mode.SHADOW_VOSK ? new CommandWindow() : null;
        short[] frame = new short[FRAME];
        boolean failed = false;
        try {
            try (var input = new DataInputStream(context.getAssets().open("jarvis-templates.bin"))) {
                detector = WakeWordEngine.load(input);
            }
            if (!active.get()) return;
            if (mode != Mode.ONLY_KWS) vosk = new VoskComparison(context, active::get, mode == Mode.COMPARE);
            if (!openMic()) return;
            while (active.get()) {
                int count = recorder.read(frame, 0, frame.length, AudioRecord.READ_BLOCKING);
                if (count <= 0) {
                    if (active.get()) throw new IOException("Capture read failed");
                    break;
                }
                TrialMark mark = currentTrial;
                long begin = Debug.threadCpuTimeNanos();
                for (int i = 0; i < count; i++) {
                    boolean hit = detector.accept(frame[i]);
                    if (hit) {
                        hits++;
                        if (mark != null) mark.kws = true;
                    }
                    if (window != null) {
                        short[] ready = window.accept(frame[i], hit);
                        if (ready != null && !vosk.submit(ready, true,
                                (outcome, nanos) -> recordResult(outcome, nanos, null))) skipped++;
                    }
                }
                matcherCpuNanos += Debug.threadCpuTimeNanos() - begin;
                samples += count;
                if (mode == Mode.COMPARE) skipped += vosk.accept(frame, count,
                        (outcome, nanos) -> recordResult(outcome, nanos, mark));
                Arrays.fill(frame, (short) 0);
            }
        } catch (Exception | LinkageError error) {
            failed = active.get();
        } finally {
            stop();
            try {
                releaseMic();
                if (vosk != null) vosk.close();
            } finally {
                if (detector != null) detector.reset();
                if (window != null) window.clear();
                Arrays.fill(frame, (short) 0);
                state = failed ? State.ERROR : State.STOPPED;
            }
        }
    }

    @SuppressLint("MissingPermission") // LabActivity grants microphone access before starting this worker.
    private synchronized boolean openMic() throws IOException {
        if (!active.get()) return false;
        int minimum = AudioRecord.getMinBufferSize(WakeWordEngine.RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IOException("Unsupported capture format");
        recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WakeWordEngine.RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, FRAME * 8));
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Capture not initialized");
        recorder.startRecording();
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IOException("Capture not started");
        state = State.LISTENING;
        return true;
    }

    private synchronized void releaseMic() {
        if (recorder == null) return;
        try { recorder.release(); } finally { recorder = null; }
    }

    private void recordResult(VoskComparison.Outcome outcome, long wallNanos, TrialMark mark) {
        if (!active.get()) return;
        decoded.incrementAndGet();
        decodeNanos.addAndGet(wallNanos);
        switch (outcome) {
            case GREETING -> {
                greetings.incrementAndGet();
                if (mark != null && mark == currentTrial) mark.greeting = true;
            }
            case INBOX_PHRASE -> inboxPhrases.incrementAndGet();
            case FAILURE -> decodeErrors.incrementAndGet();
            case NO_RULE -> {}
        }
    }
}
