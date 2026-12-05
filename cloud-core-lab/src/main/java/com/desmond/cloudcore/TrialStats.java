package com.desmond.cloudcore;

/** Aggregate values for one reference scenario and one engine profile. */
final class TrialStats {
    long done, exact, names, inserted, falseCommands, errors, words, empty, failures, mocked;
    long intentCorrect, intentFalseAccepts, intentMisses;
    long elapsed, provider, gateway, transport, estimates, providerEstimates;
    TrialRunner.Error recentFailure;
    private final IntentEngine.Intent expectedIntent;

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
        var intent = result.intent().intent();
        if (intent == expectedIntent) intentCorrect++;
        else if (intent == IntentEngine.Intent.NONE) intentMisses++;
        else intentFalseAccepts++;
        if (score.exact()) exact++;
        if (score.name()) names++;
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

    double werPercent() {
        return words == 0 ? Double.NaN : 100.0 * errors / words;
    }

    double intentAccuracyPercent() {
        return done == 0 ? Double.NaN : 100.0 * intentCorrect / done;
    }
}
