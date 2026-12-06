package com.desmond.cloudcore;

import java.util.Arrays;

/** Offline experimental preparation for a single recorded clip. */
final class PcmPreparation {
    enum Profile { NORMALIZE, REDUCE_NOISE }
    private static final int LEADING_SAMPLES = PcmClip.RATE / 5;
    private static final int TRAILING_SAMPLES = PcmClip.RATE * 350 / 1000;
    private static final int FRAME = PcmClip.RATE / 50;
    private static final double RMS_TARGET = 3277; // -20 dBFS
    private static final double PEAK_LIMIT = 29490;
    private static final double MAX_GAIN = 3;
    private static final double HP_ALPHA = 0.968; // Approximately 84 Hz at 16 kHz.

    static PcmClip apply(PcmClip input, Profile profile) {
        short[] samples = new short[input.sampleCount()];
        try {
            for (int i = 0; i < samples.length; i++) samples[i] = input.sample(i);
            switch (profile) {
                case NORMALIZE -> normalize(samples);
                case REDUCE_NOISE -> reduceNoise(samples);
            }
            byte[] bytes = new byte[input.length];
            for (int i = 0; i < samples.length; i++) {
                bytes[2 * i] = (byte) samples[i];
                bytes[2 * i + 1] = (byte) (samples[i] >> 8);
            }
            return new PcmClip(bytes, bytes.length);
        } finally {
            Arrays.fill(samples, (short) 0);
        }
    }

    static PcmClip padEdges(PcmClip input) {
        int available = (PcmClip.MAX_BYTES - input.length) / 2;
        int leading = Math.min(LEADING_SAMPLES, available / 2);
        int trailing = Math.min(TRAILING_SAMPLES, available - leading);
        byte[] padded = new byte[input.length + 2 * (leading + trailing)];
        for (int i = 0; i < input.sampleCount(); i++) {
            short sample = input.sample(i);
            int offset = 2 * (i + leading);
            padded[offset] = (byte) sample;
            padded[offset + 1] = (byte) (sample >> 8);
        }
        return new PcmClip(padded, padded.length);
    }

    private static void normalize(short[] samples) {
        long energy = 0;
        int peak = 0;
        for (int sample : samples) {
            energy += (long) sample * sample;
            peak = Math.max(peak, Math.abs(sample));
        }
        if (peak == 0) return;
        double rms = Math.sqrt((double) energy / samples.length);
        double gain = Math.min(MAX_GAIN, Math.min(RMS_TARGET / rms, PEAK_LIMIT / peak));
        for (int i = 0; i < samples.length; i++) samples[i] = rounded(samples[i] * gain);
    }

    private static void reduceNoise(short[] samples) {
        double filter = 0;
        int previous = samples[0];
        for (int i = 0; i < samples.length; i++) {
            int current = samples[i];
            filter = HP_ALPHA * (filter + current - previous);
            previous = current;
            samples[i] = rounded(filter);
        }
        double[] levels = new double[(samples.length + FRAME - 1) / FRAME];
        for (int frame = 0; frame < levels.length; frame++) {
            int begin = frame * FRAME;
            int end = Math.min(begin + FRAME, samples.length);
            long energy = 0;
            for (int i = begin; i < end; i++) energy += (long) samples[i] * samples[i];
            levels[frame] = Math.sqrt((double) energy / (end - begin));
        }
        double[] sorted = levels.clone();
        Arrays.sort(sorted);
        double floor = sorted[sorted.length / 5];
        // If most frames have similar energy, the clip may contain continuous speech.
        if (floor < 32 || sorted[4 * sorted.length / 5] < floor * 2.5) return;
        double gain = 1;
        for (int frame = 0; frame < levels.length; frame++) {
            double target = Math.max(0.45, 1 - 0.55 * floor / Math.max(floor, levels[frame]));
            int begin = frame * FRAME;
            int end = Math.min(begin + FRAME, samples.length);
            for (int i = begin; i < end; i++) {
                gain += (target - gain) * (target > gain ? 0.013 : 0.002);
                samples[i] = rounded(samples[i] * gain);
            }
        }
    }

    private static short rounded(double sample) {
        return (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(sample)));
    }
}
