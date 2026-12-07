import java.util.Locale;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

public final class LazyCaptureStatusTest {
    private static final int TIMEOUT_SECONDS = 10;
    private static int passed;

    @FunctionalInterface
    private interface Test {
        void run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        test("initial state and two frame publication points", LazyCaptureStatusTest::firstFrame);
        test("all capture errors and numeric read errors", LazyCaptureStatusTest::errors);
        test("Locale.ROOT, rounding and full meter precision", LazyCaptureStatusTest::localeAndRounding);
        test("numeric differential replay and repeated reads", LazyCaptureStatusTest::differentialReplay);
        test("Stop and Start preserve final recording status", LazyCaptureStatusTest::stopStart);
        test("Stop during processing preserves eventual completed frame", LazyCaptureStatusTest::stopDuringFrame);
        test("negative read during Stop and stable terminal status", LazyCaptureStatusTest::negativeReadDuringStop);
        test("retired worker publications cannot affect replacement", LazyCaptureStatusTest::staleGeneration);
        test("coherent snapshots under concurrent publication and slot reuse", LazyCaptureStatusTest::concurrentReads);
        test("reader snapshots stay coherent across owner switches", LazyCaptureStatusTest::concurrentOwnerSwitches);
        System.out.println("PASS " + passed + " host tests (numeric fixtures only)");
    }

    private static void test(String name, Test test) throws Exception {
        test.run();
        passed++;
        System.out.println("PASS " + name);
    }

    private static void firstFrame() {
        var status = new LazyCaptureStatus();
        check(status, 0, 0, "none");
        var capture = status.beginCapture(1);
        check(status, 1, 0, "none");
        capture.reportMeter(12.345);
        check(status, 1, 12.345, "none");
        capture.completeFrame(12.345);
        check(status, 1, 12.345, "RECORDING rms=12.3");
        capture.reportMeter(18.567);
        check(status, 1, 18.567, "RECORDING rms=12.3");
        capture.completeFrame(18.567);
        check(status, 1, 18.567, "RECORDING rms=18.6");
    }

    private static void errors() {
        String[] failures = {"MIN_BUFFER_BAD", "INIT_FAIL", "START_FAIL", "SECURITY_EXCEPTION",
                             "EXCEPTION", "READ_ERR-1", "READ_ERR-2", "READ_ERR-3", "READ_ERR-6",
                             "READ_ERR" + Integer.MIN_VALUE};
        for (String reason : failures) {
            var status = new LazyCaptureStatus();
            var capture = status.beginCapture(1);
            capture.reportFailure(reason);
            check(status, 1, 0, reason);
            capture.finishCapture();
            equal(reason, capture.lastResult());
            var next = status.beginCapture(3);
            check(status, 3, 0, reason);
            next.reportMeter(9.5);
            next.completeFrame(9.5);
            next.reportMeter(11.75);
            next.reportFailure(reason);
            check(status, 3, 11.75, reason);
            next.finishCapture();
            check(status, 3, 0, reason);
        }
    }

    private static void localeAndRounding() {
        Locale root = Locale.getDefault(Locale.Category.FORMAT);
        try {
            for (Locale locale : new Locale[]{Locale.GERMANY, Locale.forLanguageTag("ar-EG")}) {
                Locale.setDefault(Locale.Category.FORMAT, locale);
                var status = new LazyCaptureStatus();
                var capture = status.beginCapture(1);
                double[] inputs = {0, -0.0, 0.04, 0.05, Math.nextDown(1.25), 1.25,
                                   Math.nextUp(1.25), 12.35, 32768};
                String[] expected = {"0.0", "-0.0", "0.0", "0.1", "1.2", "1.3",
                                     "1.3", "12.4", "32768.0"};
                for (int i = 0; i < inputs.length; i++) {
                    capture.reportMeter(inputs[i]);
                    capture.completeFrame(inputs[i]);
                    check(status, 1, inputs[i], "RECORDING rms=" + expected[i]);
                }
            }
        } finally {
            Locale.setDefault(Locale.Category.FORMAT, root);
        }
    }

