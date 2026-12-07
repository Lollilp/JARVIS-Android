package com.desmond.hybridcore;

import java.util.List;
import java.util.Set;

/** Narrow dialogue interface for verified, whole-segment input. It never executes an action. */
public final class ReadOnlyDialogue {
    public enum Choice { SHOW_TIME, SHOW_DATE }
    public enum Utterance {
        ASK("джарвис подскажи актуальные сведения", false),
        ASK_ALTERNATIVE("джарвис уточни свежую информацию", false),
        TIME("джарвис время", true), DATE("джарвис дату", true), CANCEL("джарвис отмена", true);

        public final String phrase;
        final boolean reply;

        Utterance(String phrase, boolean reply) {
            this.phrase = phrase;
            this.reply = reply;
        }

        public static Utterance exact(String phrase, boolean reply) {
            for (var value : values()) if (value.reply == reply && value.phrase.equals(phrase)) return value;
            return null;
        }
    }

    public static final class Prompt {
        private final long opened;
        private final long previousMicrophone;

        private Prompt(long opened, long previousMicrophone) {
            this.opened = opened;
            this.previousMicrophone = previousMicrophone;
        }
        public List<Choice> choices() { return List.of(Choice.SHOW_TIME, Choice.SHOW_DATE); }
        public long replyDeadline() { return opened + ContextualDialogue.TTL_MS; }
        public long hardDeadline() { return replyDeadline() + ContextualDialogue.FINISH_GRACE_MS; }
    }

    /** A single microphone generation and a single opening/reply phase. */
    public static final class Capture {
        private final ReadOnlyDialogue owner;
        private final long epoch;
        private final long microphone;
        private final boolean reply;

        private Capture(ReadOnlyDialogue owner, long epoch, long microphone, boolean reply) {
            this.owner = owner;
            this.epoch = epoch;
            this.microphone = microphone;
            this.reply = reply;
        }

        public long microphone() { return microphone; }
        public boolean reply() { return reply; }
    }

    public enum End { RESOLVED, CANCELLED, REJECTED, STALE }
    public record Reply(End end, Choice choice) {}

    private static final Set<IntentEngine.Intent> SAFE = Set.of(IntentEngine.Intent.SHOW_TIME,
            new IntentEngine.Intent("SHOW_DATE"));
    private final IntentEngine engine;
    private final ContextualDialogue dialogue = new ContextualDialogue();
    private long epoch;
    private Prompt prompt;
    private ContextualDialogue.Ticket requested;
    private long readyMicrophone = -1;
    private Capture ready;

    ReadOnlyDialogue(IntentEngine engine) { this.engine = engine; }

    /** Called at VAD onset. An already live microphone alone does not earn grace. */
    public synchronized Capture capture(long microphone, long now) {
        expire(now);
        if (prompt == null) return new Capture(this, epoch, microphone, false);
        if (ready != null || requested == null || microphone != readyMicrophone) return null;
        dialogue.captureReady(requested, now);
        ready = new Capture(this, epoch, microphone, true);
        return ready;
    }

    public synchronized Prompt open(Capture capture, Utterance verified, long now) {
        expire(now);
        if (capture == null || capture.owner != this || capture.epoch != epoch || capture.reply || prompt != null
                || verified == null || verified.reply) return null;
        epoch++;
        var outcomes = engine.evaluate(verified.phrase, IntentEngine.DEFAULT_THRESHOLD);
        var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
        var morphology = outcomes[IntentEngine.Profile.MORPHOLOGICAL.ordinal()].decision();
        if (morphology.reason() != IntentEngine.Reason.UNSUPPORTED_COMMAND
                || semantic.disposition() != IntentEngine.Disposition.CLARIFICATION_REQUIRED
                || !semantic.choices().containsAll(SAFE)) return null;
        var filtered = new IntentEngine.Decision(IntentEngine.Intent.NONE, semantic.reason(), SAFE);
        var context = dialogue.turn(null, verified.phrase, filtered, now);
        var result = HybridIntelligenceRouter.route(outcomes, context, false);
        if (context.event() != ContextualDialogue.Event.OPENED
                || result.disposition() != HybridIntelligenceRouter.Disposition.CLARIFICATION_REQUIRED) {
            reset(now);
            return null;
        }
        prompt = new Prompt(now, capture.microphone);
        return prompt;
    }

    public synchronized boolean needsPlayback(Prompt expected, long now) {
        expire(now);
        return expected != null && expected == prompt && requested == null;
    }

    /** Called only after successful playback of this prompt. This does not arm grace. */
    public synchronized boolean requestCapture(Prompt expected, long now) {
        if (!needsPlayback(expected, now)) return false;
        requested = dialogue.captureRequested(now);
        return requested != null;
    }

    /** Called only once the new recorder has delivered input and is live. */
    public synchronized boolean captureReady(long microphone, long now) {
        expire(now);
        if (prompt == null || requested == null || readyMicrophone >= 0 || microphone <= prompt.previousMicrophone)
            return false;
        readyMicrophone = microphone;
        return true;
    }

    /** Null means the current reply was not an eligible or verified exact phrase. */
    public synchronized Reply reply(Capture capture, Utterance verified, long now) {
        expire(now);
        if (capture == null || capture != ready) return new Reply(End.STALE, null);
        if (verified == null || !verified.reply) {
            reset(now);
            return new Reply(End.REJECTED, null);
        }
        var outcomes = engine.evaluate(verified.phrase, IntentEngine.DEFAULT_THRESHOLD);
        var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
        var context = dialogue.turn(requested, verified.phrase, semantic, now);
        var result = HybridIntelligenceRouter.route(outcomes, context, false);
        clear();
        if (context.event() == ContextualDialogue.Event.CANCELLED) return new Reply(End.CANCELLED, null);
        if (context.event() == ContextualDialogue.Event.RESOLVED
                && result.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT) {
            if (verified == Utterance.TIME && IntentEngine.Intent.SHOW_TIME.equals(result.intent()))
                return new Reply(End.RESOLVED, Choice.SHOW_TIME);
            if (verified == Utterance.DATE && "SHOW_DATE".equals(result.intent().id()))
                return new Reply(End.RESOLVED, Choice.SHOW_DATE);
        }
        return new Reply(End.REJECTED, null);
    }

    public synchronized void expire(Prompt expected, long now) {
        if (expected == prompt) expire(now);
    }

    public synchronized void reset(long now) {
        dialogue.end(ContextualDialogue.End.MANUAL_RESET, now);
        clear();
    }

    private void expire(long now) {
        if (prompt != null && dialogue.status(now).offered().isEmpty()) clear();
    }

    private void clear() {
        epoch++;
        prompt = null;
        requested = null;
        readyMicrophone = -1;
        ready = null;
    }
}
