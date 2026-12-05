package com.desmond.voicecore;

import java.util.Arrays;

/** A hit can open one in-memory window. It does not grant permission or dispatch an action. */
final class CommandWindow {
    static final int PRE = WakeWordEngine.RATE * 8 / 10;
    static final int POST = WakeWordEngine.RATE * 16 / 10;
    private final PcmRing preRoll;
    private final int post;
    private short[] pending;
    private int filled;

    CommandWindow() { this(PRE, POST); }

    CommandWindow(int pre, int post) {
        preRoll = new PcmRing(pre);
        if (post <= 0) throw new IllegalArgumentException("post");
        this.post = post;
    }

    short[] accept(short sample, boolean hit) {
        preRoll.append(sample);
        if (pending == null && hit) {
            filled = preRoll.size();
            pending = new short[filled + post];
            preRoll.copyTo(pending, 0);
        } else if (pending != null) {
            pending[filled++] = sample;
            if (filled == pending.length) {
                short[] ready = pending;
                pending = null;
                filled = 0;
                return ready;
            }
        }
        return null;
    }

    void clear() {
        preRoll.clear();
        if (pending != null) Arrays.fill(pending, (short) 0);
        pending = null;
        filled = 0;
    }
}
