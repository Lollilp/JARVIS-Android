package com.desmond.cloudcore;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Handler;
import java.util.Arrays;
import java.util.function.Consumer;

/** Foreground, in-memory playback of the exact sample interval sent to recognition. */
final class ClipPlayback {
    private final AudioManager audio;
    private final Handler handler;
    private final Consumer<Boolean> completed;
    private AudioTrack track;
    private AudioFocusRequest focus;
    private Runnable deadline;

    ClipPlayback(Context context, Handler handler, Consumer<Boolean> completed) {
        audio = context.getSystemService(AudioManager.class);
        this.handler = handler;
        this.completed = completed;
    }

    boolean isPlaying() {
        return track != null;
    }

    boolean start(PcmClip clip) {
        stop();
        if (audio == null) return false;
        int count = clip.sampleCount();
        short[] samples = new short[count];
        boolean started = false;
        try {
            for (int i = 0; i < count; i++) samples[i] = clip.sample(i);
            var attributes = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
                    .build();
            var format = new AudioFormat.Builder()
                    .setSampleRate(PcmClip.RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build();
            var candidate = new AudioTrack.Builder()
                    .setAudioAttributes(attributes)
                    .setAudioFormat(format)
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(clip.length)
                    .build();
            track = candidate;
            if (candidate.write(samples, 0, count, AudioTrack.WRITE_BLOCKING) != count) return false;
            focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attributes)
                    .setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(change -> {
                        if (change < 0) finish(candidate, false);
                    }, handler)
                    .build();
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false;
            candidate.setPlaybackPositionUpdateListener(new AudioTrack.OnPlaybackPositionUpdateListener() {
                @Override public void onMarkerReached(AudioTrack source) { finish(source, true); }
                @Override public void onPeriodicNotification(AudioTrack source) {}
            }, handler);
            candidate.setNotificationMarkerPosition(count);
            candidate.play();
            deadline = () -> {
                if (track == candidate) finish(candidate, candidate.getPlaybackHeadPosition() >= count);
            };
            handler.postDelayed(deadline, clip.durationMs() + 2_000L);
            started = true;
            return true;
        } catch (RuntimeException failure) {
            return false;
        } finally {
            Arrays.fill(samples, (short) 0);
            if (!started) stop();
        }
    }

    private void finish(AudioTrack source, boolean played) {
        if (track != source) return;
        stop();
        completed.accept(played);
    }

    void stop() {
        if (deadline != null) handler.removeCallbacks(deadline);
        deadline = null;
        AudioTrack current = track;
        track = null;
        if (current != null) {
            try {
                current.stop();
            } catch (IllegalStateException ignored) {
                // Initialization can fail before AudioTrack starts.
            } finally {
                current.release();
            }
        }
        if (focus != null) audio.abandonAudioFocusRequest(focus);
        focus = null;
    }
}
