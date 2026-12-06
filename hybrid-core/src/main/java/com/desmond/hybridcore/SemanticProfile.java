package com.desmond.hybridcore;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Diagnoses explicitly enumerated action/object roles, with complete input coverage. */
final class SemanticProfile {
    private static final Set<String> ACTIONS = Set.of(
            "открой", "отобрази", "покажи", "проверь", "прочитай", "сообщи", "уточни", "скажи", "глянь", "подскажи");

    record Frame(IntentEngine.Intent intent, Set<String> actions, Set<String> objects) {}
    private record Span(int end, IntentEngine.Intent intent) {}

    static boolean validAction(String action) {
        return ACTIONS.contains(action);
    }

    private final List<Frame> frames;

    SemanticProfile(List<Frame> frames) {
        this.frames = List.copyOf(frames);
    }

    boolean available() { return !frames.isEmpty(); }

    IntentEngine.Decision evaluate(String body) {
        if (conflictingSpans(body.split(" "))) return reject(IntentEngine.Reason.CONFLICT);
        int split = body.indexOf(' ');
        if (split < 0) return reject(IntentEngine.Reason.UNSUPPORTED_COMMAND);
        String action = body.substring(0, split), object = body.substring(split + 1);
        var matches = matches(action, object);
        if (matches.size() > 1) {
            return new IntentEngine.Decision(IntentEngine.Intent.NONE, IntentEngine.Reason.CLARIFICATION_REQUIRED, matches);
        }
        if (matches.isEmpty()) {
            for (int end = object.indexOf(' '); end >= 0; end = object.indexOf(' ', end + 1)) {
                if (!matches(action, object.substring(0, end)).isEmpty()) return reject(IntentEngine.Reason.EXTRA_WORDS);
            }
            return reject(IntentEngine.Reason.UNSUPPORTED_COMMAND);
        }
        return new IntentEngine.Decision(matches.iterator().next(), IntentEngine.Reason.SEMANTIC_HYPOTHESIS);
    }

    private boolean conflictingSpans(String[] words) {
        var spans = new ArrayList<Span>();
        for (int start = 0; start < words.length - 1; start++) {
            if (!validAction(words[start])) continue;
            var object = new StringBuilder();
            for (int end = start + 1; end < words.length; end++) {
                if (end > start + 1) object.append(' ');
                object.append(words[end]);
                for (var match : matches(words[start], object.toString())) {
                    for (var earlier : spans) {
                        if (earlier.end() <= start && !earlier.intent().equals(match)) return true;
                    }
                    spans.add(new Span(end + 1, match));
                }
            }
        }
        return false;
    }

    private Set<IntentEngine.Intent> matches(String action, String object) {
        var intents = new HashSet<IntentEngine.Intent>();
        for (Frame frame : frames) {
            if (frame.actions().contains(action) && frame.objects().contains(object)) intents.add(frame.intent());
        }
        return intents;
    }

    private static IntentEngine.Decision reject(IntentEngine.Reason reason) {
        return new IntentEngine.Decision(IntentEngine.Intent.NONE, reason);
    }
}
