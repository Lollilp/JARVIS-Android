package com.desmond.cloudcore;

import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;

final class PcmClip implements AutoCloseable {
    static final int RATE = 16000;
    static final int MIN_BYTES = RATE / 2;
    static final int MAX_BYTES = RATE * 2 * 10;

    private final byte[] pcm;
    final int length;

    PcmClip(byte[] pcm, int length) {
        if (length < MIN_BYTES || length > MAX_BYTES || length > pcm.length || length % 2 != 0) {
            throw new IllegalArgumentException("PCM duration or format");
        }
        this.pcm = pcm;
        this.length = length;
    }

    int sampleCount() {
        return length / 2;
    }

    int durationMs() {
        return sampleCount() * 1000 / RATE;
    }

    short sample(int index) {
        int offset = index * 2;
        return (short) ((pcm[offset] & 0xff) | (pcm[offset + 1] << 8));
    }

    int copyChunk(int offset, byte[] destination) {
        int count = Math.min(destination.length, length - offset);
        System.arraycopy(pcm, offset, destination, 0, count);
        return count;
    }

    void writeChunk(OutputStream stream, int offset, int limit) throws IOException {
        stream.write(pcm, offset, Math.min(limit, length - offset));
    }

    @Override public void close() {
        Arrays.fill(pcm, (byte) 0);
    }
}
