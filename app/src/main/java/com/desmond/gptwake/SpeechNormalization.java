package com.desmond.gptwake;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Playback-only text. Never modifies the source message, sender label or draft. */
final class SpeechNormalization {
    private static final Pattern FIRST = Pattern.compile("^([\\p{L}]{1,24})(?=$|[^\\p{L}\\p{M}\\p{N}@_.-]|[.,](?:\\s|$))");
    private static final Pattern ABBREVIATIONS =
            Pattern.compile("(?iu)(?<![\\p{L}\\p{N}@_.:/])(?:telegram|sms|wi-fi|usb)(?![\\p{L}\\p{N}@_:/]|\\.[\\p{L}\\p{N}])");
    private static final Map<String, String> SPOKEN = Map.of(
            "telegram", "Телеграм", "sms", "эс эм эс", "wi-fi", "вай фай", "usb", "ю эс би");
    private static final Map<String, String> NAME_ALIASES = Map.of(
            "артем", "артём", "федор", "фёдор", "петр", "пётр", "семен", "семён",
            "ivan", "иван", "olga", "ольга", "dmitry", "дмитрий", "irina", "ирина",
            "sergey", "сергей", "pavel", "павел");

    private SpeechNormalization() {}

    static String inboxName(String label) {
        if (label == null) return null;
        var match = FIRST.matcher(normalizeSpacing(label));
        if (!match.find()) return null;
        String name = match.group(1).toLowerCase(Locale.ROOT);
        String alias = NAME_ALIASES.get(name);
        if (alias != null) return alias;
        return name.matches("[а-яё]{1,24}") ? name : null;
    }

    static String russianPlayback(String source) {
        if (source == null) return "";
        String text = normalizeSpacing(source);
        var match = ABBREVIATIONS.matcher(text);
        if (!match.find()) return text;
        StringBuilder spoken = new StringBuilder();
        int offset = 0;
        do {
            spoken.append(text, offset, match.start()).append(SPOKEN.get(match.group().toLowerCase(Locale.ROOT)));
            offset = match.end();
        } while (match.find());
        spoken.append(text, offset, text.length());
        return spoken.length() <= NeuralSpeech.MAX_CHARS ? spoken.toString() : text;
    }

    private static String normalizeSpacing(String source) {
        return Normalizer.normalize(source, Normalizer.Form.NFC)
                .replaceAll("[\\p{Cc}\\p{Cf}\\p{Z}]+", " ").strip();
    }
}
