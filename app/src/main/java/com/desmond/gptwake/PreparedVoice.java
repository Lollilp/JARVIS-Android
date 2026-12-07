package com.desmond.gptwake;

import java.util.Locale;
import java.util.function.ToIntFunction;

/** Resolve the optional prepared voice without Android or a model load. */
final class PreparedVoice {
    private PreparedVoice() {}

    static int greeting(boolean enabled, ToIntFunction<String> lookup) {
        return enabled ? lookup.applyAsInt("denis_jarvis_greeting") : 0;
    }

    static int[] clock(boolean enabled, int hour, int minute, ToIntFunction<String> lookup) {
        if (!enabled || hour < 0 || hour >= 24 || minute < 0 || minute >= 60) return null;
        int h = lookup.applyAsInt(String.format(Locale.ROOT, "denis_clock_h%02d", hour));
        int m = lookup.applyAsInt(String.format(Locale.ROOT, "denis_clock_m%02d", minute));
        return h != 0 && m != 0 ? new int[]{h, m} : null;
    }
}
