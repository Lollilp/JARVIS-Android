package com.desmond.cloudcore;

import java.util.Arrays;

final class PcmClip implements AutoCloseable {
    static final int RATE = 16000;
    static final int MIN_BYTES = RATE / 2;
    static final int MAX_BYTES = RATE * 2 * 10;

    final byte[] pcm;
    final int length;

    PcmClip(byte[] pcm, int length) {
        if (length < MIN_BYTES || length > MAX_BYTES || length > pcm.length || length % 2 != 0) {
            throw new IllegalArgumentException("PCM duration or format");
        }
        this.pcm = pcm;
        this.length = length;
    }

    @Override public void close() {
        Arrays.fill(pcm, (byte) 0);
    }
}
