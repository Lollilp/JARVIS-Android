package com.desmond.gptwake;

import com.desmond.hybridcore.ReadOnlyDialogue.Capture;
import com.desmond.hybridcore.ReadOnlyDialogue.Utterance;
import static com.desmond.hybridcore.HybridCore.BATTERY_REQUEST;
import java.util.function.Predicate;

/** Isolated Core restricted pass. A non-null legacy hit always keeps its original path. */
final class CoreContextGate {
    record BatteryCapture(Object owner, long microphone, long lifecycle) {}
    record Observation(Capture capture, Utterance matched, BatteryCapture battery) {
        Observation(Capture capture, Utterance matched) { this(capture, matched, null); }
        boolean pausesFeeding() { return matched != null || battery != null; }
    }
    interface Decoder { String decode(short[] pcm, String grammar) throws Exception; }

    static Observation verify(Capture capture, String legacy, String free, short[] pcm,
                              Predicate<String> reserved, Predicate<String> vocabulary,
                              Decoder decoder) {
        return verify(capture, null, legacy, free, pcm, reserved, vocabulary, decoder);
    }

    static Observation verify(Capture capture, BatteryCapture battery, String legacy, String free, short[] pcm,
                              Predicate<String> reserved, Predicate<String> vocabulary, Decoder decoder) {
        if (legacy != null || (capture == null && battery == null)) return null;
        var refused = capture != null && capture.reply() ? new Observation(capture, null) : null;
        try {
            if (battery != null && BATTERY_REQUEST.equals(free)) {
                return eligible(BATTERY_REQUEST, reserved, vocabulary) && agrees(BATTERY_REQUEST, pcm, decoder)
                        ? new Observation(capture, null, battery) : refused;
            }
            if (capture == null) return null;
            var candidate = Utterance.exact(free, capture.reply());
            if (candidate == null || !eligible(candidate.phrase, reserved, vocabulary)) return refused;
            if (!capture.reply() && (!eligible(Utterance.TIME.phrase, reserved, vocabulary)
                    || !eligible(Utterance.DATE.phrase, reserved, vocabulary)
                    || !eligible(Utterance.CANCEL.phrase, reserved, vocabulary))) return null;
            return agrees(candidate.phrase, pcm, decoder) ? new Observation(capture, candidate) : refused;
        } catch (Exception | LinkageError ignored) {
            return refused;
        }
    }

    private static boolean agrees(String phrase, short[] pcm, Decoder decoder) throws Exception {
        // Callers supply only fixed literals. Keep [unk] to allow negative evidence.
        String grammar = "[\"" + phrase + "\",\"[unk]\"]";
        return phrase.equals(decoder.decode(pcm, grammar));
    }

    private static boolean eligible(String phrase, Predicate<String> reserved, Predicate<String> vocabulary) {
        if (reserved.test(phrase)) return false;
        for (String word : phrase.split(" ")) if (!vocabulary.test(word)) return false;
        return true;
    }

    private CoreContextGate() {}
}
