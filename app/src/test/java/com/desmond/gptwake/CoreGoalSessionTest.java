package com.desmond.gptwake;

import org.junit.Test;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.atomic.AtomicInteger;

import static com.desmond.gptwake.CoreGoalSession.Goal.PREPARE_PHONE;
import static com.desmond.gptwake.CoreGoalSession.Question.*;
import static com.desmond.gptwake.DeparturePlanner.InputError.DEADLINE;
import static com.desmond.gptwake.DeparturePlanner.InputError.NON_UNIQUE_DEADLINE;
import static com.desmond.gptwake.DeparturePlanner.InputError.UNAVAILABLE;
import static com.desmond.gptwake.DeparturePlanner.Step.*;
import static com.desmond.gptwake.DeparturePlanner.Warning.*;
import static org.junit.Assert.*;

public class CoreGoalSessionTest {
    private static final ZoneId ZONE = ZoneId.of("Europe/Moscow");
    private static final ZonedDateTime NOW = ZonedDateTime.of(2026, 12, 10, 17, 0, 0, 0, ZONE);
    private static final String DEPARTURE_AT_18 = "2026-12-10 18:00";
    private static final long TICK = 100_000;

    private static CoreGoalSession active() {
        return CoreGoalSession.start(PREPARE_PHONE).editDeparture(DEPARTURE_AT_18).editMinimum("60");
    }

    private static CoreGoalSession.SnapshotReader reader(ZonedDateTime now, OptionalInt charge) {
        return (departure, minimum) -> CorePhonePlanning.capture(departure, minimum,
                Clock.fixed(now.toInstant(), now.getZone()), () -> true, () -> charge);
    }

    @Test public void acceptedGoalAsksOnlyForMissingParameters() {
        var empty = CoreGoalSession.empty();
        assertEquals(GOAL, empty.question());
        assertSame(empty, empty.editMinimum("60"));
        var begun = CoreGoalSession.start(PREPARE_PHONE);
        assertEquals(DEPARTURE, begun.question());
        assertEquals(MINIMUM, begun.editDeparture(DEPARTURE_AT_18).question());
        assertEquals(NONE, active().question());
        assertEquals(DEPARTURE, active().editDeparture("").question());
        assertEquals(MINIMUM, active().editMinimum("").question());
    }

    @Test public void missingInputsNeverRequestSnapshot() {
        var begun = CoreGoalSession.start(PREPARE_PHONE).editDeparture(DEPARTURE_AT_18);
        assertSame(begun, begun.requestPlan((d, m) -> {
            throw new AssertionError("Unexpected snapshot");
        }, TICK));
    }

    @Test public void explanatoryPlanUsesBatteryAndTimeAndShowsAnActionableStep() {
        var session = active().requestPlan(reader(NOW, OptionalInt.of(24)), TICK);
        var plan = session.result().plan();
        assertEquals(NOW, plan.capturedAt());
        assertEquals(OptionalInt.of(24), plan.observedCharge());
        assertEquals(60, plan.minimum());
        assertEquals(List.of(LOW_CHARGE), plan.warnings());
        assertEquals(List.of(REVIEW_DEADLINE, CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), plan.steps());
        assertEquals(CHARGE, session.nextStep());
        assertEquals(CONFIRM_MANUALLY, active().requestPlan(reader(NOW, OptionalInt.of(76)), TICK).nextStep());
    }

    @Test public void unknownBatteryAndExpiredDepartureHaveSafeNextSteps() {
        var unknown = active().requestPlan(reader(NOW, OptionalInt.empty()), TICK);
        assertEquals(List.of(UNKNOWN_CHARGE), unknown.result().plan().warnings());
        assertEquals(CHECK_CHARGE, unknown.nextStep());
        var expired = active().requestPlan(reader(NOW.plusHours(1), OptionalInt.of(10)), TICK);
        assertTrue(expired.result().plan().warnings().contains(EXPIRED));
        assertEquals(REVISE_DEADLINE, expired.nextStep());
    }

    @Test public void editingInvalidatesWithoutFetchingAndExplicitRefreshReadsOncePerClick() {
        var calls = new AtomicInteger();
        CoreGoalSession.SnapshotReader reader = (d, m) -> reader(NOW, OptionalInt.of(
                calls.incrementAndGet() == 1 ? 20 : 85)).read(d, m);
        var first = active().requestPlan(reader, TICK);
        assertSame(first, first.editMinimum("60"));
        var edited = first.editMinimum("70");
        assertTrue(edited.refreshRequired());
        assertNull(edited.result());
        assertNull(edited.nextStep());
        assertEquals(1, calls.get());
        var refreshed = edited.requestPlan(reader, TICK + 1);
        assertEquals(OptionalInt.of(85), refreshed.result().plan().observedCharge());
        assertEquals(70, refreshed.result().plan().minimum());
        assertFalse(refreshed.refreshRequired());
        assertEquals(2, calls.get());
    }

