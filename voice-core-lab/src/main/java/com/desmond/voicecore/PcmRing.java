package com.desmond.voicecore;

import java.util.Arrays;

/** Owned by one capture thread. Snapshots are copies owned by the caller. */
final class PcmRing {
    private final short[] data;
    private int next, size;

    PcmRing(int capacity) {
        if (capacity <= 0) throw new IllegalArgumentException("capacity");
        data = new short[capacity];
    }

    void append(short sample) {
        data[next] = sample;
        next = (next + 1) % data.length;
        size = Math.min(data.length, size + 1);
    }

    int size() { return size; }

    void copyTo(short[] output, int offset) {
        int start = Math.floorMod(next - size, data.length);
        int head = Math.min(size, data.length - start);
        System.arraycopy(data, start, output, offset, head);
        System.arraycopy(data, 0, output, offset + head, size - head);
    }

    void clear() {
        Arrays.fill(data, (short) 0);
        next = size = 0;
    }
}
