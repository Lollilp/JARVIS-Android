package com.desmond.gptwake;

/** Experimental policy only. No executor, no I/O, no permission to dispatch. */
final class CoreReadOnlyAliases {
    enum Intent { SHOW_TIME, SHOW_DATE }
    private CoreReadOnlyAliases() {}

    static Intent candidate(String free) {
        if ("джарвис скажи точное время".equals(free)) return Intent.SHOW_TIME;
        if ("джарвис подскажи сегодняшнюю дату".equals(free)) return Intent.SHOW_DATE;
        return null;
    }

    static Intent evaluate(boolean enabled, boolean telegramEnabled, boolean conflict,
                           boolean unlocked, boolean currentSession,
                           String free, String restricted) {
        if (!enabled || telegramEnabled || conflict || !unlocked || !currentSession) return null;
        Intent intent = candidate(free);
        return intent != null && free.equals(restricted) ? intent : null;
    }
}
