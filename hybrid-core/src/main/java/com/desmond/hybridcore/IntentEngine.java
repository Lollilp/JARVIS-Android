package com.desmond.hybridcore;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Compares complete transcripts in diagnostic profiles. Has no command dispatcher. */
final class IntentEngine {
    enum Profile { STRICT, MORPHOLOGICAL, FUZZY, SEMANTIC }
    record Intent(String id) {
        static final Intent NONE = new Intent("NONE");
        static final Intent SMART_INBOX = new Intent("SMART_INBOX");
        static final Intent SHOW_TIME = new Intent("SHOW_TIME");
    }
    enum Reason {
        ALLOWED_PHRASE, INFLECTED_FORM, SYNONYM, ALTERNATIVE, PHONETIC_FORM, EMPTY, NEGATION,
        NAME_REQUIRED, COMMAND_MISSING, EXTRA_WORDS, UNSUPPORTED_COMMAND, AMBIGUOUS_FORM, TOO_LONG,
        CONFLICT, FUZZY_CANDIDATE, FUZZY_AMBIGUOUS, LIBRARY_UNAVAILABLE,
        AGREEMENT_MISMATCH, CLARIFICATION_REQUIRED, SEMANTIC_HYPOTHESIS, PROFILE_UNAVAILABLE,
        CONTEXT_CHOICE, CONTEXT_INVALID_CHOICE, CONTEXT_CANCELLED, CONTEXT_NO_PENDING, CONTEXT_STALE_REPLY
    }

    enum Disposition { ACCEPT, CLARIFICATION_REQUIRED, REJECT }

    record Decision(Intent intent, Reason reason, Set<Intent> choices) {
        Decision(Intent intent, Reason reason) { this(intent, reason, Set.of()); }
        Decision { choices = Set.copyOf(choices); }

        Disposition disposition() {
            if (reason == Reason.CLARIFICATION_REQUIRED) return Disposition.CLARIFICATION_REQUIRED;
            return intent.equals(Intent.NONE) ? Disposition.REJECT : Disposition.ACCEPT;
        }
    }
    record Phrase(String words, Intent intent, Reason reason, boolean fuzzyTarget) {}
    record Candidate(Intent intent, int score) {}
    record Outcome(Decision decision, Candidate candidate, long elapsedNs) {}

    static final int DEFAULT_THRESHOLD = 85;
    private static final int MIN_MARGIN = 10;
    private static final int MAX_TEXT_LENGTH = 160;
    private static final String NAME = "джарвис";
    private static final String WORDS = "[а-яё]+(?: [а-яё]+){0,4}";
    private static final Pattern LIBRARY_WORDS = Pattern.compile(WORDS);
    private static final Pattern FULL_PHRASE = Pattern.compile(
            "\\h*" + NAME + "(?:\\h*,\\h*|\\h+)([а-яё]+(?:\\h+[а-яё]+){0,4})\\h*[.!]?\\h*");
    private static final Pattern SPACE = Pattern.compile("\\h+");
    private static final Pattern WORD = Pattern.compile("[\\p{L}\\p{N}]+");
    private static final Set<String> NEGATIONS = Set.of("не", "ни", "нет", "без", "нельзя", "никаких", "никогда");
    private static final Set<String> CONJUNCTIONS = Set.of("и", "или", "либо");
    private final Map<String, List<Phrase>> index = new HashMap<>();
    private final List<Phrase> fuzzyTargets = new ArrayList<>();
    private final Set<String> agreementMismatches;
    private final SemanticProfile semantic;
    final int libraryVersion;

    IntentEngine(int libraryVersion, List<Phrase> phrases) {
        this(libraryVersion, phrases, Set.of(), List.of());
    }

    IntentEngine(int libraryVersion, List<Phrase> phrases, Set<String> agreementMismatches,
                 List<SemanticProfile.Frame> frames) {
        this.libraryVersion = libraryVersion;
        this.agreementMismatches = Set.copyOf(agreementMismatches);
        semantic = new SemanticProfile(frames);
        for (Phrase phrase : phrases) {
            index.computeIfAbsent(phrase.words(), ignored -> new ArrayList<>()).add(phrase);
            if (phrase.fuzzyTarget()) fuzzyTargets.add(phrase);
        }
    }

    static boolean validLibraryPhrase(String phrase) {
        if (phrase.length() > MAX_TEXT_LENGTH || !LIBRARY_WORDS.matcher(phrase).matches()) return false;
        for (String word : phrase.split(" ")) {
            if (NAME.equals(word) || NEGATIONS.contains(word) || CONJUNCTIONS.contains(word)) return false;
        }
        return true;
    }

