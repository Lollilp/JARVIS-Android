package com.desmond.gptwake;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static com.desmond.gptwake.CoreGoalMemory.Change.*;
import static com.desmond.gptwake.CoreGoalMemory.Status.CURRENT;
import static com.desmond.gptwake.CoreGoalMemory.Status.EMPTY;
import static com.desmond.gptwake.CoreGoalMemory.Status.STALE;
import static org.junit.Assert.*;

public class CoreGoalMemoryTest {
    @Rule public TemporaryFolder directory = new TemporaryFolder();

    private static final long START = 1_800_000_000_000L;
    private final AtomicLong wall = new AtomicLong(START);
    private final AtomicBoolean access = new AtomicBoolean(true);
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(instant(), zone); }
        @Override public Instant instant() { return Instant.ofEpochMilli(wall.get()); }
    };

    private Path file() {
        return directory.getRoot().toPath().resolve(CoreGoalMemory.FILE_NAME);
    }

    private CoreGoalMemory open() {
        return new CoreGoalMemory(file(), clock, new AtomicLong(), access::get);
    }

    @Test public void confirmationPersistsOneCanonicalValueAcrossReopen() throws Exception {
        var memory = open();
        var empty = memory.read();
        assertEquals(EMPTY, memory.status(empty));
        assertFalse(Files.exists(file()));
        assertNull(CoreGoalMemory.parseMinimum("101"));
        assertNull(CoreGoalMemory.parseMinimum(" 60"));
        assertNull(CoreGoalMemory.parseMinimum("٦٠"));
        assertEquals(Integer.valueOf(0), CoreGoalMemory.parseMinimum("0"));
        assertEquals(Integer.valueOf(100), CoreGoalMemory.parseMinimum("100"));
        assertEquals(SAVED, memory.change(empty, CoreGoalMemory.parseMinimum("060"), () -> true));
        var reopened = open();
        var saved = reopened.read();
        assertEquals(CURRENT, reopened.status(saved));
        assertEquals(60, saved.minimum());
        assertEquals(START, saved.confirmedAt());
        wall.incrementAndGet();
        assertEquals(UNCHANGED, reopened.change(saved, 60, () -> true));
        assertEquals(saved, reopened.read());
        try (var files = Files.list(file().getParent())) {
            assertEquals(1, files.count());
        }
    }

    @Test public void revokedOrCancelledConfirmationPreservesPreviousEntry() throws Exception {
        var memory = open();
        assertEquals(DENIED, memory.change(memory.read(), 60, () -> false));
        assertFalse(Files.exists(file()));
        assertEquals(SAVED, memory.change(memory.read(), 65, () -> true));
        var previous = memory.read();
        byte[] original = Files.readAllBytes(file());
        var calls = new AtomicInteger();
        assertEquals(DENIED, memory.change(previous, 75, () -> calls.getAndIncrement() == 0));
        assertEquals(2, calls.get());
        assertArrayEquals(original, Files.readAllBytes(file()));
        assertFalse(Files.exists(file().resolveSibling(CoreGoalMemory.FILE_NAME + ".pending")));
        access.set(false);
        assertNull(memory.read());
        assertFalse(memory.canUse(previous, "", () -> true));
        assertEquals(DENIED, memory.change(previous, null, () -> true));
    }

    @Test public void boundaryAndClockRollbackRequireFreshConfirmation() {
        var memory = open();
        assertEquals(SAVED, memory.change(memory.read(), 60, () -> true));
        var saved = memory.read();
        wall.set(START + 100);
        assertEquals(CURRENT, memory.status(saved));
        wall.decrementAndGet();
        assertEquals(STALE, memory.status(saved));
        wall.set(START + CoreGoalMemory.MAX_AGE_MS - 1);
        assertTrue(memory.canUse(saved, "", () -> true));
        wall.incrementAndGet();
        assertEquals(STALE, memory.status(saved));
        assertFalse(memory.canUse(saved, "", () -> true));
        assertEquals(SAVED, memory.change(saved, 60, () -> true));
        var reconfirmed = memory.read();
        assertEquals(saved.revision() + 1, reconfirmed.revision());
        assertEquals(CURRENT, memory.status(reconfirmed));
        wall.decrementAndGet();
        assertEquals(STALE, memory.status(reconfirmed));
        assertEquals(STALE, open().status(reconfirmed));
        assertEquals(UNAVAILABLE, memory.change(reconfirmed, 70, () -> true));
    }

    @Test public void lockDuringWriteAndOrphanedStagingFileLeaveConfirmedValueIntact() throws Exception {
        var memory = open();
        assertEquals(SAVED, memory.change(memory.read(), 60, () -> true));
        var original = memory.read();
        var checks = new AtomicInteger();
        assertEquals(DENIED, memory.change(original, 75, () -> {
            if (checks.incrementAndGet() == 2) access.set(false);
            return true;
        }));
        assertEquals(2, checks.get());
        assertNull(memory.read());
        access.set(true);
        Path staging = file().resolveSibling(CoreGoalMemory.FILE_NAME + ".pending");
        Files.write(staging, new byte[]{1, 2, 3});
        assertEquals(original, open().read());
        assertEquals(SAVED, memory.change(original, 80, () -> true));
        assertEquals(80, open().read().minimum());
        assertFalse(Files.exists(staging));
    }

    @Test public void deletionAndRecreationInvalidatePriorOfferEvenForSameValue() {
        var memory = open();
        assertEquals(SAVED, memory.change(memory.read(), 60, () -> true));
        var first = memory.read();
        assertEquals(DELETED, memory.change(first, null, () -> true));
        var deleted = open().read();
        assertEquals(EMPTY, memory.status(deleted));
        assertEquals(SAVED, memory.change(deleted, 60, () -> true));
        assertFalse(memory.canUse(first, "", () -> true));
        assertEquals(CONFLICT, memory.change(first, 99, () -> true));
        assertEquals(60, memory.read().minimum());
    }

    @Test public void concurrentConfirmationsCannotBothReplaceTheSameRevision() throws Exception {
        var first = open();
        var second = open();
        var expected = first.read();
        var start = new CountDownLatch(1);
        var executor = Executors.newFixedThreadPool(2);
        try {
            var a = executor.submit(() -> { start.await(); return first.change(expected, 60, () -> true); });
            var b = executor.submit(() -> { start.await(); return second.change(expected, 80, () -> true); });
            start.countDown();
            var outcomes = java.util.List.of(a.get(), b.get());
            assertTrue(outcomes.contains(SAVED));
            assertTrue(outcomes.contains(CONFLICT));
            assertEquals(1, first.read().revision());
        } finally {
            executor.shutdownNow();
        }
    }

    @Test public void unknownOrCorruptContentsAreNeverReplaced() throws Exception {
        var memory = open();
        var empty = memory.read();
        for (byte[] bytes : new byte[][]{{2, 1, 2}, {1}, {1, 0, 0}}) {
            Files.write(file(), bytes);
            assertNull(memory.read());
            assertEquals(UNAVAILABLE, memory.change(empty, 60, () -> true));
            assertArrayEquals(bytes, Files.readAllBytes(file()));
        }
    }

    @Test public void usingPreferenceChangesOnlyTheDraftAndNeedsNewBatterySnapshot() {
        var memory = open();
        var empty = memory.read();
        assertEquals(SAVED, memory.change(empty, 60, () -> true));
        var offered = memory.read();
        var goal = CoreGoalSession.start(CoreGoalSession.Goal.PREPARE_PHONE).editDeparture("2030-01-02 12:00");
        assertEquals(CoreGoalSession.Question.MINIMUM, goal.question());
        assertFalse(memory.canUse(offered, "", () -> false));
        assertFalse(memory.canUse(offered, "75", () -> true));
        assertTrue(memory.canUse(offered, "", () -> true));
        var restored = CoreGoalSession.restore(goal.editMinimum(Integer.toString(offered.minimum())).save());
        assertEquals("60", restored.minimum());
        assertNull(restored.result());
        assertEquals(offered, memory.read());
        assertEquals(CoreGoalSession.Question.GOAL, CoreGoalSession.restore(null).question());
        assertEquals(offered, memory.read());
        var reads = new AtomicInteger();
        var planned = restored.requestPlan((departure, minimum) -> CorePhonePlanning.capture(
                departure, minimum, clock, () -> true, () -> {
                    reads.incrementAndGet();
                    return java.util.OptionalInt.of(24);
                }), 1);
        assertEquals(1, reads.get());
        assertEquals(24, planned.result().plan().observedCharge().orElseThrow());
        assertNull(CoreGoalSession.restore(planned.save()).result());
    }
}
