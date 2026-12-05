package com.desmond.cloudcore;

import java.util.Map;
import java.util.Set;

import static com.desmond.cloudcore.IntentEngine.Disposition.CLARIFICATION_REQUIRED;
import static com.desmond.cloudcore.IntentEngine.Intent.NONE;
import static com.desmond.cloudcore.IntentEngine.Reason.*;

/** Diagnostic state for one follow-up. Holds only candidate IDs and a monotonic deadline. */
final class ContextualDialogue {
    static final long TTL_MS = 20_000;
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

    enum Event { SINGLE_TURN, OPENED, RESOLVED, CANCELLED, REFUSED }
    record Result(IntentEngine.Decision decision, Event event) {}

    private Set<IntentEngine.Intent> offered = Set.of();
    private long deadlineMs;

    Set<IntentEngine.Intent> offered(long nowMs) {
        if (!offered.isEmpty() && nowMs >= deadlineMs) reset();
        return offered;
    }

    void reset() {
        offered = Set.of();
        deadlineMs = 0;
    }

    Result turn(String transcript, IntentEngine.Decision semantic, long nowMs) {
        var options = offered(nowMs);
        reset();
        if (options.isEmpty()) {
            if (semantic.disposition() == CLARIFICATION_REQUIRED && semantic.choices().size() >= 2
                    && SUPPORTED.containsAll(semantic.choices())) {
                offered = semantic.choices();
                deadlineMs = nowMs + TTL_MS;
                return new Result(semantic, Event.OPENED);
            }
            return new Result(semantic, Event.SINGLE_TURN);
        }

        String body = IntentEngine.commandBody(transcript);
        if (body == null || (semantic.disposition() == IntentEngine.Disposition.REJECT
                && semantic.reason() != UNSUPPORTED_COMMAND)) {
            return new Result(semantic, Event.REFUSED);
        }
        if (body.equals("отмена")) return rejected(CONTEXT_CANCELLED, Event.CANCELLED);
        var choice = CHOICES.get(body);
        if (choice == null || !options.contains(choice)
                || (!semantic.intent().equals(NONE) && !semantic.intent().equals(choice))) {
            return rejected(CONTEXT_INVALID_CHOICE, Event.REFUSED);
        }
        return new Result(new IntentEngine.Decision(choice, CONTEXT_CHOICE), Event.RESOLVED);
    }

    private static Result rejected(IntentEngine.Reason reason, Event event) {
        return new Result(new IntentEngine.Decision(NONE, reason), event);
    }
}
