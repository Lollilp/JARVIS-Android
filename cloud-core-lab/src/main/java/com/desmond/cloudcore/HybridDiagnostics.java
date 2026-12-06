package com.desmond.cloudcore;

import java.util.EnumMap;

/** Fixed identifiers and counters for an experiment lane. No audio or recognized words. */
final class HybridDiagnostics {
    enum AsrEvidence { EMPTY, EXPECTED_NAME_MISSING, TEXT_DIFFERS, EXACT, FAILED }

    final EnumMap<HybridIntelligenceRouter.Disposition, Long> local = new EnumMap<>(HybridIntelligenceRouter.Disposition.class);
    final EnumMap<HybridIntelligenceRouter.Disposition, Long> cloud = new EnumMap<>(HybridIntelligenceRouter.Disposition.class);
    final EnumMap<HybridIntelligenceRouter.Reason, Long> reasons = new EnumMap<>(HybridIntelligenceRouter.Reason.class);
    final EnumMap<IntentEngine.Reason, Long> details = new EnumMap<>(IntentEngine.Reason.class);
    final EnumMap<AsrEvidence, EnumMap<HybridIntelligenceRouter.Disposition, Long>> asr =
            new EnumMap<>(AsrEvidence.class);
    final EnumMap<TrialRunner.Error, Long> cloudErrors = new EnumMap<>(TrialRunner.Error.class);
    long cloudMsTotal;

    void local(LabScore.Scenario scenario, TrialRunner.Result result, HybridIntelligenceRouter.Decision decision) {
        local.merge(decision.disposition(), 1L, Long::sum);
        asr.computeIfAbsent(evidence(scenario, result), ignored ->
                new EnumMap<>(HybridIntelligenceRouter.Disposition.class)).merge(decision.disposition(), 1L, Long::sum);
        recordReason(decision);
    }

    void cloud(TrialRunner.Result result, HybridIntelligenceRouter.Decision decision) {
        cloud.merge(decision.disposition(), 1L, Long::sum);
        cloudMsTotal += result.totalMs();
        if (result.error() != null) cloudErrors.merge(result.error(), 1L, Long::sum);
        recordReason(decision);
    }

    private void recordReason(HybridIntelligenceRouter.Decision decision) {
        reasons.merge(decision.reason(), 1L, Long::sum);
        if (decision.detail() != null) details.merge(decision.detail(), 1L, Long::sum);
    }

    private static AsrEvidence evidence(LabScore.Scenario scenario, TrialRunner.Result result) {
        if (result.error() != null) return AsrEvidence.FAILED;
        var recognized = result.recognition();
        if (recognized.normalized().isEmpty()) return AsrEvidence.EMPTY;
        if (LabScore.startsWithExactName(scenario.reference) && !LabScore.startsWithExactName(recognized.normalized())) {
            return AsrEvidence.EXPECTED_NAME_MISSING;
        }
        return recognized.score().exact() ? AsrEvidence.EXACT : AsrEvidence.TEXT_DIFFERS;
    }
}
