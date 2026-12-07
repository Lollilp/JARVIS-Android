package com.desmond.gptwake;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.OptionalInt;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

import static com.desmond.gptwake.CoreConfirmedAction.Outcome.*;
import static org.junit.Assert.*;

public class CoreConfirmedActionTest {
    private static final Instant START = Instant.parse("2026-12-07T14:00:00Z");
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger readings = new AtomicInteger();
    private long elapsed;
    private Instant now = START;
    private Object listening = new Object();
    private long communicationEpoch;
    private CoreConfirmedAction.Outcome blocked;
    private OptionalInt charge = OptionalInt.of(40);
    private Runnable duringRead = () -> {};
    private MediaTimeControl.Result timerResult = MediaTimeControl.Result.REQUESTED;
    private boolean throwFromClock;
    private final CoreConfirmedAction action = new CoreConfirmedAction(
            Clock.fixed(START, ZoneOffset.UTC),
            () -> elapsed, this::readiness, this::readCharge, this::send);

    private final CoreConfirmedAction withChangingWall = new CoreConfirmedAction(
            new Clock() {
                @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
                @Override public Clock withZone(ZoneId zone) {
                    return Clock.fixed(now, zone);
                }
                @Override public Instant instant() { return now; }
            }, () -> elapsed, this::readiness, this::readCharge, this::send);

    @Test public void featureRequiresPlanningAndPausedTelegram() {
        assertEquals(BuildConfig.CORE_CONFIRMED_ACTION && BuildConfig.CORE_PLANNING
                && !BuildConfig.TELEGRAM_ENABLED, CoreConfirmedAction.enabled());
    }

    @Test public void planAndProposalDoNotDispatchAndConfirmationSendsOnce() {
        var plan = usePlan(action, 600, OptionalInt.of(40));
        assertTrue(action.canRequest(plan));
        assertEquals(0, readings.get());
        assertEquals(0, requests.get());
        var token = offer(action, plan);
        assertEquals(0, readings.get());
        assertEquals(0, requests.get());
        assertEquals(STALE, action.propose(plan).outcome());
        assertEquals(SENT, action.confirm(token));
        assertFalse(action.canRequest(plan));
        assertEquals(STALE, action.confirm(token));
        assertEquals(STALE, action.propose(plan).outcome());
        assertEquals(1, readings.get());
        assertEquals(1, requests.get());
    }

    @Test public void rejectsMissingChargeThresholdMetAndInsufficientInitialTime() {
        for (var snapshot : List.of(OptionalInt.empty(), OptionalInt.of(60), OptionalInt.of(62))) {
            assertEquals(INELIGIBLE, action.propose(usePlan(action, 600, snapshot)).outcome());
        }
        assertEquals(INELIGIBLE, action.propose(usePlan(action, 599, charge)).outcome());
        assertNoCallOrRead();
    }

    @Test public void cancellationAndOldCallbacksDoNotConsumeNewOffer() {
        var plan = usePlan(action, 900, charge);
        var old = offer(action, plan);
        assertTrue(action.cancel(old));
        var fresh = offer(action, plan);
        assertFalse(action.cancel(old));
        assertEquals(STALE, action.confirm(old));
        assertNoCallOrRead();
        assertEquals(SENT, action.confirm(fresh));
        assertEquals(1, requests.get());
    }

    @Test public void elapsedTimeExpiresAtExactBoundaryAndRenderingCannotSend() {
        var plan = usePlan(action, 900, charge);
        var old = offer(action, plan);
        elapsed = 44_999;
        assertFalse(action.expire(old));
        elapsed = 45_000;
        assertEquals(EXPIRED, action.confirm(old));
        assertNoCallOrRead();
        var fresh = offer(action, plan);
        elapsed += 45_000;
        assertFalse(action.expire(old));
        assertTrue(action.expire(fresh));
        assertEquals(STALE, action.confirm(fresh));
        assertNoCallOrRead();
    }

