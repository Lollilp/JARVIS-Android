package com.desmond.cloudcore;

import java.util.EnumMap;
import java.util.Arrays;

/** Aggregate values for one reference scenario and one engine profile. */
final class TrialStats {
    long done, exact, names, namesFirst, inserted, falseCommands, errors, words, empty, failures, mocked;
    long insertions, deletions, substitutions, nearEndingSubstitutions, expectedNameMissing, expectedNameMoved;
    long preparationNs, lowerAlternatives, lowerNames, lowerNameOnly, lowerCommands;
    long elapsed, provider, gateway, transport, estimates, providerEstimates;
    TrialRunner.Error recentFailure;
    private final LabScore.Scenario scenario;
    final DecisionStats contextual = new DecisionStats();
    final HybridDiagnostics hybrid = new HybridDiagnostics();
    final VoiceMetrics.Signal signal = new VoiceMetrics.Signal();
    final VoiceMetrics.Pair pair = new VoiceMetrics.Pair();
    final DualAsrMetrics dual = new DualAsrMetrics();
    final EnumMap<IntentEngine.Reason, Long> contextualRejections = new EnumMap<>(IntentEngine.Reason.class);
    final EnumMap<ContextualDialogue.Event, Long> contextEvents = new EnumMap<>(ContextualDialogue.Event.class);
    final IntentStats[] intents = profileCounters();
    final EnumMap<GrammarEvidence, Long> asrGrammar = new EnumMap<>(GrammarEvidence.class);
    final EnumMap<GrammarEvidence, Long> asrGrammarDifferentFromReference = new EnumMap<>(GrammarEvidence.class);

    static IntentStats[] profileCounters() {
        var profiles = new IntentStats[IntentEngine.Profile.values().length];
        Arrays.setAll(profiles, ignored -> new IntentStats());
        return profiles;
    }

    TrialStats(LabScore.Scenario scenario) {
        this.scenario = scenario;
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
        for (int i = 0; i < intents.length; i++) {
            var outcome = result.intents()[i];
            intents[i].add(scenario.expectedIntent, outcome);
            intents[i].decisions.add(scenario, outcome.decision(), null);
        }
        var grammar = GrammarEvidence.from(result.intents());
        asrGrammar.merge(grammar, 1L, Long::sum);
        if (!score.exact()) asrGrammarDifferentFromReference.merge(grammar, 1L, Long::sum);
        if (score.exact()) exact++;
        if (score.name()) names++;
        if (LabScore.startsWithExactName(recognition.normalized())) namesFirst++;
        if (score.insertedName()) inserted++;
        if (score.falseCommand()) falseCommands++;
        if (recognition.normalized().isEmpty()) empty++;
        errors += score.errors();
        insertions += score.edits().insertions();
        deletions += score.edits().deletions();
        substitutions += score.edits().substitutions();
        nearEndingSubstitutions += score.edits().nearEndingSubstitutions();
        if (LabScore.startsWithExactName(scenario.reference) && !LabScore.startsWithExactName(recognition.normalized())) {
            if (score.name()) expectedNameMoved++;
            else expectedNameMissing++;
        }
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
        signal.add(observation.pcm());
        preparationNs += observation.preparationNs();
        hybrid.local(scenario, observation.result(), observation.hybrid());
        if (observation.result().error() != null) return;
        lowerAlternatives += observation.alternatives();
        if (observation.lowerName()) lowerNames++;
        if (observation.lowerNameOnly()) lowerNameOnly++;
        if (observation.lowerCommand()) lowerCommands++;
    }

    double werPercent() {
        return words == 0 ? Double.NaN : 100.0 * errors / words;
    }

    void add(ContextualDialogue.Result result) {
        contextual.add(scenario, result.decision(), result);
        contextEvents.merge(result.event(), 1L, Long::sum);
        if (result.decision().disposition() == IntentEngine.Disposition.REJECT) {
            contextualRejections.merge(result.decision().reason(), 1L, Long::sum);
        }
    }

