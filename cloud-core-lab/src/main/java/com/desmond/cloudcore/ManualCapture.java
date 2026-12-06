package com.desmond.cloudcore;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.os.SystemClock;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

final class ManualCapture implements Runnable {
    static final int TAIL_MS = 300;
    private static final int READY_BYTES = PcmClip.RATE * 2 / 5; // Keep the first 200 ms before prompting.
    private static final int TAIL_BYTES = TAIL_MS * PcmClip.RATE * 2 / 1000;
    enum End { COMPLETE, TOO_SHORT, CANCELLED, TIMEOUT, START_ERROR, READ_ERROR }
    record Timing(End end, long openMs, long firstReadMs, long readyMs, long stopToEndMs,
                  long elapsedMs, int reportedRateHz, int bufferFrames) {}
    record Result(PcmClip clip, PcmDiagnostics diagnostics, boolean failed, Timing timing) {}
    private final long requestedAt = SystemClock.elapsedRealtime();
    private final AtomicLong finishAt = new AtomicLong(-1);
    private final AtomicBoolean discard = new AtomicBoolean();
    private final AtomicBoolean timedOut = new AtomicBoolean();
    private final Runnable ready;
    private final Consumer<Result> callback;
    private AudioRecord recorder;

    ManualCapture(Runnable ready, Consumer<Result> callback) {
        this.ready = ready;
        this.callback = callback;
    }

    void finishClip() {
        finishAt.compareAndSet(-1, SystemClock.elapsedRealtime());
    }

    void timeout() {
        timedOut.set(true);
        stopRecorder();
    }

    private synchronized void stopRecorder() {
        if (recorder != null) {
            try {
                recorder.stop();
            } catch (IllegalStateException ignored) {
                // A read can already be ending.
            }
        }
    }

    void discard() {
        discard.set(true);
        stopRecorder();
    }

    @Override public void run() {
        byte[] pcm = new byte[PcmClip.MAX_BYTES];
        short[] frame = new short[320];
        int used = 0;
        int limit = pcm.length;
        long opened = -1, first = -1, readyAt = -1;
        int sampleRate = 0, bufferFrames = 0;
        End error = null;
        try {
            if (open()) {
                opened = SystemClock.elapsedRealtime();
                sampleRate = recorder.getSampleRate();
                bufferFrames = recorder.getBufferSizeInFrames();
                while (!discard.get() && !timedOut.get() && used < limit) {
                    if (finishAt.get() >= 0 && limit == pcm.length) limit = Math.min(limit, used + TAIL_BYTES);
                    int count = recorder.read(frame, 0, Math.min(frame.length, (limit - used) / 2),
                            AudioRecord.READ_BLOCKING);
                    if (count <= 0) {
                        error = End.READ_ERROR;
                        break;
                    }
                    if (first < 0) first = SystemClock.elapsedRealtime();
                    int previous = used;
                    for (int i = 0; i < count; i++) {
                        pcm[used++] = (byte) frame[i];
                        pcm[used++] = (byte) (frame[i] >> 8);
                    }
                    if (previous < READY_BYTES && used >= READY_BYTES) {
                        readyAt = SystemClock.elapsedRealtime();
                        ready.run();
                    }
                }
            }
        } catch (IOException | RuntimeException e) {
            error = opened < 0 ? End.START_ERROR : End.READ_ERROR;
        } finally {
            release();
            Arrays.fill(frame, (short) 0);
        }
        long stopped = finishAt.get();
        long completed = SystemClock.elapsedRealtime();
        End end = discard.get() ? End.CANCELLED : timedOut.get() ? End.TIMEOUT : error;
        if (end == null) end = used < PcmClip.MIN_BYTES ? End.TOO_SHORT : End.COMPLETE;
        var timing = new Timing(end, sinceRequest(opened), sinceRequest(first), sinceRequest(readyAt),
                stopped >= 0 ? completed - stopped : -1, completed - requestedAt, sampleRate, bufferFrames);
        if (end == End.COMPLETE) {
            var clip = new PcmClip(pcm, used);
            callback.accept(new Result(clip, PcmDiagnostics.measure(clip), false, timing));
        } else {
            Arrays.fill(pcm, (byte) 0);
            boolean failed = end != End.CANCELLED && end != End.TOO_SHORT;
            callback.accept(new Result(null, null, failed, timing));
        }
    }

    private long sinceRequest(long stamp) { return stamp >= 0 ? stamp - requestedAt : -1; }

    @SuppressLint("MissingPermission") // The activity checks the runtime permission at the recording button.
    private synchronized boolean open() throws IOException {
        if (discard.get() || timedOut.get()) return false;
        int minimum = AudioRecord.getMinBufferSize(PcmClip.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        if (minimum <= 0) throw new IOException("Microphone format unavailable");
        recorder = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, PcmClip.RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, 6400));
        if (recorder.getState() != AudioRecord.STATE_INITIALIZED) throw new IOException("Microphone unavailable");
        if (recorder.getSampleRate() != PcmClip.RATE || recorder.getChannelCount() != 1
                || recorder.getAudioFormat() != AudioFormat.ENCODING_PCM_16BIT) {
            throw new IOException("Unexpected microphone format");
        }
        recorder.startRecording();
        if (recorder.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) {
            throw new IOException("Microphone did not start");
        }
        return true;
    }

    private synchronized void release() {
        if (recorder == null) return;
        try {
            if (recorder.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) recorder.stop();
        } catch (IllegalStateException ignored) {
            // Discard may already have stopped the recorder.
        } finally {
            recorder.release();
            recorder = null;
        }
    }
}
