package com.desmond.gptwake;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioRecordingConfiguration;
import android.media.MediaRecorder;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Composite voice-session monitor: AudioManager mode plus the active recording configurations.
 * Replaces the mode-only watcher, because MODE_IN_COMMUNICATION alone is set even when the
 * launched app is denied the microphone under a keyguard.
 */
public final class AudioStateMonitor {

    public interface Listener {
        void onAudioStateChanged(String why);
    }

    private static volatile Listener extListener;

    public static synchronized void setListener(Listener l) {
        extListener = l;
    }

    public static synchronized void clearListener(Listener l) {
        if (extListener == l) extListener = null;
    }

    private static void notifyListener(String why) {
        Listener l = extListener;
        if (l != null) {
            try {
                l.onAudioStateChanged(why);
            } catch (Throwable t) {
                L.e("AUDIO_LISTENER_FAIL", t);
            }
        }
    }

    private static final AtomicBoolean INSTALLED = new AtomicBoolean(false);
    private static final AtomicInteger LAST_MODE = new AtomicInteger(AudioManager.MODE_NORMAL);
    private static final AtomicLong CONFIRMED_ACTION_COMMUNICATION = new AtomicLong();
    private static volatile boolean confirmedActionMonitoring;
    private static volatile AudioManager am;
    private static final class CaptureStatus {
        final int sessionId;
        final VoiceDiagnostics.Capture state;

        CaptureStatus(int sessionId, VoiceDiagnostics.Capture state) {
            this.sessionId = sessionId;
            this.state = state;
        }
    }
    private static volatile CaptureStatus capture = new CaptureStatus(-1, VoiceDiagnostics.Capture.UNKNOWN);

    public static VoiceDiagnostics.Capture diagnosticCapture() {
        if (!AudioProbe.isRunning()) return VoiceDiagnostics.Capture.ABSENT;
        CaptureStatus status = capture;
        return status.sessionId == AudioProbe.audioSessionId()
                ? status.state : VoiceDiagnostics.Capture.UNKNOWN;
    }

    static VoiceDiagnostics.Capture diagnosticCapture(List<AudioRecordingConfiguration> configs, int sessionId) {
        if (configs == null) return VoiceDiagnostics.Capture.UNKNOWN;
        VoiceDiagnostics.Capture result = VoiceDiagnostics.Capture.ABSENT;
        for (AudioRecordingConfiguration config : configs) {
            if (isOwnCapture(config, sessionId)) {
                if (!config.isClientSilenced()) return VoiceDiagnostics.Capture.LIVE;
                result = VoiceDiagnostics.Capture.SILENCED;
            }
        }
        return result;
    }

    public static String modeName(int m) {
        switch (m) {
            case AudioManager.MODE_NORMAL: return "NORMAL";
            case AudioManager.MODE_RINGTONE: return "RINGTONE";
            case AudioManager.MODE_IN_CALL: return "IN_CALL";
            case AudioManager.MODE_IN_COMMUNICATION: return "IN_COMMUNICATION";
            case AudioManager.MODE_CALL_SCREENING: return "CALL_SCREENING";
            default: return "MODE_" + m;
        }
    }

    public static String sourceName(int s) {
        switch (s) {
            case MediaRecorder.AudioSource.MIC: return "MIC";
            case MediaRecorder.AudioSource.VOICE_UPLINK: return "VOICE_UPLINK";
            case MediaRecorder.AudioSource.VOICE_DOWNLINK: return "VOICE_DOWNLINK";
            case MediaRecorder.AudioSource.VOICE_CALL: return "VOICE_CALL";
            case MediaRecorder.AudioSource.CAMCORDER: return "CAMCORDER";
            case MediaRecorder.AudioSource.VOICE_RECOGNITION: return "VOICE_RECOGNITION";
            case MediaRecorder.AudioSource.VOICE_COMMUNICATION: return "VOICE_COMMUNICATION";
            case MediaRecorder.AudioSource.UNPROCESSED: return "UNPROCESSED";
            case MediaRecorder.AudioSource.VOICE_PERFORMANCE: return "VOICE_PERFORMANCE";
            default: return "SRC_" + s;
        }
    }

