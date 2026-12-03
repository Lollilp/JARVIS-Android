package com.desmond.gptwake;

/** Exact, fail-closed agreement between two decoders of the same speech segment.
 * Neither confidence thresholds nor approximate matching are enabled.
 * The caller must supply final whole-segment results, never partial transcripts.
 */
final class RussianWakeGate {
    static final String TARGET = "привет джарвис";
    static final String READY = "джарвис ты здесь";
    static final String DIAGNOSTIC = "джарвис диагностика";
    static final String DISMISS = "джарвис отбой";
    static boolean local(String phrase) {
        return READY.equals(phrase) || DIAGNOSTIC.equals(phrase) || DISMISS.equals(phrase);
    }
    static boolean allowed(String phrase) {
        return TARGET.equals(phrase) || local(phrase);
    }
    static String command(String free,String restricted) {
        if(free==null || restricted==null) return null;
        String candidate=free.trim();
        return allowed(candidate) && candidate.equals(restricted.trim()) ? candidate : null;
    }
    private RussianWakeGate() {}

    static boolean matches(String free, String restricted) {
        return free != null && restricted != null
                && TARGET.equals(free.trim()) && TARGET.equals(restricted.trim());
    }
}