    private static void differentialReplay() {
        var status = new LazyCaptureStatus();
        var capture = status.beginCapture(5);
        Random inputs = new Random(6302);
        String reference = "none";
        for (int i = 0; i < 1000; i++) {
            double rms = inputs.nextDouble() * 32768;
            capture.reportMeter(rms);
            check(status, 5, rms, reference);
            capture.completeFrame(rms);
            reference = "RECORDING rms=" + String.format(Locale.ROOT, "%.1f", rms);
            check(status, 5, rms, reference);
            equal(reference, status.lastResult());
            equal(reference, capture.lastResult());
        }
    }

    private static void stopStart() {
        var status = new LazyCaptureStatus();
        var first = status.beginCapture(1);
        first.reportMeter(86.4);
        first.completeFrame(86.4);
        var beforeStop = status.snapshot();
        first.finishCapture();
        check(status, 1, 0.0, "RECORDING rms=86.4");
        sameDouble(86.4, beforeStop.meterRms());
        equal("RECORDING rms=86.4", beforeStop.result());
        first.finishCapture();
        var second = status.beginCapture(3);
        check(status, 3, 0.0, "RECORDING rms=86.4");
        second.reportMeter(101.25);
        check(status, 3, 101.25, "RECORDING rms=86.4");
        second.completeFrame(101.25);
        check(status, 3, 101.25, "RECORDING rms=101.3");
        second.finishCapture();
        check(status, 3, 0.0, "RECORDING rms=101.3");
    }

    private static void stopDuringFrame() throws Exception {
        var status = new LazyCaptureStatus();
        var capture = status.beginCapture(1);
        var inFrame = new CountDownLatch(1);
        var allowExit = new CountDownLatch(1);
        ExecutorService worker = daemonPool(1);
        try {
            Future<?> task = worker.submit(() -> {
                capture.reportMeter(15.25);
                inFrame.countDown();
                await(allowExit);
                capture.completeFrame(15.25);
                capture.finishCapture();
                return null;
            });
            await(inFrame);
            // Stop changes the controller generation, not the identity of the still-running publisher.
            check(status, 1, 15.25, "none");
            allowExit.countDown();
            done(task);
            check(status, 1, 0, "RECORDING rms=15.3");
            status.beginCapture(3);
            check(status, 3, 0, "RECORDING rms=15.3");
        } finally {
            allowExit.countDown();
            worker.shutdownNow();
        }
    }

    private static void negativeReadDuringStop() throws Exception {
        var status = new LazyCaptureStatus();
        var first = status.beginCapture(1);
        var blockedRead = new CountDownLatch(1);
        var unblock = new CountDownLatch(1);
        ExecutorService worker = daemonPool(1);
        try {
            Future<LazyCaptureStatus.Snapshot> terminalSnapshot = worker.submit(() -> {
                first.reportMeter(15);
                first.completeFrame(15);
                blockedRead.countDown();
                await(unblock);
                first.reportFailure("READ_ERR" + -6);
                first.finishCapture();
                return first.snapshot();
            });
            await(blockedRead);
            check(status, 1, 15, "RECORDING rms=15.0");
            unblock.countDown();
            var captured = done(terminalSnapshot);
            check(status, 1, 0, "READ_ERR-6");

            // An already captured snapshot remains readable after restart.
            var second = status.beginCapture(3);
            check(status, 3, 0, "READ_ERR-6");
            second.reportMeter(20);
            second.completeFrame(20);
            check(status, 3, 20, "RECORDING rms=20.0");
            equal(1L, captured.captureId());
            sameDouble(0, captured.meterRms());
            equal("READ_ERR-6", captured.result());
        } finally {
            unblock.countDown();
            worker.shutdownNow();
        }
    }

    private static void staleGeneration() {
        var status = new LazyCaptureStatus();
        var old = status.beginCapture(2);
        old.reportMeter(33);
        old.completeFrame(33);
        old.finishCapture();
        var current = status.beginCapture(4);
        current.reportMeter(78);
        current.completeFrame(78);
        // Synthetic late calls are deliberately outside the normal single-live-worker contract.
        old.reportFailure("INIT_FAIL");
        old.finishCapture();
        old.reportMeter(14);
        old.completeFrame(14);
        check(status, 4, 78, "RECORDING rms=78.0");
        for (long id : new long[]{4, 3, 0, -1}) {
            try {
                status.beginCapture(id);
                throw new AssertionError("Accepted an old capture ID");
            } catch (IllegalArgumentException expected) {
                check(status, 4, 78, "RECORDING rms=78.0");
            }
        }
    }

