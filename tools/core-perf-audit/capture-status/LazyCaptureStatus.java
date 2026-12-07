import java.util.Locale;
import java.util.Objects;

/** Host-only prototype. Capture ownership/start/stop remain external. */
final class LazyCaptureStatus {
    private volatile Publisher active = new Publisher(0, new Snapshot(0, 0.0, 0.0, "none"));

    /**
     * The lifecycle owner serializes starts and waits for the previous capture worker to exit.
     * A publisher belongs to one worker for its whole lifetime, including the finally block.
     */
    Publisher beginCapture(long captureId) {
        Publisher previous = active;
        if (captureId <= previous.captureId) {
            throw new IllegalArgumentException("capture ID must increase");
        }
        Publisher next = new Publisher(captureId, previous.snapshot());
        active = next;
        return next;
    }

    double lastRms() {
        for (;;) {
            Publisher source = active;
            double value = source.lastRms();
            if (source == active) return value;
        }
    }

    String lastResult() { return snapshot().result(); }

    Snapshot snapshot() {
        for (;;) {
            Publisher source = active;
            Snapshot value = source.snapshot();
            if (source == active) return value;
        }
    }

    record Snapshot(long captureId, double meterRms, double completedRms, String literal) {
        String result() {
            return literal != null ? literal : "RECORDING rms=" + String.format(Locale.ROOT, "%.1f", completedRms);
        }
    }

    static final class Publisher {
        private final long captureId;
        private final Slot even = new Slot();
        private final Slot odd = new Slot();
        private volatile long published;

        // One writer: the worker that owns this publisher. These fields are never read by consumers.
        private long nextSequence;
        private double meterRms;
        private double completedRms;
        private String literal;

        private Publisher(long captureId, Snapshot previous) {
            this.captureId = captureId;
            meterRms = previous.meterRms();
            completedRms = previous.completedRms();
            literal = previous.literal();
            fill(even);
        }

        void reportMeter(double rms) {
            meterRms = rms;
            publish();
        }

        void completeFrame(double rms) {
            completedRms = rms;
            literal = null;
            publish();
        }

        void reportFailure(String reason) {
            literal = Objects.requireNonNull(reason);
            publish();
        }

        void finishCapture() {
            meterRms = 0.0;
            publish();
        }

        private void fill(Slot slot) {
            slot.meterRms = meterRms;
            slot.completedRms = completedRms;
            slot.literal = literal;
        }

        private void publish() {
            long sequence = ++nextSequence;
            fill(slotFor(sequence));
            published = sequence;
        }

        private Slot slotFor(long sequence) { return (sequence & 1L) == 0 ? even : odd; }

        double lastRms() {
            for (;;) {
                long sequence = published;
                double rms = slotFor(sequence).meterRms;
                if (sequence == published) return rms;
            }
        }

        String lastResult() { return snapshot().result(); }

        Snapshot snapshot() {
            for (;;) {
                long sequence = published;
                Slot slot = slotFor(sequence);
                double meter = slot.meterRms;
                double completed = slot.completedRms;
                String status = slot.literal;
                if (sequence == published) return new Snapshot(captureId, meter, completed, status);
            }
        }
    }

    /**
     * The writer fills the unpublished slot, then publishes its revision. Slot fields are
     * volatile so a reader that sees later reuse of a slot also sees an invalidating revision.
     */
    private static final class Slot {
        private volatile double meterRms;
        private volatile double completedRms;
        private volatile String literal;
    }
}