    static String commandBody(String transcript) {
        String text = transcript.strip();
        if (text.length() > MAX_TEXT_LENGTH) return null;
        var matcher = FULL_PHRASE.matcher(text.toLowerCase(Locale.ROOT));
        if (!matcher.matches()) return null;
        String body = SPACE.matcher(matcher.group(1)).replaceAll(" ");
        return validLibraryPhrase(body) ? body : null;
    }

    /** Signed data can extend phrasing, while command IDs and strict utterances belong to the APK. */
    boolean compatibleUpdateOf(IntentEngine builtIn) {
        var fixed = builtIn.strictRoutes();
        if (fixed.isEmpty() || !fixed.equals(strictRoutes())) return false;
        var allowed = new java.util.HashSet<Intent>();
        for (var intents : fixed.values()) allowed.addAll(intents);
        for (var entry : index.entrySet()) {
            Intent first = entry.getValue().get(0).intent();
            if (!allowed.contains(first) || multipleCommands(entry.getKey())) return false;
            for (Phrase phrase : entry.getValue()) {
                if (!phrase.intent().equals(first)) return false;
            }
        }
        return true;
    }

    private Map<String, Set<Intent>> strictRoutes() {
        var routes = new HashMap<String, Set<Intent>>();
        for (var entry : index.entrySet()) {
            for (Phrase phrase : entry.getValue()) {
                if (phrase.reason() == Reason.ALLOWED_PHRASE) {
                    routes.computeIfAbsent(entry.getKey(), ignored -> new java.util.HashSet<>()).add(phrase.intent());
                }
            }
        }
        return routes;
    }

    Outcome[] evaluate(String transcript, int threshold) {
        long start = System.nanoTime();
        String text = transcript.strip().toLowerCase(Locale.ROOT);
        String arguments = null;
        Reason rejected = null;
        if (libraryVersion == 0) rejected = Reason.LIBRARY_UNAVAILABLE;
        else if (text.length() > MAX_TEXT_LENGTH) rejected = Reason.TOO_LONG;
        else {
            arguments = commandBody(transcript);
            if (arguments == null) rejected = explain(text);
        }
        List<Phrase> exact = arguments == null ? List.of() : index.getOrDefault(arguments, List.of());
        if (arguments != null && (multipleCommands(arguments)
                || exact.stream().anyMatch(phrase -> !phrase.intent().equals(exact.get(0).intent())))) {
            rejected = Reason.CONFLICT;
        }
        if (rejected == null && agreementMismatches.contains(arguments)) rejected = Reason.AGREEMENT_MISMATCH;
        long preparation = System.nanoTime() - start;

        if (rejected != null) {
            var outcome = new Outcome(reject(rejected), null, preparation);
            return new Outcome[]{outcome, outcome, outcome,
                    semantic.available() || rejected == Reason.LIBRARY_UNAVAILABLE ? outcome : unavailableProfile()};
        }
        Reason unknown = exact.isEmpty() && hasCommandPrefix(arguments) ? Reason.EXTRA_WORDS : Reason.UNSUPPORTED_COMMAND;
        start = System.nanoTime();
        var strict = exact.stream().filter(phrase -> phrase.reason() == Reason.ALLOWED_PHRASE).findFirst().orElse(null);
        var strictOutcome = new Outcome(strict == null ? reject(unknown) : accept(strict), null,
                preparation + System.nanoTime() - start);

        start = System.nanoTime();
        var extended = strict == null && !exact.isEmpty() ? exact.get(0) : strict;
        var morphologyOutcome = new Outcome(extended == null ? reject(unknown) : accept(extended), null,
                preparation + System.nanoTime() - start);

        start = System.nanoTime();
        var fuzzy = extended != null ? new Outcome(accept(extended), null, 0)
                : unknown == Reason.EXTRA_WORDS ? new Outcome(reject(unknown), null, 0) : propose(arguments, threshold, unknown);
        var fuzzyOutcome = new Outcome(fuzzy.decision(), fuzzy.candidate(),
                morphologyOutcome.elapsedNs() + System.nanoTime() - start);
        start = System.nanoTime();
        var semanticOutcome = unavailableProfile();
        if (semantic.available()) {
            Decision projected = morphologyOutcome.decision();
            if (extended == null && unknown == Reason.UNSUPPORTED_COMMAND) projected = semantic.evaluate(arguments);
            semanticOutcome = new Outcome(projected, null, morphologyOutcome.elapsedNs() + System.nanoTime() - start);
        }
        return new Outcome[]{strictOutcome, morphologyOutcome, fuzzyOutcome, semanticOutcome};
    }

