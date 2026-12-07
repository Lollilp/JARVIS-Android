package com.desmond.gptwake;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import org.junit.Test;

import static com.desmond.gptwake.DeparturePlanner.InputError.*;
import static com.desmond.gptwake.DeparturePlanner.Step.*;
import static com.desmond.gptwake.DeparturePlanner.Warning.*;
import static org.junit.Assert.*;

public class DeparturePlannerTest {
    private static final ZoneId MOSCOW = ZoneId.of("Europe/Moscow");
    private static final ZonedDateTime SNAPSHOT = ZonedDateTime.of(2026, 12, 7, 17, 45, 0, 0, MOSCOW);

    private static DeparturePlanner.Plan plan(String departure, int minimum, OptionalInt charge) {
        var request = DeparturePlanner.validate(departure, Integer.toString(minimum), MOSCOW);
        assertNull(request.error());
        return DeparturePlanner.plan(request, SNAPSHOT, charge);
    }

    @Test public void chargeAtOrAboveMinimumNeedsOnlyDeadlineAndManualConfirmation() {
        for (int charge : new int[]{60, 61, 100}) {
            var plan = plan("2026-12-07 18:30", 60, OptionalInt.of(charge));
            assertEquals(OptionalInt.of(charge), plan.observedCharge());
            assertEquals(60, plan.minimum());
            assertEquals(SNAPSHOT, plan.capturedAt());
            assertEquals(MOSCOW, plan.departure().getZone());
            assertEquals(List.of(), plan.warnings());
            assertEquals(List.of(REVIEW_DEADLINE, CONFIRM_MANUALLY), plan.steps());
            assertThrows(UnsupportedOperationException.class, () -> plan.steps().clear());
        }
    }

    @Test public void lowChargeAddsOrderedChargeAndRecheckWithoutPredictingReadiness() {
        var plan = plan("2026-12-07 18:30", 60, OptionalInt.of(59));
        assertEquals(List.of(LOW_CHARGE), plan.warnings());
        assertEquals(List.of(REVIEW_DEADLINE, CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), plan.steps());
        assertEquals(OptionalInt.of(59), plan.observedCharge());
    }

    @Test public void missingAndInvalidMeasurementsRequireManualCheckAndConditionalCharge() {
        for (var charge : List.of(OptionalInt.empty(), OptionalInt.of(-1),
                OptionalInt.of(Integer.MIN_VALUE), OptionalInt.of(101))) {
            var plan = plan("2026-12-07 18:30", 60, charge);
            assertEquals(OptionalInt.empty(), plan.observedCharge());
            assertEquals(List.of(UNKNOWN_CHARGE), plan.warnings());
            assertEquals(List.of(REVIEW_DEADLINE, CHECK_CHARGE, CHARGE_IF_BELOW, CONFIRM_MANUALLY), plan.steps());
        }
    }

    @Test public void zeroAndOneHundredAreValidTargetsAndReadings() {
        for (int boundary : new int[]{0, 100}) {
            var plan = plan("2026-12-07 18:30", boundary, OptionalInt.of(boundary));
            assertEquals(OptionalInt.of(boundary), plan.observedCharge());
            assertEquals(List.of(), plan.warnings());
        }
    }

    @Test public void deadlinesAtOrBeforeNowNeverRollToTomorrow() {
        for (var deadline : List.of("2026-12-06 23:59", "2026-12-07 17:44", "2026-12-07 17:45")) {
            var plan = plan(deadline, 60, OptionalInt.of(70));
            assertEquals(List.of(EXPIRED), plan.warnings());
            assertEquals(List.of(REVIEW_DEADLINE, REVISE_DEADLINE), plan.steps());
        }
        var future = plan("2026-12-08 00:10", 60, OptionalInt.of(70));
        assertTrue(future.warnings().isEmpty());
        assertEquals(8, future.departure().getDayOfMonth());
    }

    @Test public void fiveMinuteBoundaryIsAReviewRuleNotAChargeEstimate() {
        var tooSoon = plan("2026-12-07 17:49", 60, OptionalInt.of(59));
        assertEquals(List.of(SHORT_REVIEW_WINDOW, LOW_CHARGE), tooSoon.warnings());
        assertEquals(List.of(REVIEW_DEADLINE, REVISE_DEADLINE), tooSoon.steps());
        var enoughReviewTime = plan("2026-12-07 17:50", 60, OptionalInt.of(59));
        assertEquals(List.of(LOW_CHARGE), enoughReviewTime.warnings());
        assertEquals(List.of(REVIEW_DEADLINE, CHARGE, RECHECK_CHARGE, CONFIRM_MANUALLY), enoughReviewTime.steps());
    }

    @Test public void malformedDeadlineAndMinimumAreRejectedWithoutTruncation() {
        for (var deadline : List.of("", "18:30", "2026-02-29 18:30", "2026-12-07 24:00",
                "2026-12-07 18:60", "2026-12-07 18:30:59", "2026-12-07 18:30+03:00")) {
            assertEquals(DEADLINE, DeparturePlanner.validate(deadline, "60", MOSCOW).error());
        }
        for (var minimum : List.of("", "-1", "101", "1000", "+60", "60%", "６０")) {
            assertEquals(MINIMUM, DeparturePlanner.validate("2026-12-07 18:30", minimum, MOSCOW).error());
        }
    }

    @Test public void skippedAndRepeatedLocalTimesAreRejectedAndElapsedTimeUsesActualOffsets() {
        var berlin = ZoneId.of("Europe/Berlin");
        assertEquals(NON_UNIQUE_DEADLINE, DeparturePlanner.validate("2026-03-29 02:20", "60", berlin).error());
        assertEquals(NON_UNIQUE_DEADLINE, DeparturePlanner.validate("2026-10-25 02:20", "60", berlin).error());
        var request = DeparturePlanner.validate("2026-03-29 03:02", "60", berlin);
        var beforeShift = ZonedDateTime.of(2026, 3, 29, 1, 58, 0, 0, berlin);
        assertEquals(List.of(SHORT_REVIEW_WINDOW),
                DeparturePlanner.plan(request, beforeShift, OptionalInt.of(70)).warnings());
    }
}