    private static void concurrentReads() throws Exception {
        var status = new LazyCaptureStatus();
        var capture = status.beginCapture(7);
        int count = 30000;
        var ready = new CountDownLatch(4);
        var go = new CountDownLatch(1);
        ExecutorService pool = daemonPool(4);
        try {
            Future<?> writer = pool.submit(() -> {
                ready.countDown();
                await(go);
                for (int i = 1; i <= count; i++) {
                    capture.reportMeter(i);
                    capture.completeFrame(i);
                    if (i % 256 == 0) Thread.yield();
                }
                capture.finishCapture();
                return null;
            });
            Future<?>[] readers = new Future<?>[3];
            for (int reader = 0; reader < readers.length; reader++) {
                readers[reader] = pool.submit(() -> {
                    ready.countDown();
                    await(go);
                    double previousCompleted = 0;
                    for (int i = 0; i < count; i++) {
                        var snapshot = status.snapshot();
                        equal(7L, snapshot.captureId());
                        double completed = snapshot.completedRms();
                        double live = snapshot.meterRms();
                        require(completed >= previousCompleted, "reader saw publication go backwards");
                        previousCompleted = completed;
                        if (snapshot.literal() != null) {
                            equal("none", snapshot.literal());
                            require(completed == 0 && (live == 0 || live == 1), "unpublished first frame");
                        } else if (live == 0) {
                            require(completed == count, "mixed terminal frame");
                        } else {
                            require(live == completed || live == completed + 1, "mixed slots");
                        }
                    }
                    return null;
                });
            }
            await(ready);
            go.countDown();
            done(writer);
            for (Future<?> reader : readers) done(reader);
            check(status, 7, 0, "RECORDING rms=30000.0");
        } finally {
            go.countDown();
            pool.shutdownNow();
        }
    }

    private static void concurrentOwnerSwitches() throws Exception {
        var status = new LazyCaptureStatus();
        var ready = new CountDownLatch(2);
        var go = new CountDownLatch(1);
        int count = 3000;
        ExecutorService pool = daemonPool(2);
        try {
            Future<?> writer = pool.submit(() -> {
                ready.countDown();
                await(go);
                for (int id = 1; id <= count; id++) {
                    var owner = status.beginCapture(id);
                    owner.reportMeter(id);
                    owner.completeFrame(id);
                    owner.finishCapture();
                    if (id % 64 == 0) Thread.yield();
                }
                return null;
            });
            Future<?> reader = pool.submit(() -> {
                ready.countDown();
                await(go);
                long previous = 0;
                for (int i = 0; i < count * 10; i++) {
                    var s = status.snapshot();
                    require(previous <= s.captureId(), "capture identity went backwards");
                    previous = s.captureId();
                    if (s.literal() == null) {
                        require(s.completedRms() == previous || s.completedRms() == previous - 1, "mixed owners");
                    } else {
                        equal("none", s.literal());
                        require(previous <= 1, "unexpected literal carried forward");
                    }
                    require(s.meterRms() == 0 || s.meterRms() == previous, "mixed owner's meter");
                }
                return null;
            });
            await(ready);
            go.countDown();
            done(writer);
            done(reader);
            check(status, count, 0, "RECORDING rms=3000.0");
        } finally {
            go.countDown();
            pool.shutdownNow();
        }
    }

    private static ExecutorService daemonPool(int count) {
        return Executors.newFixedThreadPool(count, task -> {
            var worker = new Thread(task, "capture-status-test");
            worker.setDaemon(true);
            return worker;
        });
    }

    private static void await(CountDownLatch ready) throws InterruptedException {
        require(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "timed out waiting on latch");
    }

    private static <T> T done(Future<T> future) throws Exception {
        return future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private static void check(LazyCaptureStatus status, long owner, double meter, String expected) {
        var snapshot = status.snapshot();
        equal(owner, snapshot.captureId());
        sameDouble(meter, snapshot.meterRms());
        sameDouble(meter, status.lastRms());
        equal(expected, snapshot.result());
        equal(expected, status.lastResult());
    }

    private static void sameDouble(double expected, double actual) {
        equal(Double.doubleToRawLongBits(expected), Double.doubleToRawLongBits(actual));
    }

    private static void equal(Object expected, Object actual) {
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("Expected " + expected + ", got " + actual);
        }
    }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new AssertionError(reason);
    }
}
