package com.desmond.hybridcore;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.GeneralSecurityException;
import org.json.JSONException;

/** Offline, diagnostic-only API. Its result contains no raw text, I/O handles or executor. */
public final class HybridCore {
    public static final int LIBRARY_VERSION = 7;
    public static final String CONTRACT_ASSET = "hybrid-core/command-contract.json";
    public static final String LIBRARY_ASSET = "hybrid-core/library-v7.jarlib";
    public static final String BATTERY_REQUEST = "джарвис заряд батареи";

    public enum End { STREAM_RESET, CANCELLED, ASR_FAILED }
    public enum ReadOnlyIntent { SHOW_TIME, SHOW_DATE, BATTERY_STATUS }
    public record Assessment(String decision, String intent, String reason, String guard, String dialogueEvent) {}

    public static final class Turn {
        private final ContextualDialogue.Ticket ticket;
        private final long generation;
        private boolean used;

        private Turn(ContextualDialogue.Ticket ticket, long generation) {
            this.ticket = ticket;
            this.generation = generation;
        }
    }

    private final IntentEngine engine;

    private HybridCore(IntentEngine engine) { this.engine = engine; }

    public static HybridCore open(InputStream contract, InputStream signedV7)
            throws IOException, GeneralSecurityException, JSONException {
        var base = CommandLibrary.load(contract);
        var bytes = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        for (int n; (n = signedV7.read(chunk)) != -1;) {
            if (bytes.size() + n > SignedLibraryUpdate.MAX_BUNDLE_BYTES) throw new IOException("V7 asset is too large");
            bytes.write(chunk, 0, n);
        }
        byte[] packageBytes = bytes.toByteArray();
        var engine = SignedLibraryUpdate.verify(SignedLibraryUpdate.trustedKey(), packageBytes, base);
        if (engine.libraryVersion != LIBRARY_VERSION) throw new GeneralSecurityException("Expected language library V7");
        return new HybridCore(engine);
    }

    public Session newSession() { return new Session(); }

    public ReadOnlyDialogue newReadOnlyDialogue() { return new ReadOnlyDialogue(engine); }

    /** Classifies an exact library phrase. The caller still owns the phrase allowlist and speech gates. */
    public ReadOnlyIntent strictOrMorphologicalReadOnly(String phrase) {
        if (phrase == null) return null;
        var exact = engine.evaluate(phrase, IntentEngine.DEFAULT_THRESHOLD)
                [IntentEngine.Profile.MORPHOLOGICAL.ordinal()].decision();
        if (exact.disposition() != IntentEngine.Disposition.ACCEPT) return null;
        return switch (exact.intent().id()) {
            case "SHOW_TIME" -> ReadOnlyIntent.SHOW_TIME;
            case "SHOW_DATE" -> ReadOnlyIntent.SHOW_DATE;
            case "BATTERY_STATUS" -> ReadOnlyIntent.BATTERY_STATUS;
            default -> null;
        };
    }

    public boolean supportsBatteryRequest() {
        var strict = engine.evaluate(BATTERY_REQUEST, IntentEngine.DEFAULT_THRESHOLD)
                [IntentEngine.Profile.STRICT.ordinal()].decision();
        return strict.disposition() == IntentEngine.Disposition.ACCEPT
                && "BATTERY_STATUS".equals(strict.intent().id());
    }

    public final class Session {
        private final ContextualDialogue dialogue = new ContextualDialogue();
        private long generation;

        public synchronized Turn begin(long now) {
            var ticket = dialogue.captureRequested(now);
            if (ticket != null) dialogue.captureReady(ticket, now);
            return new Turn(ticket, generation);
        }

        public synchronized Assessment compare(Turn turn, String localAsr, long now) {
            if (turn == null || turn.used || turn.generation != generation) return null;
            turn.used = true;
            var outcomes = engine.evaluate(localAsr, IntentEngine.DEFAULT_THRESHOLD);
            var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
            var context = dialogue.turn(turn.ticket, localAsr, semantic, now);
            var result = HybridIntelligenceRouter.route(outcomes, context, false);
            return new Assessment(result.disposition().name(), result.intent().id(), result.reason().name(),
                    result.detail() == null ? "" : result.detail().name(), context.event().name());
        }

        public synchronized void abandon(Turn turn, long now) {
            if (turn == null || turn.used || turn.generation != generation) return;
            turn.used = true;
            dialogue.abandon(turn.ticket, now, ContextualDialogue.Phase.ASR_FAILED);
        }

        public synchronized void reset(End end, long now) {
            generation++;
            dialogue.end(switch (end) {
                case STREAM_RESET -> ContextualDialogue.End.MODE_CHANGED;
                case CANCELLED -> ContextualDialogue.End.MANUAL_RESET;
                case ASR_FAILED -> ContextualDialogue.End.REFUSED;
            }, now);
        }
    }
}
