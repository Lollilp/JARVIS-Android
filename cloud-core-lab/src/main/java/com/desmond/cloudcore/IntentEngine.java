package com.desmond.cloudcore;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Classifies a complete transcript for comparison in the lab. Has no dispatch or side effects. */
final class IntentEngine {
    enum Intent { NONE, SMART_INBOX }
    enum Reason {
        ALLOWED_PHRASE, EMPTY, NEGATION, NAME_REQUIRED, COMMAND_MISSING, EXTRA_WORDS,
        UNSUPPORTED_COMMAND, AMBIGUOUS_FORM
    }

    record Decision(Intent intent, Reason reason) {}

    private static final String NAME = "джарвис";
    private static final String INBOX_WORDS = "сообщения|сообщение";
    private static final Pattern COMMAND = Pattern.compile(INBOX_WORDS);
    private static final Pattern FULL_PHRASE = Pattern.compile(
            "\\h*" + NAME + "(?:\\h*,\\h*|\\h+)(?:" + INBOX_WORDS + ")\\h*[.!]?\\h*");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Set<String> NEGATIONS = Set.of("не", "ни", "нет", "без", "нельзя", "никаких", "никогда");

    static Decision classify(String transcript) {
        String text = transcript.strip().toLowerCase(Locale.ROOT);
        if (FULL_PHRASE.matcher(text).matches()) {
            return new Decision(Intent.SMART_INBOX, Reason.ALLOWED_PHRASE);
        }

        // Tokenization explains rejections only. Admission always uses the complete transcript.
        var words = new ArrayList<String>();
        var tokens = WORD.matcher(text);
        while (tokens.find()) {
            String word = tokens.group();
            if (NEGATIONS.contains(word)) return reject(Reason.NEGATION);
            words.add(word);
        }
        if (words.isEmpty()) return reject(Reason.EMPTY);
        if (!NAME.equals(words.get(0))) return reject(Reason.NAME_REQUIRED);
        if (words.size() == 1) return reject(Reason.COMMAND_MISSING);
        if (words.size() > 2) return reject(Reason.EXTRA_WORDS);
        if (!COMMAND.matcher(words.get(1)).matches()) return reject(Reason.UNSUPPORTED_COMMAND);
        return reject(Reason.AMBIGUOUS_FORM);
    }

    private static Decision reject(Reason reason) {
        return new Decision(Intent.NONE, reason);
    }
}