    @Test public void validationRefusesMalformedAndDstAmbiguousValues() {
        var invalid = active().editDeparture("17:30").requestPlan(reader(NOW, OptionalInt.of(70)), TICK);
        assertEquals(DEADLINE, invalid.result().error());
        var minimum = active().editMinimum("101").requestPlan(reader(NOW, OptionalInt.of(70)), TICK);
        assertEquals(DeparturePlanner.InputError.MINIMUM, minimum.result().error());
        var overlap = active().editDeparture("2026-10-25 02:30").requestPlan(reader(
                ZonedDateTime.ofInstant(Instant.parse("2026-10-24T12:00:00Z"), ZoneId.of("Europe/Berlin")),
                OptionalInt.of(70)), TICK);
        assertEquals(NON_UNIQUE_DEADLINE, overlap.result().error());
    }

    @Test public void restoredDraftHasParametersAndRequiresExplicitRefreshWithoutSnapshot() {
        var draft = CoreGoalSession.start(PREPARE_PHONE).editDeparture(DEPARTURE_AT_18);
        var partial = CoreGoalSession.restore(draft.save());
        assertEquals(MINIMUM, partial.question());
        assertEquals(DEPARTURE_AT_18, partial.departure());
        assertFalse(partial.refreshRequired());
        var live = active().requestPlan(reader(NOW, OptionalInt.of(35)), TICK);
        var restored = CoreGoalSession.restore(live.save());
        assertEquals(NONE, restored.question());
        assertEquals(DEPARTURE_AT_18, restored.departure());
        assertEquals("60", restored.minimum());
        assertTrue(restored.refreshRequired());
        assertNull(restored.result());
        assertNull(restored.nextStep());
        assertEquals("1|PREPARE_PHONE|2026-12-10 18:00|60|1", restored.save());
        assertEquals(CONFIRM_MANUALLY,
                restored.requestPlan(reader(NOW.plusMinutes(1), OptionalInt.of(75)), TICK).nextStep());
    }

    @Test public void cancelledAndMalformedStateCannotRestoreAGoal() {
        assertNull(CoreGoalSession.empty().save());
        assertEquals(GOAL, CoreGoalSession.restore(CoreGoalSession.empty().save()).question());
        for (String invalid : List.of("2|PREPARE_PHONE|||0", "1|UNKNOWN|||0", "1|PREPARE_PHONE|audio||0",
                "1|PREPARE_PHONE||1234|0", "1|PREPARE_PHONE|||2", "1|PREPARE_PHONE||||", "a".repeat(70))) {
            assertEquals(invalid, GOAL, CoreGoalSession.restore(invalid).question());
        }
    }

    @Test public void suspendExpiryAndClockChangesNeverRefreshOrRetainAnOldSnapshot() {
        var plan = active().requestPlan(reader(NOW, OptionalInt.of(30)), TICK);
        assertSame(plan, plan.expire(TICK + 59_999, NOW.plusSeconds(59)));
        for (var stale : List.of(plan.suspend(), plan.expire(TICK + 60_000, NOW.plusSeconds(59)),
                plan.expire(TICK + 1, NOW.plusMinutes(2)), plan.expire(TICK + 1, NOW.minusSeconds(1)),
                plan.expire(TICK - 1, NOW), plan.expire(TICK + 1, NOW.withZoneSameInstant(ZoneId.of("UTC"))))) {
            assertNull(stale.result());
            assertNull(stale.nextStep());
            assertTrue(stale.refreshRequired());
            assertEquals(DEPARTURE_AT_18, stale.departure());
        }
    }

    @Test public void enteringReviewWindowOrPassingDeadlineInvalidatesEarly() {
        var review = active().requestPlan(reader(NOW.plusMinutes(55), OptionalInt.of(30)), TICK);
        assertNull(review.expire(TICK + 1, NOW.plusMinutes(55).plusNanos(1)).result());
        var deadline = active().requestPlan(reader(NOW.plusMinutes(59).plusSeconds(59),
                OptionalInt.of(30)), TICK);
        assertNull(deadline.expire(TICK + 1000, NOW.plusHours(1)).result());
    }

    @Test public void deniedRefreshClearsThePreviouslyDisplayedPlan() {
        var prior = active().requestPlan(reader(NOW, OptionalInt.of(35)), TICK);
        var denied = prior.requestPlan((d, m) -> new CorePhonePlanning.Result(null, UNAVAILABLE), TICK + 3);
        assertTrue(denied.refreshRequired());
        assertEquals(UNAVAILABLE, denied.result().error());
        assertNull(denied.nextStep());
    }
}