    public static void install(Context c) {
        if (!INSTALLED.compareAndSet(false, true)) return;
        try {
            am = c.getApplicationContext().getSystemService(AudioManager.class);
            LAST_MODE.set(am.getMode());
            L.i("AUDIO_MODE_INITIAL=" + modeName(LAST_MODE.get()));

            am.addOnModeChangedListener(Executors.newSingleThreadExecutor(), mode -> {
                LAST_MODE.set(mode);
                if (BuildConfig.CORE_CONFIRMED_ACTION && isCommunicationMode(mode)) {
                    CONFIRMED_ACTION_COMMUNICATION.incrementAndGet();
                }
                L.i("AUDIO_MODE_CHANGED=" + modeName(mode)
                        + " voiceConfirmed=" + isVoiceConfirmed());
                dumpConfigs("modeChange");
                notifyListener("modeChange");
            });

            am.registerAudioRecordingCallback(
                    new AudioManager.AudioRecordingCallback() {
                        @Override
                        public void onRecordingConfigChanged(List<AudioRecordingConfiguration> cfgs) {
                            if (BuildConfig.CORE_CONFIRMED_ACTION && hasRealCommunicationCapture(cfgs)) {
                                CONFIRMED_ACTION_COMMUNICATION.incrementAndGet();
                            }
                            int sessionId = AudioProbe.audioSessionId();
                            capture = new CaptureStatus(sessionId, diagnosticCapture(cfgs, sessionId));
                            logConfigs("callback", cfgs);
                            notifyListener("recordingConfig");
                        }
                    }, null);
            if (BuildConfig.CORE_CONFIRMED_ACTION) confirmedActionMonitoring = true;

            L.i("AUDIO_STATE_MONITOR_OK");
            dumpConfigs("install");
        } catch (Throwable t) {
            L.e("AUDIO_STATE_MONITOR_FAIL", t);
        }
    }

    public static int mode() {
        try {
            return am != null ? am.getMode() : LAST_MODE.get();
        } catch (Throwable t) {
            return LAST_MODE.get();
        }
    }

    public static List<AudioRecordingConfiguration> configs() {
        try {
            return am != null ? am.getActiveRecordingConfigurations() : null;
        } catch (Throwable t) {
            L.e("GET_CONFIGS_FAIL", t);
            return null;
        }
    }

    /** True when a non-silenced communication-class capture exists. */
    public static boolean hasRealCommunicationCapture() {
        return hasRealCommunicationCapture(configs());
    }

    private static boolean hasRealCommunicationCapture(List<AudioRecordingConfiguration> cfgs) {
        if (cfgs == null) return false;
        for (AudioRecordingConfiguration c : cfgs) {
            int src = c.getClientAudioSource();
            boolean comm = src == MediaRecorder.AudioSource.VOICE_COMMUNICATION
                    || src == MediaRecorder.AudioSource.VOICE_CALL;
            if (comm && !c.isClientSilenced()) return true;
        }
        return false;
    }

    public static boolean isCommunicationMode() {
        return isCommunicationMode(mode());
    }

    private static boolean isCommunicationMode(int mode) {
        return mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL;
    }

    static long confirmedActionCommunicationEpoch() {
        return confirmedActionMonitoring ? CONFIRMED_ACTION_COMMUNICATION.get() : -1;
    }

    enum ConfirmedActionAudio { CLEAR, COMMUNICATING, UNAVAILABLE }

