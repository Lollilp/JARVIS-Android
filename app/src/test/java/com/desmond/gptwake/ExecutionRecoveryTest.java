package com.desmond.gptwake;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.ExecutionErrorClassifier.Category.*;
import static com.desmond.gptwake.LocalExecutionEngine.Status.*;
import static org.junit.Assert.*;

import com.desmond.gptwake.ExecutionErrorClassifier.Advice;
import com.desmond.gptwake.ExecutionErrorClassifier.Phase;
import com.desmond.gptwake.ExecutionErrorClassifier.Reason;
import com.desmond.gptwake.LocalExecutionEngine.Check;
import com.desmond.gptwake.LocalExecutionEngine.OperationState;
import com.desmond.gptwake.LocalExecutionEngine.Outcome;
import com.desmond.gptwake.LocalExecutionEngine.Result;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZonedDateTime;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ExecutionRecoveryTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2032-06-03T12:00:00Z");
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void sourceFailurePreservesTheConfirmedPrefixAndRequiresNewConfirmation() throws IOException {
        var f = fixture(true);
        var first = start(f);
        var ticket = f.engine.nextApproval(first.sessionId());
        f.context.battery = OptionalInt.empty();
        var failed = f.engine.confirmStep(ticket);
        assertEquals(CHARGE_UNAVAILABLE, failed.status());
        assertEquals(SOURCE_UNAVAILABLE, failed.failure().category());
        assertEquals(Reason.BATTERY_UNAVAILABLE, failed.failure().reason());
        assertEquals(Check.BATTERY, failed.failure().operation());
        assertEquals(Advice.START_NEW, failed.failure().advice());
        assertTrue(failed.failure().outcomeUnknown());
        var previous = receipt(f);
        assertEquals(Result.VERIFIED, previous.departure().result());
        assertEquals(Result.UNCONFIRMED, previous.battery().result());
        assertEquals(OperationState.PENDING, previous.operations().get(2).state());
        assertNull(f.engine.nextApproval(first.sessionId()));
        assertEquals(NO_GRANT, f.engine.confirmStep(ticket).status());
        assertEquals(1, f.context.calls);

        f.context.battery = OptionalInt.of(70);
        var next = start(f);
        assertNotEquals(first.sessionId(), next.sessionId());
        assertEquals(NO_GRANT, f.engine.confirmStep(ticket).status());
        assertEquals(1, f.context.calls);
        finish(f, next.sessionId());
        assertEquals(previous, f.journal.readHistory().get(0));
    }

    @Test public void expiredPlanAndUnknownValidationAreDiagnosedSeparately() throws IOException {
        var f = fixture(true);
        var first = start(f);
        var second = f.engine.nextApproval(first.sessionId());
        f.context.elapsed += 60_000;
        var failed = f.engine.confirmStep(second);
        assertEquals(STALE, failed.status());
        assertEquals(PLAN_STALE, failed.failure().category());
        assertEquals(Advice.REVIEW_PLAN, failed.failure().advice());
        assertFalse(failed.failure().outcomeUnknown());
        assertEquals(Result.VERIFIED, receipt(f).departure().result());
        assertEquals(0, f.context.calls);
        var newConfirmation = f.engine.propose(f.plan);
        assertEquals(STALE, f.engine.confirm(newConfirmation).status());
        assertEquals(NO_GRANT, f.engine.confirm(newConfirmation).status());
        assertEquals(1, f.journal.readHistory().size());

        f.context.elapsed = 1000;
        f.context.invalid = true;
        var unknown = f.engine.confirm(f.engine.propose(f.plan));
        assertEquals(UNKNOWN, unknown.failure().category());
        assertEquals(Reason.VALIDATION_UNAVAILABLE, unknown.failure().reason());
        assertEquals(Advice.STOP, unknown.failure().advice());
        assertEquals(1, f.journal.readHistory().size());
    }

    @Test public void revocationRejectsLateResultAndExplicitCancellationRemainsVisible() throws IOException {
        var f = fixture(true);
        var first = start(f);
        var second = f.engine.nextApproval(first.sessionId());
        var revoked = new AtomicReference<Outcome>();
        f.context.duringRead = () -> revoked.set(f.engine.revokePermission());
        assertEquals(NO_GRANT, f.engine.confirmStep(second).status());
        assertEquals(PERMISSION_REVOKED, revoked.get().failure().category());
        assertEquals(Reason.ANDROID_ACCESS_LOST, revoked.get().failure().reason());
        assertEquals(Advice.RESTORE_ACCESS, revoked.get().failure().advice());
        assertTrue(revoked.get().failure().outcomeUnknown());
        assertEquals(Result.UNCONFIRMED, receipt(f).battery().result());
        assertEquals(1, f.context.calls);

        f.context.duringRead = () -> {};
        var retry = start(f);
        var cancelled = f.engine.cancel();
        assertEquals(CANCELLED, cancelled.status());
        assertEquals(Reason.USER_CANCELLED, cancelled.failure().reason());
        assertTrue(receipt(f).cancelled());
        assertFalse(cancelled.failure().outcomeUnknown());
        assertNull(f.engine.nextApproval(retry.sessionId()));
        assertEquals(1, f.context.calls);
    }

    @Test public void planInvalidationKeepsTheConfirmedTimeAndRevokesTheUnusedStep() throws IOException {
        for (boolean expired : new boolean[]{true, false}) {
            var f = fixture(true);
            var first = start(f);
            var ticket = f.engine.nextApproval(first.sessionId());
            var time = receipt(f).operations().get(0);
            var stopped = f.engine.invalidatePlan(expired);
            assertEquals(expired ? STALE : PLAN_CHANGED, stopped.status());
            assertEquals(PLAN_STALE, stopped.failure().category());
            assertEquals(expired ? Reason.SNAPSHOT_STALE : Reason.PLAN_CHANGED, stopped.failure().reason());
            assertEquals(Phase.BEFORE_OPERATION, stopped.failure().phase());
            assertEquals(Check.BATTERY, stopped.failure().operation());
            var terminal = receipt(f);
            assertEquals(stopped.status(), terminal.status());
            assertFalse(terminal.cancelled());
            assertEquals(time, terminal.operations().get(0));
            assertEquals(OperationState.BLOCKED, terminal.operations().get(1).state());
            assertEquals(Result.PENDING, terminal.battery().result());
            assertNull(terminal.battery().source());
            assertEquals(OperationState.PENDING, terminal.operations().get(2).state());
            assertNull(f.engine.nextApproval(first.sessionId()));
            assertEquals(NO_GRANT, f.engine.confirmStep(ticket).status());
            assertEquals(NO_GRANT, f.engine.advance(first.sessionId()).status());
            f.engine.invalidatePlan(!expired);
            f.engine.revokePermission();
            assertEquals(terminal, receipt(f));
            assertEquals(1, f.journal.readHistory().size());
            assertEquals(0, f.context.calls);
        }
    }

    @Test public void failedPlanStopKeepsThePrimaryCauseAndDoesNotRepublishTheJournal() throws IOException {
        for (boolean expired : new boolean[]{true, false}) {
            var f = fixture(true);
            var first = start(f);
            var ticket = f.engine.nextApproval(first.sessionId());
            var confirmed = receipt(f);
            var previous = Files.readAllBytes(f.path);
            f.commit.shortWrite = true;
            var stopped = f.engine.invalidatePlan(expired);
            assertEquals(JOURNAL_UNAVAILABLE, stopped.status());
            assertEquals(JOURNAL_WRITE_FAILED, stopped.failure().category());
            assertEquals(Reason.JOURNAL_STAGE_FAILED, stopped.failure().reason());
            assertEquals(expired ? Reason.SNAPSHOT_STALE : Reason.PLAN_CHANGED, stopped.failure().precedingReason());
            assertEquals(Phase.SAVE_STOP, stopped.failure().phase());
            assertEquals(confirmed, stopped.failure().lastConfirmed());
            assertTrue(f.engine.journalBlocked());
            assertNull(f.engine.nextApproval(first.sessionId()));
            assertEquals(NO_GRANT, f.engine.confirmStep(ticket).status());
            f.commit.shortWrite = false;
            f.engine.invalidatePlan(!expired);
            f.engine.revokePermission();
            assertTrue(f.engine.journalBlocked());
            assertArrayEquals(previous, Files.readAllBytes(f.path));
            var recovered = new LocalExecutionJournal(f.path, true).readHistory().get(0);
            assertEquals(INTERRUPTED, recovered.status());
            assertEquals(confirmed.departure(), recovered.departure());
            assertNull(recovered.battery().source());
            assertEquals(0, f.context.calls);
        }
    }

    @Test public void planInvalidationOfAnUnconfirmedOfferDoesNotCreateAReceipt() throws IOException {
        var f = fixture(true);
        var offer = f.engine.propose(f.plan);
        assertNotNull(offer);
        assertEquals(PLAN_CHANGED, f.engine.invalidatePlan(false).status());
        assertEquals(NO_GRANT, f.engine.confirm(offer).status());
        assertTrue(f.journal.readHistory().isEmpty());
        assertEquals(0, f.context.calls);
    }

    @Test public void androidLossDuringPlanInvalidationKeepsItsOwnCause() throws IOException {
        var f = fixture(true);
        var first = start(f);
        var ticket = f.engine.nextApproval(first.sessionId());
        f.context.android = false;
        var stopped = f.engine.invalidatePlan(true);
        assertEquals(ANDROID_UNAVAILABLE, stopped.status());
        assertEquals(Reason.ANDROID_ACCESS_LOST, stopped.failure().reason());
        var terminal = receipt(f);
        assertEquals(ANDROID_UNAVAILABLE, terminal.status());
        assertFalse(terminal.cancelled());
        f.engine.cancel();
        assertEquals(terminal, receipt(f));
        assertEquals(NO_GRANT, f.engine.confirmStep(ticket).status());
        assertEquals(0, f.context.calls);
    }

    @Test public void editAfterSnapshotExpirationKeepsTheStaleCause() throws IOException {
        var f = fixture(true);
        var first = start(f);
        var ticket = f.engine.nextApproval(first.sessionId());
        f.context.elapsed += CoreGoalSession.MAX_AGE_MS;
        var stopped = f.engine.invalidatePlan(false);
        assertEquals(STALE, stopped.status());
        assertEquals(Reason.SNAPSHOT_STALE, stopped.failure().reason());
        assertEquals(STALE, receipt(f).status());
        assertEquals(NO_GRANT, f.engine.confirmStep(ticket).status());
        assertEquals(0, f.context.calls);
    }

    @Test public void partialStagingFailureKeepsTheCanonicalBytesAndPerformsNoNewRead() throws IOException {
        var f = fixture(true);
        finish(f, start(f).sessionId());
        var successful = receipt(f);
        var partial = start(f);
        var original = Files.readAllBytes(f.path);
        int copies = f.commit.replacements;
        f.commit.shortWrite = true;
        var approval = f.engine.nextApproval(partial.sessionId());
        var failed = f.engine.confirmStep(approval);
        assertEquals(JOURNAL_UNAVAILABLE, failed.status());
        assertEquals(JOURNAL_WRITE_FAILED, failed.failure().category());
        assertEquals(Reason.JOURNAL_STAGE_FAILED, failed.failure().reason());
        assertEquals(Phase.BEFORE_OPERATION, failed.failure().phase());
        assertFalse(failed.failure().outcomeUnknown());
        assertArrayEquals(original, Files.readAllBytes(f.path));
        assertEquals(copies, f.commit.replacements);
        assertEquals(successful, f.journal.readHistory().get(0));
        assertEquals(Result.VERIFIED, receipt(f).departure().result());
        assertEquals(INTERRUPTED, receipt(f).status());
        assertNull(f.engine.propose(f.plan));
        assertEquals(NO_GRANT, f.engine.confirmStep(approval).status());
        assertEquals(1, f.context.calls);
        assertTrue(f.engine.verifyRecoveryJournal());
        assertArrayEquals(original, Files.readAllBytes(f.path));
        assertEquals(1, f.context.calls);
        assertNull(f.engine.nextApproval(partial.sessionId()));
    }

    @Test public void failedPublicationAfterRenameDoesNotRollbackOrAcknowledgeSuccess() throws IOException {
        var f = fixture(true);
        finish(f, start(f).sessionId());
        var successful = receipt(f);
        var next = start(f);
        assertEquals(AWAITING_APPROVAL, f.engine.confirmStep(f.engine.nextApproval(next.sessionId())).status());
        int copies = f.commit.replacements;
        f.commit.failAfterReplaceNumber = copies + 2; // Final intent, then final receipt publication.
        var finalOffer = f.engine.nextApproval(next.sessionId());
        var failure = f.engine.confirmStep(finalOffer);
        assertEquals(JOURNAL_UNAVAILABLE, failure.status());
        assertEquals(JOURNAL_WRITE_FAILED, failure.failure().category());
        assertEquals(Reason.JOURNAL_REPLACEMENT_UNCERTAIN, failure.failure().reason());
        assertTrue(failure.failure().outcomeUnknown());
        assertEquals(Result.VERIFIED, failure.failure().lastConfirmed().battery().result());
        assertEquals(Result.IN_PROGRESS, failure.failure().lastConfirmed().operations().get(2).observation().result());
        assertEquals(copies + 2, f.commit.replacements);
        assertEquals(NO_GRANT, f.engine.confirmStep(finalOffer).status());
        assertEquals(successful, f.journal.readHistory().get(0));
        assertEquals(CHECKS_PASSED, receipt(f).status()); // Full canonical bytes survived, only as history.
        assertTrue(f.engine.verifyRecoveryJournal());
        assertEquals(copies + 2, f.commit.replacements);
        assertEquals(2, f.context.calls);

        var restarted = new LocalExecutionEngine(true, true, true, f.context, new LocalExecutionJournal(f.path, true));
        assertNull(restarted.nextApproval(next.sessionId()));
        assertEquals(NO_GRANT, restarted.confirmStep(finalOffer).status());
        assertEquals(successful, f.journal.readHistory().get(0));
        assertEquals(2, f.context.calls);
    }

    @Test public void failedReadbackCannotBeFixedByWritingOrByLosingConfirmedPrefix() throws IOException {
        var f = fixture(true);
        var next = start(f);
        byte[] historyWithTime = Files.readAllBytes(f.path);
        f.commit.corruptAfterReplaceNumber = f.commit.replacements + 2; // Battery result, after its adapter.
        var offer = f.engine.nextApproval(next.sessionId());
        var failure = f.engine.confirmStep(offer);
        assertEquals(JOURNAL_UNAVAILABLE, failure.status());
        assertEquals(JOURNAL_WRITE_FAILED, failure.failure().category());
        assertEquals(Reason.JOURNAL_READBACK_FAILED, failure.failure().reason());
        assertTrue(failure.failure().outcomeUnknown());
        assertEquals(1, f.context.calls);
        assertEquals(Result.VERIFIED, failure.failure().lastConfirmed().departure().result());

        var corrupted = Files.readAllBytes(f.path);
        assertFalse(f.engine.verifyRecoveryJournal());
        assertArrayEquals(corrupted, Files.readAllBytes(f.path));
        assertNull(f.engine.propose(f.plan));
        Files.delete(f.path); // Simulate storage losing the whole canonical history.
        assertFalse(f.engine.verifyRecoveryJournal());
        Files.write(f.path, historyWithTime);
        assertTrue(f.engine.verifyRecoveryJournal());
        assertEquals(Result.VERIFIED, receipt(f).departure().result());
        assertEquals(INTERRUPTED, receipt(f).status());
        assertEquals(NO_GRANT, f.engine.confirmStep(offer).status());
        assertEquals(1, f.context.calls);
    }

    @Test public void cancellationWriteFailurePreservesCauseInMemoryAndHistoryOnRestart() throws IOException {
        var f = fixture(true);
        var started = start(f);
        var approval = f.engine.nextApproval(started.sessionId());
        byte[] before = Files.readAllBytes(f.path);
        f.commit.shortWrite = true;
        var stopped = f.engine.cancel();
        assertEquals(JOURNAL_UNAVAILABLE, stopped.status());
        assertEquals(Phase.SAVE_STOP, stopped.failure().phase());
        assertEquals(Reason.USER_CANCELLED, stopped.failure().precedingReason());
        assertArrayEquals(before, Files.readAllBytes(f.path));
        assertEquals(NO_GRANT, f.engine.confirmStep(approval).status());
        var reopened = new LocalExecutionJournal(f.path, true);
        var last = reopened.readHistory().get(0);
        assertEquals(INTERRUPTED, last.status());
        assertFalse(last.cancelled());
        assertEquals(Result.VERIFIED, last.departure().result());
        assertEquals(0, f.context.calls);
    }

    @Test public void corruptHistoryBlocksTheQueueWithoutInventingAWriteFailure() throws IOException {
        var f = fixture(true);
        var start = start(f);
        var approval = f.engine.nextApproval(start.sessionId());
        byte[] invalid = {5, 2, 3};
        Files.write(f.path, invalid);
        var unavailable = f.engine.historyUnavailable();
        assertEquals(UNKNOWN, unavailable.failure().category());
        assertEquals(Reason.JOURNAL_UNREADABLE, unavailable.failure().reason());
        assertEquals(Result.VERIFIED, unavailable.failure().lastConfirmed().departure().result());
        assertEquals(NO_GRANT, f.engine.confirmStep(approval).status());
        assertFalse(f.engine.verifyRecoveryJournal());
        assertArrayEquals(invalid, Files.readAllBytes(f.path));
        assertEquals(0, f.context.calls);
    }

    @Test public void missingCanonicalFileCannotClearKnownCorruptionWithoutEvidence() throws IOException {
        var f = fixture(true);
        Files.write(f.path, new byte[]{0, 0, 0});
        var stopped = f.engine.confirm(f.engine.propose(f.plan));
        assertEquals(Reason.JOURNAL_UNREADABLE, stopped.failure().reason());
        assertNull(stopped.failure().lastConfirmed());
        Files.delete(f.path);
        assertFalse(f.engine.verifyRecoveryJournal());
        assertFalse(f.engine.canPropose(f.plan));
        assertEquals(0, f.context.calls);
    }

    @Test public void changedChargeRequiresNewPlanAndMissingClockIsSourceUnavailable() throws IOException {
        var f = fixture(true);
        f.context.now = null;
        var noClock = f.engine.confirm(f.engine.propose(f.plan));
        assertEquals(SOURCE_UNAVAILABLE, noClock.failure().category());
        assertEquals(Reason.CLOCK_UNAVAILABLE, noClock.failure().reason());
        assertEquals(Check.DEPARTURE_TIME, noClock.failure().operation());
        assertTrue(f.journal.readHistory().isEmpty());

        f.context.now = NOW;
        var id = start(f).sessionId();
        f.context.battery = OptionalInt.of(71);
        var changed = f.engine.confirmStep(f.engine.nextApproval(id));
        assertEquals(PLAN_STALE, changed.failure().category());
        assertEquals(Reason.BATTERY_CHANGED, changed.failure().reason());
        assertFalse(changed.failure().outcomeUnknown());
        assertFalse(f.engine.canPropose(f.plan));
        assertEquals(1, f.context.calls);
    }

    @Test public void recoveryFlagOffKeepsOrchestrationWithoutRecoveryBlockOrDiagnostics() throws IOException {
        var f = fixture(false);
        var first = start(f);
        f.context.battery = OptionalInt.empty();
        var result = f.engine.confirmStep(f.engine.nextApproval(first.sessionId()));
        assertEquals(CHARGE_UNAVAILABLE, result.status());
        assertNull(result.failure());
        assertEquals(NO_GRANT, f.engine.advance(first.sessionId()).status());
        assertFalse(f.engine.journalBlocked());
        assertFalse(f.engine.verifyRecoveryJournal());
        assertEquals(Result.VERIFIED, receipt(f).departure().result());
        assertEquals(1, f.context.calls);
    }

    private static Outcome start(Fixture f) {
        var outcome = f.engine.confirm(f.engine.propose(f.plan));
        assertEquals(AWAITING_APPROVAL, outcome.status());
        return outcome;
    }

    private static void finish(Fixture f, UUID id) {
        assertEquals(AWAITING_APPROVAL, f.engine.confirmStep(f.engine.nextApproval(id)).status());
        assertEquals(CHECKS_PASSED, f.engine.confirmStep(f.engine.nextApproval(id)).status());
    }

    private static LocalExecutionEngine.Receipt receipt(Fixture f) throws IOException {
        var history = f.journal.readHistory();
        return history.get(history.size() - 1);
    }

    private Fixture fixture(boolean recovery) throws IOException {
        var path = temp.newFolder().toPath().resolve("predeparture-v2.bin");
        var commit = new FailingCommit();
        var journal = new LocalExecutionJournal(path, true, commit);
        var context = new TestContext();
        var plan = CoreGoalSession.start(PREPARE_PHONE).editDeparture("2032-06-03 12:40").editMinimum("60")
                .requestPlan((departure, minimum) -> new CorePhonePlanning.Result(DeparturePlanner.plan(
                        DeparturePlanner.validate(departure, minimum, NOW.getZone()), NOW, OptionalInt.of(70)), null),
                        1000, true);
        var route = StrategyEvaluationEngine.evaluate(GoalPlanAnalysis.analyze(plan.goalPlan()))
                .option(StrategyEvaluationEngine.Route.REQUIRED);
        var approved = plan.acceptRevision(plan.goalPlan(), 1000, StrategyDecision.from(route));
        return new Fixture(path, journal, commit, context, new LocalExecutionEngine(true, true, recovery, context, journal),
                approved);
    }

    private record Fixture(Path path, LocalExecutionJournal journal, FailingCommit commit, TestContext context,
                           LocalExecutionEngine engine, CoreGoalSession plan) {}

    private static final class TestContext implements LocalExecutionEngine.Context {
        int calls;
        long elapsed = 1000;
        boolean android = true;
        boolean invalid;
        ZonedDateTime now = NOW;
        OptionalInt battery = OptionalInt.of(70);
        Runnable duringRead = () -> {};

        @Override public boolean androidAvailable() { return android; }
        @Override public boolean isCurrent(CoreGoalSession expected) {
            if (invalid) throw new IllegalStateException();
            return true;
        }
        @Override public long elapsed() { return elapsed; }
        @Override public ZonedDateTime now() { return now; }
        @Override public OptionalInt battery() {
            calls++;
            duringRead.run();
            return battery;
        }
    }

    private static final class FailingCommit extends LocalExecutionJournal.FileCommit {
        boolean shortWrite;
        int failAfterReplaceNumber = -1;
        int corruptAfterReplaceNumber = -1;
        int replacements;

        @Override void stage(Path temp, ByteBuffer data) throws IOException {
            if (shortWrite) {
                Files.write(temp, new byte[]{2, 1, 0});
                throw new IOException("Partial staging write");
            }
            super.stage(temp, data);
        }

        @Override void replace(Path temp, Path target) throws IOException {
            replacements++;
            super.replace(temp, target);
            if (corruptAfterReplaceNumber == replacements) Files.write(target, new byte[]{2, 1, 0});
            if (failAfterReplaceNumber == replacements) throw new IOException("Replacement acknowledgement unavailable");
        }
    }
}
