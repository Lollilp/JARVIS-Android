package com.desmond.hybridcore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.LongSupplier;
import org.json.JSONException;

/** Host-only adapter for one clarification. It has no executor or audio and network APIs. */
final class ContextSpike {
    enum Choice {
        SHOW_TIME("время"), SHOW_DATE("дату"), BATTERY_STATUS("заряд");

        private final String label;

        Choice(String label) { this.label = label; }
    }

    enum Decision { CLARIFICATION_REQUIRED, RESOLVED, REJECTED, CANCELLED, TIMEOUT, RESET, IGNORED }
    enum Reason {
        CORE, NO_CLARIFICATION, TOO_FEW_CHOICES, DECODER_DISAGREEMENT, ROUTE_RESERVED, ROUTE_UNAVAILABLE,
        LOCKED, BACKGROUND, STOPPED, MANUAL_RESET, TTS_FAILED, ASR_FAILED, STALE_CALLBACK
    }
    enum Route { CLEAR, RESERVED, UNKNOWN }
    enum Reset { LOCKED, BACKGROUND, STOPPED, MANUAL_RESET }

    // Tokens are capabilities only for this adapter instance and generation.
    static final class Prompt {
        private final long generation;
        private final List<Choice> choices;

        private Prompt(long generation, List<Choice> choices) {
            this.generation = generation;
            this.choices = List.copyOf(choices);
        }

        List<Choice> choices() { return choices; }

        String question() {
            var labels = choices.stream().map(choice -> choice.label).toList();
            String beginning = String.join(", ", labels.subList(0, labels.size() - 1));
            String last = labels.get(labels.size() - 1);
            return Character.toUpperCase(beginning.charAt(0)) + beginning.substring(1) + " или " + last + ", сэр?";
        }
    }

    static final class Capture {
        private final long generation;
        private final ContextualDialogue.Ticket ticket;
        private boolean ready;

        private Capture(long generation, ContextualDialogue.Ticket ticket) {
            this.generation = generation;
            this.ticket = ticket;
        }
    }

    record Result(Decision decision, Reason reason, IntentEngine.Reason guard, Choice choice, Prompt prompt) {}

    private final IntentEngine engine;
    private final ContextualDialogue dialogue = new ContextualDialogue();
    private final Set<Choice> available;
    private final LongSupplier clock;
    private final EnumSet<Reset> blockers = EnumSet.noneOf(Reset.class);
    private long generation;
    private boolean promptPlayed;
    private Prompt prompt;
    private Capture capture;

