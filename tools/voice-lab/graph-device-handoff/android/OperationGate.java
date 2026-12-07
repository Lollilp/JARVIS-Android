package io.jarvis.c63graphlab;

import java.util.concurrent.atomic.AtomicLong;

// Accessed on the main Looper. A cancellation stays pending until the old worker is finished.
final class OperationGate {
    private static final AtomicLong SEQUENCE = new AtomicLong();
    private long active;
    private long cancelling;

    boolean idle() { return active == 0 && cancelling == 0; }
    boolean working() { return active != 0; }

    long begin() {
        if (!idle()) return 0;
        active = SEQUENCE.incrementAndGet();
        return active;
    }

    long cancel() {
        if (active != 0) {
            cancelling = active;
            active = 0;
        }
        return cancelling;
    }

    boolean finish(long id) {
        if (id == 0 || id != active) return false;
        active = 0;
        return true;
    }

    boolean stopped(long id) {
        if (id == 0 || id != cancelling) return false;
        cancelling = 0;
        return true;
    }

    void disconnected() { active = cancelling = 0; }
}
