package com.desmond.gptwake;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.LocalExecutionEngine.Result.*;
import static com.desmond.gptwake.LocalExecutionEngine.Status.*;
import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.UUID;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class LocalExecutionEngineTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2030-02-09T10:00:00Z");
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void separatelyGrantedRunVerifiesAndPersistsTwoChecksInOrder() throws IOException {
        var f = fixture();
        var proposal = f.engine.propose(f.plan);
        assertTrue(f.journal.readHistory().isEmpty());
        assertEquals(0, f.context.calls);
        var started = f.engine.confirm(proposal);
        assertEquals(RUNNING, started.status());
        var id = started.sessionId();
        assertEquals(BUSY, f.engine.confirm(proposal).status());
        assertEquals(RUNNING, f.engine.advance(id).status());
        var halfway = f.receipt();
        assertEquals(VERIFIED, halfway.departure().result());
        assertEquals(PENDING, halfway.battery().result());
        assertEquals(0, f.context.calls);
        assertEquals(CHECKS_PASSED, f.engine.advance(id).status());
        var receipt = f.receipt();
        assertEquals(id, receipt.sessionId());
        assertEquals(f.plan.goalPlan().planId(), receipt.planId());
        assertEquals(f.plan.goalPlan().version(), receipt.version());
        assertEquals(1800, receipt.departure().value());
        assertEquals(75, receipt.battery().value());
        assertEquals(NOW.toInstant().toEpochMilli(), receipt.battery().receivedAtMs());
        assertEquals(LocalExecutionEngine.Source.BATTERY_MANAGER, receipt.battery().source());
        assertEquals(List.of(receipt), new LocalExecutionJournal(f.path).readHistory());
        assertEquals(NO_GRANT, f.engine.advance(id).status());
        assertEquals(NO_GRANT, f.engine.confirm(proposal).status());
        assertEquals(1, f.context.calls);
    }

    @Test public void noGrantDisabledAndRestoredPlansMakeNoObservations() throws IOException {
        var f = fixture();
        assertEquals(NO_GRANT, f.engine.advance(UUID.randomUUID()).status());
        assertEquals(NO_GRANT, f.engine.confirm(null).status());
        var disabled = new LocalExecutionEngine(false, null, null);
        assertNull(disabled.propose(f.plan));
        assertEquals(DISABLED, disabled.confirm(f.engine.propose(f.plan)).status());
        assertEquals(DISABLED, disabled.advance(UUID.randomUUID()).status());
        assertNull(f.engine.propose(f.plan.suspend()));
        assertNull(f.engine.propose(approved(StrategyEvaluationEngine.Route.WITH_CHECK)));
        assertTrue(f.journal.readHistory().isEmpty());
        assertEquals(0, f.context.calls);
    }

    @Test public void confirmationBindsToCurrentOfferAndOnlyOneEngineCanRun() throws IOException {
        var f = fixture();
        var other = new LocalExecutionEngine(true, f.context, new LocalExecutionJournal(f.path));
        var replaced = f.engine.propose(f.plan);
        var current = f.engine.propose(f.plan);
        assertEquals(NO_GRANT, f.engine.confirm(replaced).status());
        assertEquals(RUNNING, f.engine.confirm(current).status());
        assertEquals(BUSY, other.confirm(other.propose(f.plan)).status());
        assertEquals(1, f.journal.readHistory().size());
        f.engine.cancel();
    }

    @Test public void cancelRevokesGrantAndASecondRunNeedsNewConfirmation() throws IOException {
        var f = fixture();
        var proposal = f.engine.propose(f.plan);
        var id = f.engine.confirm(proposal).sessionId();
        assertEquals(RUNNING, f.engine.advance(id).status());
        assertEquals(CANCELLED, f.engine.cancel().status());
        var cancelled = f.receipt();
        assertTrue(cancelled.cancelled());
        assertEquals(VERIFIED, cancelled.departure().result());
        assertEquals(PENDING, cancelled.battery().result());
        assertEquals(NO_GRANT, f.engine.advance(id).status());
        assertEquals(NO_GRANT, f.engine.confirm(proposal).status());
        assertEquals(0, f.context.calls);
        var retry = f.start();
        assertNotEquals(id, retry);
        assertEquals(RUNNING, f.engine.advance(retry).status());
        assertEquals(CHECKS_PASSED, f.engine.advance(retry).status());
        assertEquals(cancelled, f.journal.readHistory().get(0));
    }

    @Test public void androidRevocationAndClockFailureStopBeforeBattery() throws IOException {
        var lostAndroid = fixture();
        var id = lostAndroid.start();
        assertEquals(RUNNING, lostAndroid.engine.advance(id).status());
        lostAndroid.context.android = false;
        assertEquals(ANDROID_UNAVAILABLE, lostAndroid.engine.advance(id).status());
        assertEquals(VERIFIED, lostAndroid.receipt().departure().result());
        assertEquals(0, lostAndroid.context.calls);

        var noClock = fixture();
        var nextId = noClock.start();
        noClock.context.now = null;
        assertEquals(CLOCK_UNAVAILABLE, noClock.engine.advance(nextId).status());
        assertEquals(PENDING, noClock.receipt().departure().result());
        assertEquals(0, noClock.context.calls);

        var brokenAndroid = fixture();
        var brokenId = brokenAndroid.start();
        brokenAndroid.context.androidThrows = true;
        assertEquals(ANDROID_UNAVAILABLE, brokenAndroid.engine.advance(brokenId).status());
        assertEquals(0, brokenAndroid.context.calls);
    }

    @Test public void staleClockPlanOrElapsedTimeCannotAuthorizeAnotherStep() throws IOException {
        var changed = fixture();
        var id = changed.start();
        assertEquals(RUNNING, changed.engine.advance(id).status());
        changed.context.current = false;
        assertEquals(PLAN_CHANGED, changed.engine.advance(id).status());
        assertEquals(0, changed.context.calls);

        var stale = fixture();
        var staleId = stale.start();
        stale.context.elapsed += 60_000;
        assertEquals(STALE, stale.engine.advance(staleId).status());
        assertEquals(0, stale.context.calls);

        var rollback = fixture();
        rollback.context.now = NOW.plusSeconds(20);
        var rollbackId = rollback.start();
        assertEquals(RUNNING, rollback.engine.advance(rollbackId).status());
        rollback.context.now = NOW.plusSeconds(10);
        assertEquals(STALE, rollback.engine.advance(rollbackId).status());
        assertEquals(0, rollback.context.calls);
    }

    @Test public void onlyMatchingAvailableChargeClosesTheSecondCheck() throws IOException {
        var missing = fixture();
        var id = missing.start();
        assertEquals(RUNNING, missing.engine.advance(id).status());
        missing.context.charge = OptionalInt.empty();
        assertEquals(CHARGE_UNAVAILABLE, missing.engine.advance(id).status());
        assertEquals(UNCONFIRMED, missing.receipt().battery().result());
        assertNull(missing.receipt().battery().source());
        assertEquals(NO_GRANT, missing.engine.advance(id).status());
        assertEquals(1, missing.context.calls);

        var changed = fixture();
        var changedId = changed.start();
        assertEquals(RUNNING, changed.engine.advance(changedId).status());
        changed.context.charge = OptionalInt.of(74);
        assertEquals(CHARGE_BLOCKED, changed.engine.advance(changedId).status());
        assertEquals(BLOCKED, changed.receipt().battery().result());
        assertEquals(74, changed.receipt().battery().value());
    }

    @Test public void guardsRejectReturnedBatteryAfterForegroundLossOrCancellation() throws IOException {
        var locked = fixture();
        var id = locked.start();
        assertEquals(RUNNING, locked.engine.advance(id).status());
        locked.context.duringBattery = () -> locked.context.android = false;
        assertEquals(ANDROID_UNAVAILABLE, locked.engine.advance(id).status());
        assertEquals(UNCONFIRMED, locked.receipt().battery().result());

        var stopped = fixture();
        var stoppedId = stopped.start();
        assertEquals(RUNNING, stopped.engine.advance(stoppedId).status());
        stopped.context.duringBattery = stopped.engine::cancel;
        assertEquals(NO_GRANT, stopped.engine.advance(stoppedId).status());
        assertEquals(CANCELLED, stopped.receipt().status());
        assertEquals(UNCONFIRMED, stopped.receipt().battery().result());
        assertEquals(1, stopped.context.calls);
    }

    @Test public void writeFailureBeforeOrAfterAndroidReadStopsAndPreservesEarlierReceipts() throws IOException {
        var f = fixture();
        var good = f.start();
        assertEquals(RUNNING, f.engine.advance(good).status());
        assertEquals(CHECKS_PASSED, f.engine.advance(good).status());
        var saved = f.receipt();

        var failed = new FailingJournal(f.journal);
        var engine = new LocalExecutionEngine(true, f.context, failed);
        failed.failBegin = true;
        assertEquals(JOURNAL_UNAVAILABLE, engine.confirm(engine.propose(f.plan)).status());
        assertEquals(List.of(saved), f.journal.readHistory());
        failed.failBegin = false;

        var id = engine.confirm(engine.propose(f.plan)).sessionId();
        assertEquals(RUNNING, engine.advance(id).status());
        failed.fail = IN_PROGRESS;
        assertEquals(JOURNAL_UNAVAILABLE, engine.advance(id).status());
        assertEquals(1, f.context.calls);
        assertEquals(saved, f.journal.readHistory().get(0));

        failed.fail = null;
        var later = engine.confirm(engine.propose(f.plan)).sessionId();
        assertEquals(RUNNING, engine.advance(later).status());
        failed.fail = VERIFIED;
        assertEquals(JOURNAL_UNAVAILABLE, engine.advance(later).status());
        assertEquals(NO_GRANT, engine.advance(later).status());
        assertEquals(2, f.context.calls);
        assertEquals(UNCONFIRMED, f.receipt().battery().result());
        assertEquals(INTERRUPTED, f.receipt().status());
        assertEquals(saved, f.journal.readHistory().get(0));
    }

    @Test public void restartRecordsInterruptedIntentWithoutRestoringAuthority() throws IOException {
        var f = fixture();
        var id = f.start();
        assertEquals(RUNNING, f.engine.advance(id).status());
        var partial = f.receipt();
        f.journal.replace(partial, partial.with(LocalExecutionEngine.Check.BATTERY,
                LocalExecutionEngine.Observation.started(), RUNNING));
        // The private lease is process-local. Its absence simulates the persisted state after a crash.
        f.journal.release(id);
        var reopened = new LocalExecutionJournal(f.path);
        var engine = new LocalExecutionEngine(true, f.context, reopened);
        assertEquals(NO_GRANT, engine.advance(id).status());
        assertNull(engine.propose(f.plan.suspend()));
        var audit = reopened.readHistory().get(0);
        assertEquals(INTERRUPTED, audit.status());
        assertEquals(VERIFIED, audit.departure().result());
        assertEquals(UNCONFIRMED, audit.battery().result());
        assertFalse(audit.cancelled());
        assertEquals(0, f.context.calls);
    }

    @Test public void unreadableJournalFailsClosedAndIsPreserved() throws IOException {
        var f = fixture();
        var corrupted = new byte[]{1, 2, 3};
        Files.write(f.path, corrupted);
        assertEquals(JOURNAL_UNAVAILABLE, f.engine.confirm(f.engine.propose(f.plan)).status());
        assertArrayEquals(corrupted, Files.readAllBytes(f.path));
        assertEquals(0, f.context.calls);
    }

    @Test public void boundedHistoryDropsOnlyOldTerminalEntries() throws IOException {
        var f = fixture();
        UUID second = null;
        for (int i = 0; i < 11; i++) {
            var id = f.start();
            if (i == 1) second = id;
            assertEquals(CANCELLED, f.engine.cancel().status());
        }
        var ten = f.journal.readHistory();
        assertEquals(10, ten.size());
        assertEquals(second, ten.get(0).sessionId());
        var running = f.start();
        var history = f.journal.readHistory();
        assertEquals(11, history.size());
        assertEquals(running, history.get(10).sessionId());
        assertEquals(RUNNING, history.get(10).status());
        f.engine.cancel();
        assertEquals(10, f.journal.readHistory().size());
    }

    private Fixture fixture() throws IOException {
        var path = temp.newFolder().toPath().resolve("predeparture.bin");
        var journal = new LocalExecutionJournal(path);
        var context = new TestContext();
        return new Fixture(path, journal, context, new LocalExecutionEngine(true, context, journal),
                approved(StrategyEvaluationEngine.Route.REQUIRED));
    }

    private static CoreGoalSession approved(StrategyEvaluationEngine.Route route) {
        var built = CoreGoalSession.start(PREPARE_PHONE).editDeparture("2030-02-09 10:30").editMinimum("60")
                .requestPlan((departure, minimum) -> new CorePhonePlanning.Result(
                        DeparturePlanner.plan(DeparturePlanner.validate(departure, minimum, NOW.getZone()),
                                NOW, OptionalInt.of(75)), null), 1000, true);
        var analysis = GoalPlanAnalysis.analyze(built.goalPlan());
        var option = StrategyEvaluationEngine.evaluate(analysis).option(route);
        return built.acceptRevision(built.goalPlan(), 1000, StrategyDecision.from(option));
    }

    private record Fixture(Path path, LocalExecutionJournal journal, TestContext context,
                           LocalExecutionEngine engine, CoreGoalSession plan) {
        UUID start() {
            var result = engine.confirm(engine.propose(plan));
            assertEquals(RUNNING, result.status());
            return result.sessionId();
        }

        LocalExecutionEngine.Receipt receipt() throws IOException {
            var history = journal.readHistory();
            return history.get(history.size() - 1);
        }
    }

    private static final class TestContext implements LocalExecutionEngine.Context {
        boolean android = true;
        boolean androidThrows;
        boolean current = true;
        long elapsed = 1000;
        ZonedDateTime now = NOW;
        OptionalInt charge = OptionalInt.of(75);
        Runnable duringBattery = () -> {};
        int calls;

        @Override public boolean androidAvailable() {
            if (androidThrows) throw new IllegalStateException();
            return android;
        }
        @Override public boolean isCurrent(CoreGoalSession expected) { return current; }
        @Override public long elapsed() { return elapsed; }
        @Override public ZonedDateTime now() { return now; }
        @Override public OptionalInt battery() {
            calls++;
            duringBattery.run();
            return charge;
        }
    }

    private static final class FailingJournal implements LocalExecutionEngine.Journal {
        final LocalExecutionJournal delegate;
        LocalExecutionEngine.Result fail;
        boolean failBegin;

        FailingJournal(LocalExecutionJournal delegate) { this.delegate = delegate; }
        @Override public boolean begin(LocalExecutionEngine.Receipt row) throws IOException {
            if (failBegin) throw new IOException("Journal unavailable");
            return delegate.begin(row);
        }
        @Override public void replace(LocalExecutionEngine.Receipt expected, LocalExecutionEngine.Receipt next)
                throws IOException {
            if (fail != null && next.battery().result() == fail) throw new IOException("Journal unavailable");
            delegate.replace(expected, next);
        }
        @Override public void release(UUID id) { delegate.release(id); }
    }
}