    /** This route needs live evidence. The legacy accessors can fall back to cached state. */
    static ConfirmedActionAudio confirmedActionAudio(Context context) {
        try {
            AudioManager audio = context.getSystemService(AudioManager.class);
            if (audio == null) return ConfirmedActionAudio.UNAVAILABLE;
            ConfirmedActionAudio before = confirmedActionMode(audio.getMode());
            if (before != ConfirmedActionAudio.CLEAR) return before;
            var recordings = audio.getActiveRecordingConfigurations();
            if (recordings == null) return ConfirmedActionAudio.UNAVAILABLE;
            if (hasRealCommunicationCapture(recordings)) return ConfirmedActionAudio.COMMUNICATING;
            return confirmedActionMode(audio.getMode());
        } catch (RuntimeException unavailable) {
            return ConfirmedActionAudio.UNAVAILABLE;
        }
    }

    private static ConfirmedActionAudio confirmedActionMode(int mode) {
        return switch (mode) {
            case AudioManager.MODE_NORMAL -> ConfirmedActionAudio.CLEAR;
            case AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL,
                    AudioManager.MODE_IN_COMMUNICATION, AudioManager.MODE_CALL_SCREENING ->
                    ConfirmedActionAudio.COMMUNICATING;
            default -> ConfirmedActionAudio.UNAVAILABLE;
        };
    }

    public static boolean isVoiceConfirmed() {
        return isCommunicationMode() && hasRealCommunicationCapture();
    }

    /** True when our own microphone capture is visible and not silenced. */
    public static boolean hasOwnLiveCapture() {
        int sessionId = AudioProbe.audioSessionId();
        VoiceDiagnostics.Capture state = diagnosticCapture(configs(), sessionId);
        capture = new CaptureStatus(sessionId, state);
        return state == VoiceDiagnostics.Capture.LIVE;
    }

    public static boolean hasOwnCaptureConfig() {
        List<AudioRecordingConfiguration> cfgs = configs();
        if (cfgs == null) return false;
        for (AudioRecordingConfiguration c : cfgs) {
            if (isOwnCapture(c)) return true;
        }
        return false;
    }

    /** Unlike the legacy wait, the isolated read-only route requires known capture state. */
    static boolean ownCaptureCleared() {
        var active = configs();
        return active != null && active.stream().noneMatch(AudioStateMonitor::isOwnCapture);
    }

    public static String ownCaptureState() {
        List<AudioRecordingConfiguration> cfgs = configs();
        if (cfgs == null) return "configs=null";
        for (AudioRecordingConfiguration c : cfgs) {
            if (isOwnCapture(c)) {
                return "silenced=" + c.isClientSilenced();
            }
        }
        return "ownConfigAbsent(n=" + cfgs.size() + ")";
    }

    public static void dumpConfigs(String why) {
        logConfigs(why, configs());
    }

    private static boolean isOwnCapture(AudioRecordingConfiguration config) {
        return isOwnCapture(config, AudioProbe.audioSessionId());
    }

    private static boolean isOwnCapture(AudioRecordingConfiguration config, int sessionId) {
        return sessionId > 0
                && config.getClientAudioSessionId() == sessionId
                && (config.getClientAudioSource() == MediaRecorder.AudioSource.VOICE_RECOGNITION
                    || config.getClientAudioSource() == MediaRecorder.AudioSource.MIC);
    }

    private static void logConfigs(String why, List<AudioRecordingConfiguration> cfgs) {
        if (cfgs == null) {
            L.i("CONFIGS why=" + why + " -> null");
            return;
        }
        StringBuilder sb = new StringBuilder("CONFIGS why=" + why + " n=" + cfgs.size());
        for (AudioRecordingConfiguration c : cfgs) {
            sb.append(" | src=").append(sourceName(c.getClientAudioSource()))
              .append(" silenced=").append(c.isClientSilenced())
              .append(" sess=").append(c.getClientAudioSessionId())
              .append(" fmtRate=").append(c.getFormat().getSampleRate());
            try {
                if (c.getAudioDevice() != null) sb.append(" devType=").append(c.getAudioDevice().getType());
            } catch (Throwable ignored) {
            }
        }
        L.i(sb.toString());
    }
}
