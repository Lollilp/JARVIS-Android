package com.desmond.cloudcore;

/** Energy estimates for display only. Neither the sample data nor recognition uses these boundaries. */
record PcmDiagnostics(int durationMs, int sampleRateHz, int samples, double rmsDbfs, int peak,
                      int clippedSamples, int signalStartMs, int signalEndMs, boolean reachedLimit,
                      int activeWindows, int totalWindows, int zeroSamples) {
    private static final int WINDOW_SAMPLES = PcmClip.RATE / 50; // 20 ms
    private static final int ACTIVE_RMS = 260; // Approximately -42 dBFS.
    static final int EDGE_MARGIN_MS = 100;

    static PcmDiagnostics measure(PcmClip clip) {
        int samples = clip.sampleCount();
        long totalEnergy = 0;
        int peak = 0, clipped = 0, first = -1, last = -1, active = 0, windows = 0, zero = 0;
        for (int start = 0; start < samples; start += WINDOW_SAMPLES) {
            int end = Math.min(start + WINDOW_SAMPLES, samples);
            windows++;
            long energy = 0;
            for (int i = start; i < end; i++) {
                int sample = clip.sample(i);
                if (sample == 0) zero++;
                int magnitude = Math.abs(sample);
                peak = Math.max(peak, magnitude);
                if (sample == Short.MIN_VALUE || sample == Short.MAX_VALUE) clipped++;
                energy += (long) sample * sample;
            }
            totalEnergy += energy;
            if (energy >= (long) ACTIVE_RMS * ACTIVE_RMS * (end - start)) {
                active++;
                if (first < 0) first = start * 1000 / PcmClip.RATE;
                last = (end * 1000 + PcmClip.RATE - 1) / PcmClip.RATE;
            }
        }
        double rmsDbfs = 20 * Math.log10(Math.sqrt((double) totalEnergy / samples) / 32768);
        return new PcmDiagnostics(clip.durationMs(), PcmClip.RATE, samples, rmsDbfs, peak,
                clipped, first, Math.min(last, clip.durationMs()), clip.length == PcmClip.MAX_BYTES, active, windows, zero);
    }

    boolean hasSignal() {
        return signalStartMs >= 0;
    }
}
