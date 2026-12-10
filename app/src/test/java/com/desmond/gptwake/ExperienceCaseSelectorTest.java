package com.desmond.gptwake;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.ExperienceCaseSelector.Reason.*;
import static com.desmond.gptwake.GoalExperience.Rating.*;
import static com.desmond.gptwake.LocalExecutionEngine.Source.*;
import static com.desmond.gptwake.LocalExecutionEngine.Status.*;
import static com.desmond.gptwake.StrategyEvaluationEngine.Route.*;
import static org.junit.Assert.*;

import java.nio.file.Files;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class ExperienceCaseSelectorTest {
    static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    static final UUID C = UUID.fromString("c0000000-0000-0000-0000-00000000000c");
    static final long NOW = 1_800_000_000_000L;
    static final long EARLIER = NOW - 2 * 86_400_000L;
    static final long LATER = NOW - 86_400_000L;
    private static final DateTimeFormatter INPUT = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);
    @Rule public final TemporaryFolder directory = new TemporaryFolder();

    static CoreGoalSession approved(long window, int minimum, Integer battery) {
        var clock = Instant.ofEpochMilli(NOW).atZone(ZoneOffset.UTC);
        return approvedAt(clock, 0, window, minimum, battery);
    }

    static CoreGoalSession approvedAt(ZonedDateTime at, long elapsed, long window, int minimum, Integer battery) {
        var departure = at.plusSeconds(window);
        var draft = CoreGoalSession.start(PREPARE_PHONE).editDeparture(INPUT.format(departure))
                .editMinimum(Integer.toString(minimum));
        var request = new DeparturePlanner.Request(departure, minimum, null);
        var snapshot = DeparturePlanner.plan(request, at, battery == null ? OptionalInt.empty() : OptionalInt.of(battery));
        var first = draft.requestPlan((time, charge) -> new CorePhonePlanning.Result(snapshot, null), elapsed, true);
        return first.acceptRevision(first.goalPlan(), elapsed,
                new StrategyDecision(REQUIRED, List.of(GoalStep.Id.REVIEW_DEADLINE, GoalStep.Id.CONFIRM_MANUALLY)));
    }

    static GoalExperience experience(UUID id, long revision, long savedAt, int minimum, long window, Integer charge,
                                     GoalExperience.Rating rating) {
        return measured(id, revision, savedAt, minimum, window, charge, rating, DeparturePlanner.REVIEW_MINUTES);
    }

    private static GoalExperience measured(UUID id, long revision, long savedAt, int minimum, long window, Integer charge,
                                           GoalExperience.Rating rating, int reviewMinutes) {
        long capturedAt = savedAt - 3000;
        var departure = Instant.ofEpochMilli(savedAt - 2000).plusSeconds(window).atZone(ZoneOffset.UTC);
        var criteria = new OutcomeEvaluation.Criteria(PREPARE_PHONE, A, 1, id, REQUIRED, departure,
                minimum, reviewMinutes, capturedAt);
        var time = new OutcomeEvaluation.Measurement(DEVICE_CLOCK, savedAt - 2000, window);
        var battery = charge == null ? null : new OutcomeEvaluation.Measurement(BATTERY_MANAGER, savedAt - 1000, charge);
        var status = charge == null ? CHARGE_UNAVAILABLE : charge < minimum ? CHARGE_BLOCKED : CHECKS_PASSED;
        var evaluation = new OutcomeEvaluation.Evaluation(criteria, status, savedAt - 10, time, battery, false, false);
        return new GoalExperience(revision, savedAt, evaluation, rating, rating == NONE ? 0 : savedAt);
    }

    private static ExperienceCaseSelector.Match choose(CoreGoalSession session, GoalExperience... entries) {
        return ExperienceCaseSelector.select(session.goalPlan(), REQUIRED, List.of(entries), null, NOW);
    }

    @Test public void controlFixtureSelectsEarlierSixtyPercentCaseWithThirtySecondsDifference() {
        var session = approved(720, 60, 75);
        var older = experience(B, 1, EARLIER, 60, 690, 74, NOT_READY);
        var latest = experience(A, 2, LATER, 85, 2580, 90, READY);
        var match = choose(session, older, latest);
        assertEquals(B, match.entry().evaluation().criteria().sessionId());
        assertEquals(60, match.entry().evaluation().criteria().minimum());
        assertEquals(30, match.timeDifferenceSeconds());
        assertEquals(1, match.chargeDifference());
        assertEquals(ONLY_MATCH, match.reason());
        assertEquals(CHECKS_PASSED, match.entry().evaluation().status());
        assertEquals(NOT_READY, match.entry().rating());
        assertEquals(OutcomeEvaluation.State.CONFIRMED, match.entry().evaluation().batteryCondition().state());
        assertEquals(OutcomeEvaluation.State.CONFIRMED, match.entry().evaluation().timeCondition().state());
    }

    @Test public void emptyUnknownAndMateriallyDifferentInputsSupplyNoCase() {
        var session = approved(720, 60, 75);
        var valid = experience(B, 1, EARLIER, 60, 690, 74, NONE);
        var incomplete = experience(A, 2, LATER, 60, 700, null, READY);
        assertNull(choose(session));
        assertNull(choose(session, incomplete));
        assertNull(choose(session, experience(A, 1, LATER, 61, 720, 74, NONE)));
        assertNull(choose(session, experience(A, 1, LATER, 60, 720, 59, NONE)));
        assertNull(choose(session, measured(A, 1, LATER, 60, 720, 74, NONE, 6)));
        assertNull(choose(approved(720, 60, null), valid));
        assertNull(ExperienceCaseSelector.select(null, REQUIRED, List.of(valid), null, NOW));
        assertNull(ExperienceCaseSelector.select(session.goalPlan(), WITH_CHECK, List.of(valid), null, NOW));
        assertNull(ExperienceCaseSelector.select(session.goalPlan(), null, List.of(valid), null, NOW));
        assertNull(ExperienceCaseSelector.select(session.goalPlan(), REQUIRED, List.of(valid), B, NOW));
    }

    @Test public void absoluteWindowDifferenceUsesWholeSecondsAtBothBoundaries() {
        var session = approved(720, 60, 75);
        for (int difference : new int[]{299, 300, 301}) {
            for (int direction : new int[]{-1, 1}) {
                var entry = experience(B, 1, EARLIER, 60, 720 + direction * difference, 75, NONE);
                var match = choose(session, entry);
                if (difference > 300) assertNull(match);
                else assertEquals(difference, match.timeDifferenceSeconds());
            }
        }
    }

    @Test public void planningWindowAndChargeMinimumIncludeEquality() {
        var entry = experience(A, 1, EARLIER, 60, 300, 60, NONE);
        assertNull(choose(approved(299, 60, 60), entry));
        assertEquals(entry, choose(approved(300, 60, 60), entry).entry());
        assertEquals(1, choose(approved(301, 60, 61), entry).timeDifferenceSeconds());
        assertNull(choose(approved(300, 60, 60), experience(B, 2, LATER, 60, 299, 60, NONE)));
        assertNull(choose(approved(300, 60, 60), experience(B, 2, LATER, 60, 301, 59, NONE)));
    }

    @Test public void timeThenChargeThenSaveTimeThenCanonicalUuidAreDecisive() {
        var session = approved(720, 60, 75);
        var closeTime = experience(B, 1, EARLIER, 60, 719, 65, NOT_READY);
        var betterCharge = experience(C, 2, LATER, 60, 722, 75, READY);
        assertEquals(TIME, choose(session, closeTime, betterCharge).reason());
        assertEquals(closeTime, choose(session, betterCharge, closeTime).entry());

        var equalTime = experience(C, 2, LATER, 60, 721, 75, NONE);
        assertEquals(CHARGE, choose(session, equalTime, closeTime).reason());
        assertEquals(equalTime, choose(session, closeTime, equalTime).entry());

        var latest = experience(C, 2, LATER, 60, 721, 85, READY);
        assertEquals(SAVED_AT, choose(session, latest, closeTime).reason());
        assertEquals(latest, choose(session, closeTime, latest).entry());

        var tied = experience(C, 3, EARLIER, 60, 721, 85, READY);
        assertEquals(SESSION_ID, choose(session, closeTime, tied).reason());
        assertEquals(closeTime, choose(session, tied, closeTime).entry());
    }

    @Test public void correctedAssessmentCannotChangeSelectionOrItsExplanation() {
        var session = approved(720, 60, 75);
        var entry = experience(B, 1, EARLIER, 60, 690, 74, NOT_READY);
        var corrected = new GoalExperience(3, entry.savedAtMs(), entry.evaluation(), READY, NOW);
        var farther = experience(A, 2, LATER, 60, 780, 75, READY);
        var prior = choose(session, entry, farther);
        var next = choose(session, farther, corrected);
        assertEquals(B, next.entry().evaluation().criteria().sessionId());
        assertEquals(prior.reason(), next.reason());
        assertEquals(prior.timeDifferenceSeconds(), next.timeDifferenceSeconds());
        assertEquals(prior.chargeDifference(), next.chargeDifference());
        assertEquals(prior.entry().evaluation(), next.entry().evaluation());
        assertEquals(READY, next.entry().rating());
    }

    @Test public void expiredAndFutureRecordsAreNeverSelected() {
        var session = approved(720, 60, 75);
        long cut = NOW - CoreGoalMemory.MAX_AGE_MS;
        assertNull(choose(session, experience(A, 1, cut - 1, 60, 720, 75, READY)));
        assertNull(choose(session, experience(A, 1, cut, 60, 720, 75, READY)));
        var inside = experience(B, 2, cut + 1, 60, 720, 75, NONE);
        assertEquals(inside, choose(session, inside).entry());
        assertEquals(NOW + 1, inside.visibleUntilMs());
        assertNull(choose(session, experience(A, 1, NOW + 1, 60, 720, 75, READY)));
    }

    @Test public void existingStoreRevisionsEditsAndDeletesAreRespectedAfterReopening() throws Exception {
        var path = directory.getRoot().toPath().resolve(CoreGoalMemory.FILE_NAME);
        var commit = new LocalExecutionJournal.FileCommit();
        var historical = Clock.fixed(Instant.ofEpochMilli(EARLIER), ZoneOffset.UTC);
        var memory = new CoreGoalMemory(path, historical, new AtomicLong(), () -> true, true, commit);
        assertEquals(CoreGoalMemory.Change.SAVED, memory.change(memory.read(), 85, () -> true));
        var older = experience(B, 1, EARLIER, 60, 690, 74, NOT_READY);
        assertEquals(GoalExperience.Result.SAVED, memory.saveExperience(0, older.evaluation(), NOT_READY, () -> true));

        var laterClock = Clock.fixed(Instant.ofEpochMilli(LATER), ZoneOffset.UTC);
        var reopened = new CoreGoalMemory(path, laterClock, new AtomicLong(), () -> true, true, commit);
        var latest = experience(A, 2, LATER, 85, 2580, 90, READY);
        assertEquals(GoalExperience.Result.SAVED, reopened.saveExperience(1, latest.evaluation(), READY, () -> true));
        var baseBytes = Files.readAllBytes(path);
        var session = approved(720, 60, 75);
        var stored = reopened.readExperiences();
        assertEquals(older, ExperienceCaseSelector.select(session.goalPlan(), REQUIRED, stored.entries(), null, NOW).entry());
        assertEquals(GoalExperience.Result.SAVED, reopened.editExperience(older, READY, () -> true));
        assertEquals(GoalExperience.Result.CONFLICT, reopened.deleteExperience(older, () -> true));
        var afterEdit = reopened.readExperiences();
        var corrected = ExperienceCaseSelector.select(session.goalPlan(), REQUIRED, afterEdit.entries(), null, NOW).entry();
        assertEquals(READY, corrected.rating());
        assertEquals(older.evaluation(), corrected.evaluation());
        assertEquals(GoalExperience.Result.DELETED, reopened.deleteExperience(corrected, () -> true));
        var restarted = new CoreGoalMemory(path, laterClock, new AtomicLong(), () -> true, true, commit);
        var afterDelete = restarted.readExperiences();
        assertNull(ExperienceCaseSelector.select(session.goalPlan(), REQUIRED, afterDelete.entries(), null, NOW));
        assertEquals(GoalExperience.Result.DELETED, restarted.clearExperiences(afterDelete.revision(), () -> true));
        assertTrue(restarted.readExperiences().entries().isEmpty());
        assertEquals(85, restarted.read().minimum());
        assertArrayEquals(baseBytes, Files.readAllBytes(path));
        assertEquals(60, session.goalPlan().sourceSnapshot().minimum());
        assertEquals(REQUIRED, session.latestStrategy().route());
    }
}