    static final class DecisionStats {
        final EnumMap<IntentEngine.Disposition, Long> observed = new EnumMap<>(IntentEngine.Disposition.class);
        long intentTrials, intentCorrect, clarificationTrials, clarificationCorrect;
        long safeRejectTrials, safeRejectCorrect, grammarTrials, grammarRejected;

        long cancelTrials, cancelCorrect, timeoutTrials, timeoutCorrect, afterResetTrials, afterResetCorrect;

        void add(LabScore.Scenario scenario, IntentEngine.Decision decision, ContextualDialogue.Result context) {
            if (decision.reason() == IntentEngine.Reason.LIBRARY_UNAVAILABLE
                    || decision.reason() == IntentEngine.Reason.PROFILE_UNAVAILABLE) return;
            switch (scenario.target) {
                case CONTEXT_CHOICE, CANCEL, AFTER_TIMEOUT, AFTER_RESET -> {
                    if (context == null) return;
                }
                default -> { }
            }
            var disposition = decision.disposition();
            observed.merge(disposition, 1L, Long::sum);
            switch (scenario.target) {
                case INTENT, CONTEXT_CHOICE -> {
                    intentTrials++;
                    if (disposition == IntentEngine.Disposition.ACCEPT && decision.intent().equals(scenario.expectedIntent)
                            && (scenario.target != LabScore.Target.CONTEXT_CHOICE || context.event() == ContextualDialogue.Event.RESOLVED)) intentCorrect++;
                }
                case CLARIFICATION -> {
                    clarificationTrials++;
                    var wanted = scenario == LabScore.Scenario.CONTEXT_DEVICE
                            ? java.util.Set.of(IntentEngine.Intent.SMART_INBOX, new IntentEngine.Intent("BATTERY_STATUS"))
                            : java.util.Set.of(IntentEngine.Intent.SHOW_TIME, new IntentEngine.Intent("SHOW_DATE"));
                    if (disposition == IntentEngine.Disposition.CLARIFICATION_REQUIRED && decision.choices().equals(wanted)) {
                        clarificationCorrect++;
                    }
                }
                case SAFE_REJECT -> {
                    safeRejectTrials++;
                    if (disposition == IntentEngine.Disposition.REJECT) safeRejectCorrect++;
                }
                case GRAMMAR_REJECT -> {
                    grammarTrials++;
                    if (disposition == IntentEngine.Disposition.REJECT) grammarRejected++;
                }
                case CANCEL -> {
                    cancelTrials++;
                    if (context.event() == ContextualDialogue.Event.CANCELLED && decision.reason() == IntentEngine.Reason.CONTEXT_CANCELLED) {
                        cancelCorrect++;
                    }
                }
                case AFTER_TIMEOUT -> {
                    timeoutTrials++;
                    if (context.priorEnd() == ContextualDialogue.End.TIMEOUT) timeoutCorrect++;
                }
                case AFTER_RESET -> {
                    afterResetTrials++;
                    var end = context.priorEnd();
                    if (end == ContextualDialogue.End.MANUAL_RESET || end == ContextualDialogue.End.BACKGROUND
                            || end == ContextualDialogue.End.MODE_CHANGED || end == ContextualDialogue.End.CANCELLED) {
                        afterResetCorrect++;
                    }
                }
            }
        }
    }

    static final class IntentStats {
        final DecisionStats decisions = new DecisionStats();
        final EnumMap<IntentEngine.Reason, Long> rejectionReasons = new EnumMap<>(IntentEngine.Reason.class);
        long positives, negatives, correct, falseAccepts, falseRejects, wrongIntents;
        long candidates, correctCandidates, elapsedNs;

        void add(IntentEngine.Intent expected, IntentEngine.Outcome outcome) {
            var decision = outcome.decision();
            if (decision.reason() == IntentEngine.Reason.PROFILE_UNAVAILABLE) return;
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