    @Test public void monotonicWindowAllowsConfirmationJustBeforeExpiry() {
        var token = offer(action, usePlan(action, 900, charge));
        elapsed = 44_999;
        assertEquals(SENT, action.confirm(token));
        assertEquals(1, requests.get());
    }

    @Test public void wallTimeIsRecheckedAfterProposalAndAfterBatteryRead() {
        var plan = usePlan(withChangingWall, 601, charge);
        var token = offer(withChangingWall, plan);
        now = START.plusSeconds(1).plusNanos(1);
        assertEquals(TOO_LATE, withChangingWall.confirm(token));
        assertEquals(TOO_LATE, withChangingWall.propose(plan).outcome());
        assertNoCallOrRead();

        now = START;
        var retry = offer(withChangingWall, plan);
        duringRead = () -> now = START.plusSeconds(2);
        assertEquals(TOO_LATE, withChangingWall.confirm(retry));
        assertEquals(0, requests.get());
    }

    @Test public void rollingWallClockBackBeforeSnapshotIsNotAccepted() {
        var token = offer(withChangingWall, usePlan(withChangingWall, 900, charge));
        now = START.minusSeconds(1);
        assertEquals(TOO_LATE, withChangingWall.confirm(token));
        assertNoCallOrRead();
    }

    @Test public void editsDiscardRegenerationAndSessionChangesInvalidateProposal() {
        var plan = usePlan(action, 900, charge);
        var edited = offer(action, plan);
        action.replacePlan(null);
        assertEquals(STALE, action.confirm(edited));
        var regenerated = usePlan(action, 900, charge);
        assertEquals(plan, regenerated);
        assertNotSame(plan, regenerated);
        var old = offer(action, regenerated);
        var next = usePlan(action, 900, charge);
        assertEquals(STALE, action.confirm(old));
        var otherSession = offer(action, next);
        var recreated = usePlan(withChangingWall, 900, charge);
        assertEquals(STALE, withChangingWall.confirm(otherSession));
        assertTrue(withChangingWall.canRequest(recreated));
        listening = new Object();
        assertEquals(STALE, action.confirm(otherSession));
        assertNoCallOrRead();
    }

    @Test public void lockBackgroundStopCommunicationAndPermissionsDenyBeforeAndAfterProposal() {
        for (var reason : List.of(DISABLED, UI_UNAVAILABLE, LISTENING_REQUIRED, COMMUNICATION,
                TIMER_DISABLED, PERMISSION)) {
            var plan = usePlan(action, 900, charge);
            blocked = reason;
            var refused = action.propose(plan);
            assertEquals(reason, refused.outcome());
            assertNull(refused.proposal());
            blocked = null;
            var token = offer(action, plan);
            blocked = reason;
            assertEquals(reason, action.confirm(token));
            blocked = null;
            assertEquals(STALE, action.confirm(token));
        }
        assertNoCallOrRead();
    }

    @Test public void communicationStartingAndEndingBeforeConfirmationStillInvalidates() {
        var token = offer(action, usePlan(action, 900, charge));
        communicationEpoch++;
        assertEquals(COMMUNICATION, action.confirm(token));
        assertNoCallOrRead();
    }

    @Test public void lossOfForegroundAndExpiryDuringBatteryReadPreventDispatch() {
        var plan = usePlan(action, 900, charge);
        var token = offer(action, plan);
        duringRead = () -> blocked = UI_UNAVAILABLE;
        assertEquals(UI_UNAVAILABLE, action.confirm(token));
        blocked = null;
        var newToken = offer(action, plan);
        duringRead = () -> elapsed += 45_000;
        assertEquals(EXPIRED, action.confirm(newToken));
        assertEquals(0, requests.get());
    }

    @Test public void finalCheckRejectsPlanDiscardDuringBatteryRead() {
        var token = offer(action, usePlan(action, 900, charge));
        duringRead = () -> action.replacePlan(null);
        assertEquals(STALE, action.confirm(token));
        assertEquals(0, requests.get());
    }

