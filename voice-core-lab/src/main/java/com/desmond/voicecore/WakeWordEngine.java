package com.desmond.voicecore;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;

/** Bounded acoustic template matcher. A hit is evidence of a name, never a command. */
final class WakeWordEngine {
    static final int RATE = 16000, FRAME = 400, HOP = 160, BANDS = 16, FEATURES = 12, STEPS = 20;
    private static final int FFT = 512, HISTORY = 120, STRIDE = 4, COOLDOWN = 120;
    private static final int MAGIC = 0x4a574331;
    private static final int[] DURATIONS = {80, 100, 120};
    record Template(int frames, float[] points) {}

    static Template train(short[] pcm) {
        int frames = 1 + (pcm.length - FRAME) / HOP;
        if (pcm.length < FRAME || frames < STEPS || frames > 90) throw new IllegalArgumentException("template length");
        FeatureExtractor extractor = new FeatureExtractor();
        short[] frame = new short[FRAME];
        float[][] features = new float[frames][FEATURES];
        for (int i = 0; i < frames; ++i) {
            System.arraycopy(pcm, i * HOP, frame, 0, FRAME);
            extractor.compute(frame, features[i]);
        }
        float[] points = new float[STEPS * FEATURES];
        for (int i = 0; i < STEPS; ++i)
            System.arraycopy(features[i * (frames - 1) / (STEPS - 1)], 0, points, i * FEATURES, FEATURES);
        Arrays.fill(frame, (short) 0);
        for (float[] feature : features) Arrays.fill(feature, 0f);
        return new Template(frames, points);
    }

    static void write(DataOutputStream output, Template[] templates, float threshold) throws IOException {
        output.writeInt(MAGIC);
        output.writeFloat(threshold);
        output.writeInt(templates.length);
        for (Template template : templates) {
            output.writeInt(template.frames);
            for (float feature : template.points) output.writeFloat(feature);
        }
    }

    static WakeWordEngine load(DataInputStream input) throws IOException {
        if (input.readInt() != MAGIC) throw new IOException("Unsupported Wake Core model");
        float threshold = input.readFloat();
        int count = input.readInt();
        if (!(threshold > 0 && threshold <= 4) || count < 1 || count > 32) throw new IOException("Invalid model header");
        Template[] templates = new Template[count];
        for (int i = 0; i < count; ++i) {
            int frames = input.readInt();
            if (frames < STEPS || frames > 90) throw new IOException("Invalid template length");
            float[] features = new float[STEPS * FEATURES];
            for (int j = 0; j < features.length; ++j) {
                features[j] = input.readFloat();
                if (!Float.isFinite(features[j]) || Math.abs(features[j]) > 1.001f)
                    throw new IOException("Invalid template feature");
            }
            templates[i] = new Template(frames, features);
        }
        if (input.read() != -1) throw new IOException("Unexpected model tail");
        return new WakeWordEngine(templates, threshold);
    }

    private final Template[] templates;
    private final float threshold;
    private final FeatureExtractor extractor = new FeatureExtractor();
    private final PcmRing frameInput = new PcmRing(FRAME);
    private final short[] frame = new short[FRAME];
    private final float[][] history = new float[HISTORY][FEATURES];
    private final boolean[] activity = new boolean[HISTORY];
    private int hop, head, available, step, cooldown;
    private float best = Float.POSITIVE_INFINITY;

    private WakeWordEngine(Template[] templates, float threshold) {
        this.templates = templates;
        this.threshold = threshold;
    }

    boolean accept(short sample) {
        frameInput.append(sample);
        if (++hop < HOP) return false;
        hop = 0;
        if (frameInput.size() != FRAME) return false;
        frameInput.copyTo(frame, 0);
        activity[head] = extractor.compute(frame, history[head]);
        head = (head + 1) % HISTORY;
        available = Math.min(HISTORY, available + 1);
        if (cooldown > 0) cooldown--;
        if (++step < STRIDE) return false;
        step = 0;
        float score = distance();
        best = Math.min(best, score);
        if (!(score <= threshold) || cooldown > 0) return false;
        cooldown = COOLDOWN;
        return true;
    }

    float bestDistance() { return best; }

