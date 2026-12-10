package com.desmond.gptwake;

import static com.desmond.gptwake.LocalExecutionEngine.Check.*;
import static com.desmond.gptwake.LocalExecutionEngine.OperationState.BLOCKED;
import static com.desmond.gptwake.LocalExecutionEngine.OperationState.COMPLETED;
import static com.desmond.gptwake.LocalExecutionEngine.OperationState.FAILED;
import static com.desmond.gptwake.LocalExecutionEngine.OperationState.PENDING;
import static com.desmond.gptwake.LocalExecutionEngine.OperationState.READY;
import static com.desmond.gptwake.LocalExecutionEngine.Source.*;
import static com.desmond.gptwake.LocalExecutionEngine.Status.*;
import static com.desmond.gptwake.OutcomeEvaluation.State.*;
import static org.junit.Assert.*;

import com.desmond.gptwake.LocalExecutionEngine.Observation;
import com.desmond.gptwake.LocalExecutionEngine.Operation;
import com.desmond.gptwake.LocalExecutionEngine.Receipt;
import com.desmond.gptwake.OutcomeEvaluation.Criteria;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.Test;

public class OutcomeEvaluationTest {
    static final long START = 1_800_000_000_000L;
    static final Instant NOW = Instant.ofEpochMilli(START + 5_000);
    static final UUID PLAN = UUID.randomUUID();

    static Criteria criteria(UUID id, int minimum, long version) {
        return new Criteria(CoreGoalSession.Goal.PREPARE_PHONE, PLAN, version, id,
                StrategyEvaluationEngine.Route.REQUIRED, NOW.plusSeconds(1200).atZone(ZoneOffset.UTC),
                minimum, DeparturePlanner.REVIEW_MINUTES, START);
    }

    static Receipt receipt(Criteria criteria, LocalExecutionEngine.Status status, Operation time, Operation battery) {
        return new Receipt(criteria.sessionId(), criteria.planId(), criteria.version(), status, List.of(time, battery,
                new Operation(VERIFY_LOCAL_EVIDENCE, PENDING, 0, Observation.pending())), status == LocalExecutionEngine.Status.CANCELLED);
    }

    static Operation time(long seconds) {
        return measured(DEPARTURE_TIME, DEVICE_CLOCK, START + 500, seconds, seconds >= 300);
    }

    static Operation battery(long charge, boolean accepted) {
        return measured(BATTERY, BATTERY_MANAGER, START + 1500, charge, accepted);
    }

    private static Operation measured(LocalExecutionEngine.Check check, LocalExecutionEngine.Source source,
                                      long start, long value, boolean accepted) {
        return new Operation(check, accepted ? COMPLETED : BLOCKED, start,
                new Observation(accepted ? LocalExecutionEngine.Result.VERIFIED : LocalExecutionEngine.Result.BLOCKED,
                        source, start + 100, value));
    }

    @Test public void measuredChargeBelowThresholdIsNotFailureAtDeparture() {
        var criteria = criteria(UUID.randomUUID(), 60, 1);
        var outcome = OutcomeEvaluation.evaluate(criteria, receipt(criteria, CHARGE_BLOCKED, time(300),
                battery(59, false)), NOW, false);
        assertEquals(CONFIRMED, outcome.timeCondition().state());
        assertEquals(NOT_MET, outcome.batteryCondition().state());
        assertEquals(59, outcome.batteryCondition().measurement().value());
        assertTrue(outcome.beforeDeparture());
        assertTrue(outcome.saveable());
    }

    @Test public void increasedChargeMayBlockExecutionWhileMeetingMinimum() {
        var criteria = criteria(UUID.randomUUID(), 60, 1);
        var outcome = OutcomeEvaluation.evaluate(criteria, receipt(criteria, CHARGE_BLOCKED, time(300),
                battery(61, false)), NOW, false);
        assertEquals(CHARGE_BLOCKED, outcome.status());
        assertEquals(CONFIRMED, outcome.batteryCondition().state());
    }

    @Test public void unknownAndWaitingAreDifferentAndInterruptionKeepsThePrefix() {
        var criteria = criteria(UUID.randomUUID(), 60, 1);
        var running = receipt(criteria, RUNNING, time(300), new Operation(BATTERY, READY, 0, Observation.pending()));
        var waiting = OutcomeEvaluation.evaluate(criteria, running, NOW, false);
        assertTrue(waiting.batteryCondition().awaiting());
        assertFalse(waiting.saveable());
        var interrupted = OutcomeEvaluation.evaluate(criteria, running, NOW, true);
        assertEquals(INTERRUPTED, interrupted.status());
        assertEquals(CONFIRMED, interrupted.timeCondition().state());
        assertEquals(UNKNOWN, interrupted.batteryCondition().state());
        assertFalse(interrupted.batteryCondition().awaiting());
        assertFalse(interrupted.saveable());
    }

    @Test public void noCriteriaOtherRunOrOtherVersionCannotSupplyConditionResults() {
        var criteria = criteria(UUID.randomUUID(), 60, 2);
        var receipt = receipt(criteria, CHECKS_PASSED, time(300), battery(60, true));
        assertNull(OutcomeEvaluation.evaluate(null, receipt, NOW, false));
        assertNull(OutcomeEvaluation.evaluate(criteria(UUID.randomUUID(), 60, 2), receipt, NOW, false));
        assertNull(OutcomeEvaluation.evaluate(criteria(criteria.sessionId(), 60, 3), receipt, NOW, false));
        var legacy = new Receipt(criteria.sessionId(), criteria.planId(), criteria.version(), CHECKS_PASSED,
                time(300).observation(), battery(60, true).observation(), false);
        assertNull(OutcomeEvaluation.evaluate(criteria, legacy, NOW, false));
        assertEquals(CONFIRMED, OutcomeEvaluation.evaluate(criteria, receipt, NOW, false).batteryCondition().state());
    }

    @Test public void staleClockFutureSampleWrongSourceAndAbsentChargeStayUnknown() {
        var criteria = criteria(UUID.randomUUID(), 60, 1);
        var invalidTime = measured(DEPARTURE_TIME, DEVICE_CLOCK, START - 1, 301, true);
        var futureCharge = measured(BATTERY, BATTERY_MANAGER, START + 10_000, 60, true);
        var wrongSource = measured(BATTERY, DEVICE_CLOCK, START + 1600, 60, true);
        var absent = new Operation(BATTERY, FAILED, START + 1500, Observation.unknown());
        assertEquals(UNKNOWN, OutcomeEvaluation.evaluate(criteria,
                receipt(criteria, CHECKS_PASSED, invalidTime, battery(60, true)), NOW, false).timeCondition().state());
        for (var charge : List.of(futureCharge, wrongSource, absent)) {
            assertEquals(UNKNOWN, OutcomeEvaluation.evaluate(criteria,
                    receipt(criteria, CHARGE_UNAVAILABLE, time(300), charge), NOW, false).batteryCondition().state());
        }
    }

    @Test public void elapsedTimeBeyondWindowDoesNotRetroactivelyChangeObservedValue() {
        var criteria = criteria(UUID.randomUUID(), 60, 1);
        var early = receipt(criteria, DEADLINE_BLOCKED, time(299),
                new Operation(BATTERY, PENDING, 0, Observation.pending()));
        var evaluated = OutcomeEvaluation.evaluate(criteria, early, NOW.plusSeconds(2400), false);
        assertEquals(NOT_MET, evaluated.timeCondition().state());
        assertEquals(START + 600, evaluated.timeCondition().measurement().receivedAtMs());
        assertEquals(UNKNOWN, evaluated.batteryCondition().state());
    }
}
