package com.desmond.hybridcore;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.desmond.hybridcore.IntentEngine.Disposition.CLARIFICATION_REQUIRED;
import static com.desmond.hybridcore.IntentEngine.Intent.NONE;
import static com.desmond.hybridcore.IntentEngine.Reason.*;

/** Main-thread state for one diagnostic follow-up and a bounded, text-free event history. */
final class ContextualDialogue {
    static final long TTL_MS = 20_000;
    static final long FINISH_GRACE_MS = 5_000;
    private static final long RESET_EVIDENCE_MS = 60_000;
    private static final int MAX_EVENTS = 384;
    private static final IntentEngine.Intent DATE = new IntentEngine.Intent("SHOW_DATE");
    private static final IntentEngine.Intent BATTERY = new IntentEngine.Intent("BATTERY_STATUS");
    private static final Map<String, IntentEngine.Intent> CHOICES = Map.of(
            "время", IntentEngine.Intent.SHOW_TIME,
            "дата", DATE, "дату", DATE,
            "заряд", BATTERY,
            "сообщения", IntentEngine.Intent.SMART_INBOX,
            "сообщение", IntentEngine.Intent.SMART_INBOX,
            "входящие", IntentEngine.Intent.SMART_INBOX);
    private static final Set<IntentEngine.Intent> SUPPORTED = Set.copyOf(CHOICES.values());

    enum Event { SINGLE_TURN, OPENED, RESOLVED, CANCELLED, REFUSED, NO_PENDING_REPLY, STALE_REPLY }
    enum End { RESOLVED, CANCELLED, TIMEOUT, BACKGROUND, REFUSED, MANUAL_RESET, MODE_CHANGED }
    enum Phase { OPENED, CAPTURE_REQUESTED, CAPTURE_READY, STOP_REQUESTED, CLIP_READY, CAPTURE_FAILED, ASR_STARTED, ASR_FAILED, RESULTS, FINISHED, REPLY_AFTER_END, STALE_RESULT }
    record Result(IntentEngine.Decision decision, Event event, End priorEnd) {}
    record Ticket(long id, long openedMs) {}
    record Status(Set<IntentEngine.Intent> offered, long remainingMs, boolean finishing, End lastEnd) {}
    record Entry(long sessionId, long offsetMs, Phase phase, End end, IntentEngine.Reason reason) {}
    record Trace(List<Entry> events, Map<End, Long> endings, long dropped, long revision) {}

    private record Completion(Ticket key, End end, long closedMs) {}
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private final EnumMap<End, Long> endings = new EnumMap<>(End.class);
    private Set<IntentEngine.Intent> offered = Set.of();
    private Ticket current;
    private boolean bound;
    private Completion last;
    private long nextId, dropped, revision;

    Status status(long now) {
        expire(now);
        if (current == null) return new Status(Set.of(), 0, false, last == null ? null : last.end());
        long replyDeadline = current.openedMs() + TTL_MS;
        return now < replyDeadline
                ? new Status(offered, replyDeadline - now, false, null)
                : new Status(offered, deadline() - now, true, null);
    }

    Ticket captureRequested(long now) {
        expire(now);
        if (current == null || bound) return null;
        log(current, now, Phase.CAPTURE_REQUESTED, null, null);
        return current;
    }

    void captureReady(Ticket ticket, long now) {
        expire(now);
        if (ticket == null || ticket != current || bound) return;
        bound = true;
        log(current, now, Phase.CAPTURE_READY, null, null);
    }

    void progress(Ticket ticket, long now, Phase phase) {
        expire(now);
        if (matches(ticket)) log(ticket, now, phase, null, null);
    }

    void abandon(Ticket ticket, long now, Phase phase) {
        expire(now);
        if (ticket != null && ticket == current) {
            if (phase != null) log(ticket, now, phase, null, null);
            close(End.REFUSED, now);
        }
    }

    void end(End reason, long now) {
        expire(now);
        if (current != null) close(reason, now);
    }

    void clearHistory() {
        entries.clear();
        endings.clear();
        last = null;
        dropped = revision = nextId = 0;
    }

