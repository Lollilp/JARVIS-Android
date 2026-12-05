package com.desmond.cloudcore;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.TreeMap;

final class IntentBenchmark {
    private static final class Suite {
        final TrialStats.IntentStats[] profiles = {new TrialStats.IntentStats(), new TrialStats.IntentStats(),
                new TrialStats.IntentStats()};
        int words, errors, exactNameFirst, total;
    }

    public static void main(String[] args) throws Exception {
        IntentEngine engine;
        try (var json = Files.newInputStream(Path.of(args[0]))) {
            engine = CommandLibrary.load(json);
        }
        var suites = new TreeMap<String, Suite>();
        try (var cases = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8))) {
            for (String line; (line = cases.readLine()) != null;) {
                var row = line.split("\t", -1);
                var suite = suites.computeIfAbsent(row[0], key -> new Suite());
                var score = LabScore.compareText(row[2], row[3]);
                suite.errors += score.errors();
                suite.words += score.referenceWords();
                suite.total++;
                if (LabScore.startsWithExactName(LabScore.normalize(row[3]))) suite.exactNameFirst++;
                var outcomes = engine.evaluate(row[3], IntentEngine.DEFAULT_THRESHOLD);
                for (int i = 0; i < outcomes.length; i++) {
                    suite.profiles[i].add(new IntentEngine.Intent(row[1]), outcomes[i]);
                }
            }
        }
        for (var entry : suites.entrySet()) {
            Suite suite = entry.getValue();
            for (int i = 0; i < suite.profiles.length; i++) {
                var stats = suite.profiles[i];
                System.out.printf(Locale.ROOT,
                        "%s %s WER=%.1f%% (%d/%d) intent=%d/%d FAR=%d/%d FRR=%d/%d name-first=%d/%d hypotheses=%d/%d latency=%.3fms%n",
                        entry.getKey(), IntentEngine.Profile.values()[i], 100.0 * suite.errors / suite.words,
                        suite.errors, suite.words, stats.correct, stats.total(), stats.falseAccepts, stats.negatives,
                        stats.falseRejects, stats.positives, suite.exactNameFirst, suite.total,
                        stats.correctCandidates, stats.candidates,
                        (double) stats.elapsedNs / stats.total() / 1_000_000);
            }
        }
    }
}
