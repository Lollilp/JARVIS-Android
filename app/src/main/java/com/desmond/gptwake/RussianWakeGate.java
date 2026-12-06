package com.desmond.gptwake;

/** Exact, fail-closed agreement between two decoders of the same speech segment.
 * Neither confidence thresholds nor approximate matching are enabled.
 * The caller must supply final whole-segment results, never partial transcripts.
 */
final class RussianWakeGate {
    static final String TARGET = "привет джарвис";
    // Vosk returns spoken Russian tokens, not necessarily the Latin acronym.
    static final String[] GPT_PHRASES = {"джарвис запусти джи пи ти",
        "джарвис запусти джипити", "джарвис запусти джипи ти",
        "джарвис запусти гэ пэ тэ", "джарвис запусти гпт",
        "джарвис запусти чат"};
    static boolean launchesGpt(String phrase) {
        for (String candidate : GPT_PHRASES) if (candidate.equals(phrase)) return true;
        return false;
    }
    static final String READY = "джарвис ты здесь";
    static final String DIAGNOSTIC = "джарвис диагностика";
    static final String DISMISS = "джарвис отбой";
    static final String TIME = "джарвис сколько время";
    static final String TIME2 = "джарвис сколько времени";
    static final String TIME3 = "джарвис который час";
    static final String DATE = "джарвис какая сегодня дата";
    static final String TORCH_ON = "джарвис включи фонарь";
    static final String TORCH_OFF = "джарвис выключи фонарь";
    static final String CAMERA = "джарвис открой камеру";
    static final String SETTINGS = "джарвис открой настройки";
    static final String QUIETER = "джарвис тише";
    static final String LOUDER = "джарвис громче";
    static final String STANDBY = "джарвис режим ожидания";
    static final String ACTIVATE = "джарвис активируйся";
    static final String[] DEVICE = {TIME, TIME2, TIME3, DATE, TORCH_ON, TORCH_OFF, CAMERA, SETTINGS, QUIETER, LOUDER, STANDBY, ACTIVATE};
    static boolean device(String phrase) {
        for(String command:DEVICE) if(command.equals(phrase)) return true;
        return false;
    }
    static boolean time(String phrase) { return TIME.equals(phrase) || TIME2.equals(phrase) || TIME3.equals(phrase); }
    static boolean standbyAllows(String phrase) { return ACTIVATE.equals(phrase) || DISMISS.equals(phrase); }
    static boolean local(String phrase) {
        return TARGET.equals(phrase) || READY.equals(phrase) || DIAGNOSTIC.equals(phrase) || DISMISS.equals(phrase) || device(phrase);
    }
    static boolean allowed(String phrase) {
        return local(phrase) || launchesGpt(phrase);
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
