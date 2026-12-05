package com.desmond.cloudcore;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

final class ManualCapture implements Runnable {
    static final int TAIL_MS = 300;
    private static final int READY_BYTES = PcmClip.RATE * 2 / 5; // Keep the first 200 ms before prompting.
    private static final int TAIL_BYTES = TAIL_MS * PcmClip.RATE * 2 / 1000;
    record Result(PcmClip clip, PcmDiagnostics diagnostics, boolean failed) {}
    private final AtomicBoolean finish = new AtomicBoolean();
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
        finish.set(true);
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
        boolean failed = false;
        try {
            if (open()) {
                while (!discard.get() && !timedOut.get() && used < limit) {
                    if (finish.get() && limit == pcm.length) limit = Math.min(limit, used + TAIL_BYTES);
                    int count = recorder.read(frame, 0, Math.min(frame.length, (limit - used) / 2),
                            AudioRecord.READ_BLOCKING);
                    if (count <= 0) {
                        failed = !discard.get();
                        break;
                    }
                    int previous = used;
                    for (int i = 0; i < count; i++) {
                        pcm[used++] = (byte) frame[i];
                        pcm[used++] = (byte) (frame[i] >> 8);
                    }
                    if (previous < READY_BYTES && used >= READY_BYTES) ready.run();
                }
            }
        } catch (IOException | RuntimeException e) {
            failed = !discard.get();
        } finally {
            release();
            Arrays.fill(frame, (short) 0);
        }
        if (discard.get() || timedOut.get() || failed || used < PcmClip.MIN_BYTES) {
            Arrays.fill(pcm, (byte) 0);
            callback.accept(new Result(null, null, failed || timedOut.get()));
        } else {
            var clip = new PcmClip(pcm, used);
            callback.accept(new Result(clip, PcmDiagnostics.measure(clip), false));
        }
    }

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
