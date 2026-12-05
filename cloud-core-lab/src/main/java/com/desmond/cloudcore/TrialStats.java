package com.desmond.cloudcore;

import java.util.EnumMap;

/** Aggregate values for one reference scenario and one engine profile. */
final class TrialStats {
    long done, exact, names, namesFirst, inserted, falseCommands, errors, words, empty, failures, mocked;
    long preparationNs, lowerAlternatives, lowerNames, lowerNameOnly, lowerCommands;
    long elapsed, provider, gateway, transport, estimates, providerEstimates;
    TrialRunner.Error recentFailure;
    private final IntentEngine.Intent expectedIntent;
    final IntentStats[] intents = {new IntentStats(), new IntentStats(), new IntentStats()};

    TrialStats(LabScore.Scenario scenario) {
        expectedIntent = scenario.expectedIntent;
    }

    void add(TrialRunner.Result result) {
        if (result.error() != null) {
            failures++;
            recentFailure = result.error();
            return;
        }
        var cloud = result.cloud();
        if (cloud != null && cloud.mock()) {
            mocked++;
            return;
        }
        var recognition = result.recognition();
        var score = recognition.score();
        done++;
        for (int i = 0; i < intents.length; i++) intents[i].add(expectedIntent, result.intents()[i]);
        if (score.exact()) exact++;
        if (score.name()) names++;
        if (LabScore.startsWithExactName(recognition.normalized())) namesFirst++;
        if (score.insertedName()) inserted++;
        if (score.falseCommand()) falseCommands++;
        if (recognition.normalized().isEmpty()) empty++;
        errors += score.errors();
        words += score.referenceWords();
        elapsed += result.totalMs();
        if (cloud != null) {
            provider += cloud.providerMs();
            gateway += cloud.gatewayMs();
            transport += Math.max(0L, result.totalMs() - cloud.gatewayMs());
            estimates += cloud.estimatedMicros();
            if (cloud.fromProviderDuration()) providerEstimates++;
        }
    }

    void add(VoiceExperiment.Observation observation) {
        add(observation.result());
        if (observation.result().error() != null) return;
        preparationNs += observation.preparationNs();
        lowerAlternatives += observation.alternatives();
        if (observation.lowerName()) lowerNames++;
        if (observation.lowerNameOnly()) lowerNameOnly++;
        if (observation.lowerCommand()) lowerCommands++;
    }

    double werPercent() {
        return words == 0 ? Double.NaN : 100.0 * errors / words;
    }

    static final class IntentStats {
        final EnumMap<IntentEngine.Reason, Long> rejectionReasons = new EnumMap<>(IntentEngine.Reason.class);
        long positives, negatives, correct, falseAccepts, falseRejects, wrongIntents;
        long candidates, correctCandidates, elapsedNs;

        void add(IntentEngine.Intent expected, IntentEngine.Outcome outcome) {
            var decision = outcome.decision();
            var actual = decision.intent();
            if (actual.equals(IntentEngine.Intent.NONE)) rejectionReasons.merge(decision.reason(), 1L, Long::sum);
            if (decision.reason() == IntentEngine.Reason.LIBRARY_UNAVAILABLE) return;
            boolean positive = !expected.equals(IntentEngine.Intent.NONE);
            if (positive) positives++;
            else negatives++;
            if (actual.equals(expected)) correct++;
            else if (positive) {
                falseRejects++;
                if (!actual.equals(IntentEngine.Intent.NONE)) wrongIntents++;
            } else falseAccepts++;
            if (outcome.candidate() != null) {
                candidates++;
                if (outcome.candidate().intent().equals(expected)) correctCandidates++;
            }
            elapsedNs += outcome.elapsedNs();
        }

        long total() { return positives + negatives; }
        double accuracy() { return percentage(correct, total()); }
        double far() { return percentage(falseAccepts, negatives); }
        double frr() { return percentage(falseRejects, positives); }

        private static double percentage(long numerator, long denominator) {
            return denominator == 0 ? Double.NaN : 100.0 * numerator / denominator;
        }
    }
}