    Trace trace() {
        return new Trace(List.copyOf(entries), Map.copyOf(endings), dropped, revision);
    }

    Result turn(Ticket ticket, String transcript, IntentEngine.Decision semantic, long now) {
        expire(now);
        String body = IntentEngine.commandBody(transcript);
        var choice = body == null ? null : CHOICES.get(body);
        boolean cancel = "отмена".equals(body);
        boolean exactReply = choice != null || cancel;
        if (ticket == null && current == null) {
            var previous = takeCompletion(now);
            if (exactReply) {
                return afterEnd(previous, now, Event.NO_PENDING_REPLY, CONTEXT_NO_PENDING);
            }
            if (semantic.disposition() == CLARIFICATION_REQUIRED && semantic.choices().size() >= 2
                    && SUPPORTED.containsAll(semantic.choices())) {
                current = new Ticket(++nextId, now);
                offered = semantic.choices();
                log(current, now, Phase.OPENED, null, null);
                return new Result(semantic, Event.OPENED, null);
            }
            return new Result(semantic, Event.SINGLE_TURN, null);
        }
        if (!matches(ticket)) {
            if (ticket != null) log(ticket, now, Phase.STALE_RESULT, null, CONTEXT_STALE_REPLY);
            var previous = last != null && last.key() == ticket ? takeCompletion(now) : null;
            return afterEnd(exactReply ? previous : null, now, Event.STALE_REPLY, CONTEXT_STALE_REPLY);
        }

        if (body == null || (semantic.disposition() == IntentEngine.Disposition.REJECT
                && semantic.reason() != UNSUPPORTED_COMMAND)) {
            return finish(End.REFUSED, Event.REFUSED, new IntentEngine.Decision(NONE, semantic.reason()), now);
        }
        if (cancel) return finish(End.CANCELLED, Event.CANCELLED, refusal(CONTEXT_CANCELLED), now);
        if (choice == null || !offered.contains(choice)
                || (!semantic.intent().equals(NONE) && !semantic.intent().equals(choice))) {
            return finish(End.REFUSED, Event.REFUSED, refusal(CONTEXT_INVALID_CHOICE), now);
        }
        return finish(End.RESOLVED, Event.RESOLVED, new IntentEngine.Decision(choice, CONTEXT_CHOICE), now);
    }

    private boolean matches(Ticket ticket) {
        return ticket != null && ticket == current && bound;
    }

    private long deadline() {
        return current.openedMs() + TTL_MS + (bound ? FINISH_GRACE_MS : 0);
    }

    private void expire(long now) {
        if (current != null && now >= deadline()) close(End.TIMEOUT, deadline());
    }

    private void close(End reason, long now) {
        log(current, now, Phase.FINISHED, reason, null);
        endings.merge(reason, 1L, Long::sum);
        last = new Completion(current, reason, now);
        current = null;
        offered = Set.of();
        bound = false;
    }

    private Completion takeCompletion(long now) {
        var previous = last;
        last = null;
        return previous != null && now - previous.closedMs() <= RESET_EVIDENCE_MS ? previous : null;
    }

    private Result afterEnd(Completion previous, long now, Event event, IntentEngine.Reason reason) {
        if (previous != null) log(previous.key(), now, Phase.REPLY_AFTER_END, previous.end(), reason);
        return new Result(refusal(reason), event, previous == null ? null : previous.end());
    }

    private Result finish(End end, Event event, IntentEngine.Decision decision, long now) {
        log(current, now, Phase.RESULTS, null, decision.reason());
        close(end, now);
        return new Result(decision, event, null);
    }

    private static IntentEngine.Decision refusal(IntentEngine.Reason reason) {
        return new IntentEngine.Decision(NONE, reason);
    }

    private void log(Ticket ticket, long now, Phase phase, End end, IntentEngine.Reason reason) {
        if (entries.size() == MAX_EVENTS) {
            entries.removeFirst();
            dropped++;
        }
        revision++;
        entries.addLast(new Entry(ticket.id(), now - ticket.openedMs(), phase, end, reason));
    }
}