    @Test public void changesToChargeEvenBelowThresholdAndUnknownReadingRequireRegeneration() {
        var plan = usePlan(action, 900, charge);
        for (var updated : List.of(OptionalInt.of(41), OptionalInt.of(65), OptionalInt.empty())) {
            var token = offer(action, plan);
            charge = updated;
            assertEquals(REGENERATE, action.confirm(token));
            assertEquals(STALE, action.confirm(token));
        }
        assertEquals(0, requests.get());
    }

    @Test public void noHandlerPermissionDuplicateAndClockFailuresDoNotRearm() {
        var results = new MediaTimeControl.Result[] {
                MediaTimeControl.Result.UNAVAILABLE, MediaTimeControl.Result.PERMISSION,
                MediaTimeControl.Result.DUPLICATE, MediaTimeControl.Result.LOCKED, MediaTimeControl.Result.FAILED
        };
        var outcomes = new CoreConfirmedAction.Outcome[] {
                CLOCK_UNAVAILABLE, PERMISSION, DUPLICATE, UI_UNAVAILABLE, FAILED
        };
        for (int i = 0; i < results.length; i++) {
            timerResult = results[i];
            var plan = usePlan(action, 900, charge);
            var token = offer(action, plan);
            assertEquals(outcomes[i], action.confirm(token));
            assertEquals(STALE, action.confirm(token));
            assertEquals(STALE, action.propose(plan).outcome());
        }
        throwFromClock = true;
        var plan = usePlan(action, 900, charge);
        var token = offer(action, plan);
        assertEquals(FAILED, action.confirm(token));
        assertEquals(STALE, action.confirm(token));
        assertEquals(STALE, action.propose(plan).outcome());
        assertEquals(results.length + 1, requests.get());
    }

    @Test public void twoConfirmationsOfTheSameProposalInvokeExecutorExactlyOnce() throws Exception {
        var token = offer(action, usePlan(action, 900, charge));
        var threads = Executors.newFixedThreadPool(2);
        try {
            Callable<CoreConfirmedAction.Outcome> confirm = () -> action.confirm(token);
            var outcomes = threads.invokeAll(List.of(confirm, confirm));
            var first = outcomes.get(0).get();
            var second = outcomes.get(1).get();
            assertTrue(first == SENT && second == STALE || first == STALE && second == SENT);
            assertEquals(1, requests.get());
        } finally {
            threads.shutdownNow();
        }
    }

    private CoreConfirmedAction.Readiness readiness() {
        return blocked != null ? CoreConfirmedAction.Readiness.blocked(blocked)
                : CoreConfirmedAction.Readiness.ready(listening, communicationEpoch);
    }

    private OptionalInt readCharge() {
        readings.incrementAndGet();
        duringRead.run();
        return charge;
    }

    private MediaTimeControl.Result send(int seconds) {
        assertEquals(300, seconds);
        requests.incrementAndGet();
        if (throwFromClock) throw new IllegalStateException("clock rejected request");
        return timerResult;
    }

    private void assertNoCallOrRead() {
        assertEquals(0, readings.get());
        assertEquals(0, requests.get());
    }

    private static DeparturePlanner.Plan usePlan(CoreConfirmedAction action, long seconds, OptionalInt snapshot) {
        var captured = ZonedDateTime.ofInstant(START, ZoneOffset.UTC);
        var plan = DeparturePlanner.plan(new DeparturePlanner.Request(captured.plusSeconds(seconds), 60, null),
                captured, snapshot);
        action.replacePlan(plan);
        return plan;
    }

    private static CoreConfirmedAction.Proposal offer(CoreConfirmedAction action, DeparturePlanner.Plan plan) {
        var offer = action.propose(plan);
        assertEquals(READY, offer.outcome());
        assertNotNull(offer.proposal());
        return offer.proposal();
    }
}
