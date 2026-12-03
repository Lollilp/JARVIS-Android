package com.desmond.gptwake;

/** Exact, fail-closed agreement between two decoders of the same speech segment.
 * Neither confidence thresholds nor approximate matching are enabled.
 * The caller must supply final whole-segment results, never partial transcripts.
 */
final class RussianWakeGate {
    static final String TARGET = "привет джарвис";
    private RussianWakeGate() {}

    static boolean matches(String free, String restricted) {
        return free != null && restricted != null
                && TARGET.equals(free.trim()) && TARGET.equals(restricted.trim());
    }
}