    private static Outcome unavailableProfile() {
        return new Outcome(reject(Reason.PROFILE_UNAVAILABLE), null, 0);
    }

    private record CommandSpan(int endExclusive, Intent intent) {}

    private boolean multipleCommands(String arguments) {
        var words = arguments.split(" ");
        var matches = new ArrayList<CommandSpan>();
        for (int start = 0; start < words.length; start++) {
            var phrase = new StringBuilder();
            for (int end = start; end < Math.min(start + 5, words.length); end++) {
                if (end > start) phrase.append(' ');
                phrase.append(words[end]);
                for (Phrase found : index.getOrDefault(phrase.toString(), List.of())) {
                    for (CommandSpan earlier : matches) {
                        if (earlier.endExclusive() <= start && !earlier.intent().equals(found.intent())) return true;
                    }
                    matches.add(new CommandSpan(end + 1, found.intent()));
                }
            }
        }
        return false;
    }

    private boolean hasCommandPrefix(String arguments) {
        for (int end = arguments.indexOf(' '); end != -1; end = arguments.indexOf(' ', end + 1)) {
            if (index.containsKey(arguments.substring(0, end))) return true;
        }
        return false;
    }

    private Outcome propose(String arguments, int threshold, Reason fallback) {
        String[] words = arguments.split(" ");
        var scores = new HashMap<Intent, Integer>();
        for (Phrase target : fuzzyTargets) {
            int score = similarity(words, target.words().split(" "));
            if (score > 0) scores.merge(target.intent(), score, Math::max);
        }
        int best = 0, second = 0;
        Intent bestIntent = Intent.NONE;
        for (var entry : scores.entrySet()) {
            int score = entry.getValue();
            if (score > best) {
                second = best;
                best = score;
                bestIntent = entry.getKey();
            } else second = Math.max(score, second);
        }
        if (best < threshold) return new Outcome(reject(fallback), null, 0);
        if (best - second < MIN_MARGIN) return new Outcome(reject(Reason.FUZZY_AMBIGUOUS), null, 0);
        return new Outcome(reject(Reason.FUZZY_CANDIDATE), new Candidate(bestIntent, best), 0);
    }

    private static int similarity(String[] words, String[] target) {
        if (words.length != target.length) return 0;
        int score = 0;
        for (int i = 0; i < words.length; i++) {
            String left = words[i], right = target[i];
            if (left.equals(right)) continue;
            if (score != 0 || Math.min(left.length(), right.length()) < 5 || !oneEditApart(left, right)) return 0;
            score = 100 - (100 + Math.max(left.length(), right.length()) - 1) / Math.max(left.length(), right.length());
        }
        return score;
    }

    private static boolean oneEditApart(String left, String right) {
        if (left.length() > right.length()) return oneEditApart(right, left);
        int diff = right.length() - left.length();
        if (diff > 1) return false;
        int i = 0;
        while (i < left.length() && left.charAt(i) == right.charAt(i)) i++;
        return i == left.length() || left.regionMatches(i + 1 - diff, right, i + 1, left.length() - i - 1 + diff);
    }

    private Reason explain(String text) {
        var words = new ArrayList<String>();
        boolean conflict = false;
        var tokens = WORD.matcher(text);
        while (tokens.find()) {
            String word = tokens.group();
            if (NEGATIONS.contains(word)) return Reason.NEGATION;
            conflict |= CONJUNCTIONS.contains(word) || (NAME.equals(word) && !words.isEmpty());
            words.add(word);
        }
        if (words.isEmpty()) return Reason.EMPTY;
        if (!NAME.equals(words.get(0))) return Reason.NAME_REQUIRED;
        if (words.size() == 1) return Reason.COMMAND_MISSING;
        String arguments = String.join(" ", words.subList(1, words.size()));
        if (conflict || multipleCommands(arguments)) return Reason.CONFLICT;
        if (!index.containsKey(arguments) && hasCommandPrefix(arguments)) return Reason.EXTRA_WORDS;
        return Reason.AMBIGUOUS_FORM;
    }

    private static Decision accept(Phrase phrase) {
        return new Decision(phrase.intent(), phrase.reason());
    }

    private static Decision reject(Reason reason) {
        return new Decision(Intent.NONE, reason);
    }
}
