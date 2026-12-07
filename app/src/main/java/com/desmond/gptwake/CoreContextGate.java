package com.desmond.gptwake;

import com.desmond.hybridcore.ReadOnlyDialogue.Capture;
import com.desmond.hybridcore.ReadOnlyDialogue.Utterance;
import java.util.function.Predicate;

/** Context-only restricted pass. A non-null legacy hit always keeps its original path. */
final class CoreContextGate {
    record Observation(Capture capture, Utterance matched) {}
    interface Decoder { String decode(short[] pcm, String grammar) throws Exception; }

    static Observation verify(Capture capture, String legacy, String free, short[] pcm,
                              Predicate<String> reserved, Predicate<String> vocabulary,
                              Decoder decoder) {
        if (capture == null || legacy != null) return null;
        var refused = capture.reply() ? new Observation(capture, null) : null;
        var candidate = Utterance.exact(free, capture.reply());
        if (candidate == null) return refused;
        try {
            if (!eligible(candidate, reserved, vocabulary)) return refused;
            if (!capture.reply() && (!eligible(Utterance.TIME, reserved, vocabulary)
                    || !eligible(Utterance.DATE, reserved, vocabulary)
                    || !eligible(Utterance.CANCEL, reserved, vocabulary))) return null;
            // Every entry is a fixed enum literal, with [unk] for negative evidence.
            String grammar = "[\"" + candidate.phrase + "\",\"[unk]\"]";
            return free.equals(decoder.decode(pcm, grammar)) ? new Observation(capture, candidate) : refused;
        } catch (Exception | LinkageError ignored) {
            return refused;
        }
    }

    private static boolean eligible(Utterance phrase, Predicate<String> reserved, Predicate<String> vocabulary) {
        if (reserved.test(phrase.phrase)) return false;
        for (String word : phrase.phrase.split(" ")) if (!vocabulary.test(word)) return false;
        return true;
    }

    private CoreContextGate() {}
}