    static IntentEngine loadV7(Path assets) throws IOException, JSONException, GeneralSecurityException {
        try (var contract = Files.newInputStream(assets.resolve(HybridCore.CONTRACT_ASSET));
             var bundle = Files.newInputStream(assets.resolve(HybridCore.LIBRARY_ASSET))) {
            var engine = SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(),
                    bundle.readNBytes(SignedLibraryUpdate.MAX_BUNDLE_BYTES + 1), CommandLibrary.load(contract));
            if (engine.libraryVersion != HybridCore.LIBRARY_VERSION) {
                throw new GeneralSecurityException("Expected signed V7");
            }
            return engine;
        }
    }

    ContextSpike(IntentEngine engine, Set<Choice> available, LongSupplier monotonicClock) {
        this.engine = engine;
        this.available = Set.copyOf(available);
        this.clock = monotonicClock;
    }

    synchronized Capture beginRequest() {
        if (!blockers.isEmpty() || expire(clock.getAsLong()) || prompt != null || capture != null) return null;
        capture = new Capture(generation, null);
        return capture;
    }

    synchronized Result promptFinished(Prompt token, boolean played) {
        if (token == null || token != prompt || token.generation != generation || promptPlayed) return ignored();
        long now = clock.getAsLong();
        if (expire(now)) return terminal(Decision.TIMEOUT, null);
        if (!played) return refuse(Reason.TTS_FAILED, now);
        promptPlayed = true;
        return null;
    }

    synchronized Capture beginReply(Prompt token) {
        if (token == null || token != prompt || token.generation != generation || !promptPlayed || capture != null) return null;
        long now = clock.getAsLong();
        if (expire(now)) return null;
        var ticket = dialogue.captureRequested(now);
        if (ticket == null) return null;
        capture = new Capture(generation, ticket);
        return capture;
    }

    synchronized boolean captureReady(Capture token) {
        if (!owns(token) || token.ready) return false;
        long now = clock.getAsLong();
        if (expire(now)) return false;
        if (token.ticket != null) dialogue.captureReady(token.ticket, now);
        token.ready = true;
        return true;
    }

    synchronized Result captureFailed(Capture token) {
        if (!owns(token)) return ignored();
        long now = clock.getAsLong();
        if (expire(now)) return terminal(Decision.TIMEOUT, null);
        return refuse(Reason.ASR_FAILED, now);
    }

    synchronized Result recognize(Capture token, String free, String restricted, Route route) {
        if (!owns(token) || !token.ready) return ignored();
        long now = clock.getAsLong();
        if (expire(now)) return terminal(Decision.TIMEOUT, null);
        if (route != Route.CLEAR) {
            return refuse(route == Route.RESERVED ? Reason.ROUTE_RESERVED : Reason.ROUTE_UNAVAILABLE, now);
        }
        if (free == null || restricted == null) return refuse(Reason.ASR_FAILED, now);

        var outcomes = engine.evaluate(free, IntentEngine.DEFAULT_THRESHOLD);
        var morphology = outcomes[IntentEngine.Profile.MORPHOLOGICAL.ordinal()].decision();
        var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
        if (semantic.disposition() == IntentEngine.Disposition.REJECT
                && semantic.reason() != IntentEngine.Reason.UNSUPPORTED_COMMAND) {
            return refuse(semantic.reason(), now);
        }
        // The harness supplies two texts for this exact capture. A restricted result by itself
        // cannot carry a command, and a fuzzy profile is never used as evidence.
        var body = IntentEngine.commandBody(free);
        if (body == null || !Objects.equals(body, IntentEngine.commandBody(restricted))) {
            return refuse(Reason.DECODER_DISAGREEMENT, now);
        }

        now = clock.getAsLong();
        if (expire(now)) return terminal(Decision.TIMEOUT, null);
        capture = null; // Consume before evaluating the next state.
        if (token.ticket == null) {
            if (morphology.reason() != IntentEngine.Reason.UNSUPPORTED_COMMAND
                    || semantic.disposition() != IntentEngine.Disposition.CLARIFICATION_REQUIRED) {
                return new Result(Decision.REJECTED, Reason.NO_CLARIFICATION, semantic.reason(), null, null);
            }
            var choices = Arrays.stream(Choice.values()).filter(available::contains)
                    .filter(choice -> semantic.choices().contains(asIntent(choice))).toList();
            if (choices.size() < 2) return refuse(Reason.TOO_FEW_CHOICES, now);
            var filtered = new IntentEngine.Decision(IntentEngine.Intent.NONE, semantic.reason(),
                    Set.copyOf(choices.stream().map(ContextSpike::asIntent).toList()));
            var context = dialogue.turn(null, free, filtered, now);
            var result = HybridIntelligenceRouter.route(outcomes, context, false);
            if (context.event() != ContextualDialogue.Event.OPENED
                    || result.disposition() != HybridIntelligenceRouter.Disposition.CLARIFICATION_REQUIRED) {
                return refuse(result.detail(), now);
            }
            prompt = new Prompt(generation, choices);
            return new Result(Decision.CLARIFICATION_REQUIRED, Reason.CORE, result.detail(), null, prompt);
        }

        var context = dialogue.turn(token.ticket, free, semantic, now);
        var result = HybridIntelligenceRouter.route(outcomes, context, false);
        var exact = prompt.choices().stream().filter(choice -> asIntent(choice).equals(result.intent()))
                .findFirst().orElse(null);
        clearTokens();
        if (context.event() == ContextualDialogue.Event.RESOLVED
                && result.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT && exact != null) {
            return new Result(Decision.RESOLVED, Reason.CORE, result.detail(), exact, null);
        }
        return terminal(context.event() == ContextualDialogue.Event.CANCELLED ? Decision.CANCELLED : Decision.REJECTED,
                result.detail());
    }

    synchronized Result poll() {
        return expire(clock.getAsLong()) ? terminal(Decision.TIMEOUT, null) : null;
    }

    synchronized Result reset(Reset cause) {
        if (cause != Reset.MANUAL_RESET) blockers.add(cause);
        dialogue.end(switch (cause) {
            case BACKGROUND -> ContextualDialogue.End.BACKGROUND;
            case LOCKED, STOPPED -> ContextualDialogue.End.MODE_CHANGED;
            case MANUAL_RESET -> ContextualDialogue.End.MANUAL_RESET;
        }, clock.getAsLong());
        clearTokens();
        return new Result(Decision.RESET, Reason.valueOf(cause.name()), null, null, null);
    }

    synchronized void resume(Reset cleared) { blockers.remove(cleared); }

    private static IntentEngine.Intent asIntent(Choice choice) {
        return new IntentEngine.Intent(choice.name());
    }

    private boolean owns(Capture token) {
        return token != null && token == capture && token.generation == generation;
    }

    private boolean expire(long now) {
        if (prompt == null || !dialogue.status(now).offered().isEmpty()) return false;
        clearTokens();
        return true;
    }

    private Result refuse(Reason reason, long now) {
        dialogue.end(ContextualDialogue.End.REFUSED, now);
        clearTokens();
        return new Result(Decision.REJECTED, reason, null, null, null);
    }

    private Result refuse(IntentEngine.Reason guard, long now) {
        dialogue.end(ContextualDialogue.End.REFUSED, now);
        clearTokens();
        return terminal(Decision.REJECTED, guard);
    }

    private void clearTokens() {
        generation++;
        prompt = null;
        promptPlayed = false;
        capture = null;
    }

    private static Result ignored() {
        return new Result(Decision.IGNORED, Reason.STALE_CALLBACK, null, null, null);
    }

    private static Result terminal(Decision decision, IntentEngine.Reason guard) {
        return new Result(decision, Reason.CORE, guard, null, null);
    }
}
