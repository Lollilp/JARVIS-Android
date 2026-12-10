package com.desmond.gptwake;

import static com.desmond.gptwake.GoalExperience.Rating.*;
import static com.desmond.gptwake.GoalExperience.Result.*;
import static com.desmond.gptwake.OutcomeEvaluationTest.*;
import static org.junit.Assert.*;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class GoalExperienceTest {
    @Rule public final TemporaryFolder directory = new TemporaryFolder();
    private final AtomicLong tick = new AtomicLong(NOW.toEpochMilli() + 1);
    private final Clock clock = new Clock() {
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return Instant.ofEpochMilli(tick.get()); }
    };

    private Path pref() { return directory.getRoot().toPath().resolve(CoreGoalMemory.FILE_NAME); }
    private Path experience() { return pref().resolveSibling(GoalExperienceStore.FILE_NAME); }

    private CoreGoalMemory open(boolean on, BooleanSupplier scope, LocalExecutionJournal.FileCommit commit) {
        return new CoreGoalMemory(pref(), clock, new AtomicLong(), scope, on, commit);
    }

    private CoreGoalMemory open() { return open(true, () -> true, new LocalExecutionJournal.FileCommit()); }

    private static OutcomeEvaluation.Evaluation evaluation(int minimum) {
        var criteria = criteria(UUID.randomUUID(), minimum, 2);
        var receipt = receipt(criteria, LocalExecutionEngine.Status.CHECKS_PASSED, time(301), battery(92, true));
        return OutcomeEvaluation.evaluate(criteria, receipt, NOW, false);
    }

    @Test public void editsAndDeletesAreIndependentOfLegacyPreferenceAndMeasuredCriteria() throws IOException {
        var store = open();
        assertEquals(CoreGoalMemory.Change.SAVED, store.change(store.read(), 90, () -> true));
        byte[] original = Files.readAllBytes(pref());
        var result = evaluation(60);
        assertEquals(SAVED, store.saveExperience(0, result, READY, () -> true));
        var saved = open().readExperiences().entries().get(0);
        tick.incrementAndGet();
        assertEquals(SAVED, store.editExperience(saved, NOT_READY, () -> true));
        var reread = open().readExperiences().entries().get(0);
        assertEquals(result, reread.evaluation());
        assertEquals(60, reread.evaluation().criteria().minimum());
        assertEquals(92, reread.evaluation().battery().value());
        assertEquals(NOT_READY, reread.rating());
        assertTrue(reread.ratedAtMs() > saved.ratedAtMs());
        assertEquals(CONFLICT, store.editExperience(saved, UNSURE, () -> true));
        assertEquals(SAVED, store.editExperience(reread, NONE, () -> true));
        reread = open().readExperiences().entries().get(0);
        assertEquals(NONE, reread.rating());
        assertEquals(0, reread.ratedAtMs());
        assertArrayEquals(original, Files.readAllBytes(pref()));
        assertEquals(DELETED, store.deleteExperience(reread, () -> true));
        assertTrue(open().readExperiences().entries().isEmpty());
        assertEquals(CONFLICT, store.saveExperience(0, result, READY, () -> true));
        assertEquals(90, store.read().minimum());
    }

    @Test public void duplicateSaveIsIdempotentAndUnauthorisedCallsDoNotCreateFiles() {
        var result = evaluation(60);
        var disabled = open(false, () -> true, new LocalExecutionJournal.FileCommit());
        assertNull(disabled.readExperiences());
        assertEquals(DENIED, disabled.saveExperience(0, result, READY, () -> true));
        assertFalse(Files.exists(experience()));
        var store = open();
        assertEquals(DENIED, store.saveExperience(0, result, READY, () -> false));
        assertFalse(Files.exists(experience()));
        assertEquals(SAVED, store.saveExperience(0, result, READY, () -> true));
        assertEquals(UNCHANGED, store.saveExperience(0, result, READY, () -> true));
        assertEquals(CONFLICT, store.saveExperience(0, result, UNSURE, () -> true));
        assertEquals(1, store.readExperiences().entries().size());
    }

    @Test public void cancelledStagingDoesNotPublishAndFailureKeepsPriorBytes() throws IOException {
        var store = open();
        assertEquals(SAVED, store.saveExperience(0, evaluation(60), NONE, () -> true));
        var prior = Files.readAllBytes(experience());
        var allowed = new AtomicBoolean(true);
        var cancelled = open(true, allowed::get, new LocalExecutionJournal.FileCommit() {
            @Override void stage(Path temp, ByteBuffer data) throws IOException {
                super.stage(temp, data);
                allowed.set(false);
            }
        });
        assertEquals(DENIED, cancelled.saveExperience(1, evaluation(65), READY, () -> true));
        assertArrayEquals(prior, Files.readAllBytes(experience()));
        var failed = open(true, () -> true, new LocalExecutionJournal.FileCommit() {
            @Override void stage(Path temp, ByteBuffer data) throws IOException {
                Files.write(temp, new byte[]{1, 2});
                throw new IOException("staging failed");
            }
        });
        assertEquals(UNAVAILABLE, failed.saveExperience(1, evaluation(65), READY, () -> true));
        assertArrayEquals(prior, Files.readAllBytes(experience()));
        assertEquals(1, open().readExperiences().entries().size());
    }

    @Test public void expiredSnapshotDuringStagingCannotBePublished() {
        var store = open(true, () -> true, new LocalExecutionJournal.FileCommit() {
            @Override void stage(Path temp, ByteBuffer data) throws IOException {
                super.stage(temp, data);
                tick.set(START + CoreGoalSession.MAX_AGE_MS);
            }
        });
        assertEquals(DENIED, store.saveExperience(0, evaluation(60), READY, () -> true));
        assertFalse(Files.exists(experience()));
    }

    @Test public void ambiguousPublicationIsNotAcknowledgedAndExplicitReadsReconcile() {
        var store = open(true, () -> true, new LocalExecutionJournal.FileCommit() {
            @Override void replace(Path temp, Path target) throws IOException {
                super.replace(temp, target);
                throw new IOException("publication acknowledgement lost");
            }
        });
        var result = evaluation(60);
        assertEquals(UNCERTAIN, store.saveExperience(0, result, UNSURE, () -> true));
        assertEquals(result, store.readExperiences().entries().get(0).evaluation());
        assertEquals(UNCHANGED, open().saveExperience(0, result, UNSURE, () -> true));
        assertEquals(1, open().readExperiences().entries().size());
    }

    @Test public void failedReadbackNeverReportsSuccessOrReplacesCorruptionSilently() throws IOException {
        var store = open(true, () -> true, new LocalExecutionJournal.FileCommit() {
            @Override void replace(Path temp, Path target) throws IOException {
                super.replace(temp, target);
                Files.write(target, new byte[]{5, 6});
            }
        });
        assertEquals(UNCERTAIN, store.saveExperience(0, evaluation(60), READY, () -> true));
        assertNull(open().readExperiences());
        assertEquals(UNAVAILABLE, open().saveExperience(0, evaluation(70), READY, () -> true));
        assertArrayEquals(new byte[]{5, 6}, Files.readAllBytes(experience()));
    }

    @Test public void boundedRetentionAndClockGatesDoNotRefreshAnOldObservation() {
        var store = open();
        for (int i = 0; i <= 10; i++) {
            assertEquals(SAVED, store.saveExperience(i, evaluation(60 + i), NONE, () -> true));
        }
        assertEquals(10, store.readExperiences().entries().size());
        assertEquals(61, store.readExperiences().entries().get(0).evaluation().criteria().minimum());
        tick.addAndGet(CoreGoalMemory.MAX_AGE_MS);
        assertTrue(open().readExperiences().entries().isEmpty());
        assertEquals(CONFLICT, store.saveExperience(11, evaluation(60), READY, () -> true));
        assertEquals(DELETED, store.clearExperiences(11, () -> true));
        assertTrue(open().readExperiences().entries().isEmpty());
    }
}