    private float distance() {
        float bestScore = Float.POSITIVE_INFINITY;
        for (Template template : templates) {
            // A duration bank permits differences in tempo without changing the name.
            for (int scale : DURATIONS) {
                int span = template.frames * scale / 100;
                if (span > available || span < STEPS) continue;
                int first = Math.floorMod(head - span, HISTORY);
                int voiced = 0;
                float distance = 0;
                for (int i = 0; i < STEPS; ++i) {
                    int index = (first + i * (span - 1) / (STEPS - 1)) % HISTORY;
                    if (activity[index]) ++voiced;
                    for (int k = 0; k < FEATURES; ++k) {
                        float delta = history[index][k] - template.points[i * FEATURES + k];
                        distance += delta * delta;
                    }
                }
                if (voiced >= STEPS * 3 / 4) bestScore = Math.min(bestScore, distance / STEPS);
            }
        }
        return bestScore;
    }

    void reset() {
        frameInput.clear();
        Arrays.fill(frame, (short) 0);
        for (float[] row : history) Arrays.fill(row, 0);
        Arrays.fill(activity, false);
        extractor.clear();
        hop = head = available = step = cooldown = 0;
        best = Float.POSITIVE_INFINITY;
    }

    private static final class FeatureExtractor {
        private final double[] real = new double[FFT], imag = new double[FFT];
        private final double[] window = new double[FRAME], bands = new double[BANDS];
        private final double[] cosine = new double[FFT / 2], sine = new double[FFT / 2];
        private final double[][] weights = new double[BANDS][FFT / 2 + 1], dct = new double[FEATURES][BANDS];

        FeatureExtractor() {
            for (int i = 0; i < FRAME; ++i) window[i] = 0.5 - 0.5 * Math.cos(2 * Math.PI * i / (FRAME - 1));
            for (int i = 0; i < FFT / 2; ++i) {
                cosine[i] = Math.cos(2 * Math.PI * i / FFT);
                sine[i] = -Math.sin(2 * Math.PI * i / FFT);
            }
            double min = mel(120), max = mel(6500);
            for (int k = 0; k < BANDS; ++k)
                for (int i = 0; i <= FFT / 2; ++i) {
                    double position = (mel((double) i * RATE / FFT) - min) * (BANDS + 1) / (max - min);
                    weights[k][i] = Math.max(0.0, 1.0 - Math.abs(position - k - 1));
                }
            for (int k = 0; k < FEATURES; ++k)
                for (int i = 0; i < BANDS; ++i) dct[k][i] = Math.cos(Math.PI * (k + 1) * (i + 0.5) / BANDS);
        }

        private static double mel(double hz) { return 2595 * Math.log10(1 + hz / 700); }

        boolean compute(short[] samples, float[] result) {
            clear();
            double energy = 0;
            for (int i = 0; i < FRAME; ++i) {
                double sample = samples[i] / 32768.0;
                energy += sample * sample;
                real[i] = sample * window[i];
            }
            if (energy / FRAME < 0.000001) {
                Arrays.fill(result, 0);
                return false;
            }
            transform();
            for (int i = 1; i <= FFT / 2; ++i) {
                double power = real[i] * real[i] + imag[i] * imag[i];
                for (int k = 0; k < BANDS; ++k) bands[k] += power * weights[k][i];
            }
            for (int k = 0; k < BANDS; ++k) bands[k] = Math.log(Math.max(bands[k], 1e-9));
            double basis = 1e-9;
            for (int i = 0; i < FEATURES; ++i) {
                double sum = 0;
                for (int k = 0; k < BANDS; ++k) sum += bands[k] * dct[i][k];
                result[i] = (float) sum;
                basis += sum * sum;
            }
            float norm = (float) Math.sqrt(basis);
            for (int i = 0; i < FEATURES; ++i) result[i] /= norm;
            return true;
        }

        private void transform() {
            for (int i = 0, j = 0; i < FFT - 1; ++i) {
                if (i < j) {
                    double tmp = real[i];
                    real[i] = real[j];
                    real[j] = tmp;
                }
                int bit = FFT >> 1;
                while ((j & bit) != 0) {
                    j ^= bit;
                    bit >>= 1;
                }
                j ^= bit;
            }
            for (int length = 2; length <= FFT; length *= 2)
                for (int start = 0; start < FFT; start += length)
                    for (int i = 0; i < length / 2; ++i) {
                        int a = start + i, b = a + length / 2, phase = i * FFT / length;
                        double x = real[b] * cosine[phase] - imag[b] * sine[phase];
                        double y = real[b] * sine[phase] + imag[b] * cosine[phase];
                        real[b] = real[a] - x;
                        imag[b] = imag[a] - y;
                        real[a] += x;
                        imag[a] += y;
                    }
        }

        void clear() {
            Arrays.fill(real, 0);
            Arrays.fill(imag, 0);
            Arrays.fill(bands, 0);
        }
    }
}
