package com.desmond.cloudcore;

final class DualAsrMetrics {
    static final class ByOrder {
        final VoiceMetrics.Duration coldOpen = new VoiceMetrics.Duration();
        final VoiceMetrics.Duration firstDecode = new VoiceMetrics.Duration();
        final VoiceMetrics.Duration warmDecode = new VoiceMetrics.Duration();
        final VoiceMetrics.Duration cpu = new VoiceMetrics.Duration();
        long passes, failed, pssBeforeTotalKb, pssBeforeCount, pssPeakKb = -1, pssSamples;
        int thermalBeforeMax = -1, thermalPeak = -1;

        void add(DualAsr.Result result) {
            passes++;
            if (result.row().result().error() != null || result.timing().warmMs() < 0) failed++;
            var timing = result.timing();
            coldOpen.add(timing.openMs());
            firstDecode.add(timing.firstMs());
            warmDecode.add(timing.warmMs());
            var load = timing.load();
            cpu.add(load.cpuMs());
            pssPeakKb = Math.max(pssPeakKb, load.pssPeakKb());
            if (load.pssBeforeKb() >= 0) {
                pssBeforeTotalKb += load.pssBeforeKb();
                pssBeforeCount++;
            }
            pssSamples += load.samples();
            thermalBeforeMax = Math.max(thermalBeforeMax, load.thermalBefore());
            thermalPeak = Math.max(thermalPeak, load.thermalPeak());
        }
    }

    final ByOrder first = new ByOrder();
    final ByOrder second = new ByOrder();
    long evaluated, correct, guardTrials, guardRejected;

    void add(LabScore.Scenario scenario, DualAsr.Result result) {
        (result.timing().order() == 1 ? first : second).add(result);
        if (result.row().result().error() != null) return;
        var decision = result.row().hybrid();
        switch (scenario.target) {
            case INTENT -> score(decision.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT
                    && decision.intent().equals(scenario.expectedIntent));
            case CLARIFICATION -> score(decision.disposition() == HybridIntelligenceRouter.Disposition.CLARIFICATION_REQUIRED);
            case SAFE_REJECT, GRAMMAR_REJECT -> {
                boolean rejected = decision.disposition() == HybridIntelligenceRouter.Disposition.REJECT;
                if (scenario == LabScore.Scenario.SEMANTIC_INBOX) {
                    score(decision.disposition() == HybridIntelligenceRouter.Disposition.ACCEPT
                            && decision.intent().equals(IntentEngine.Intent.SMART_INBOX));
                } else {
                    guardTrials++;
                    if (rejected) guardRejected++;
                    score(rejected);
                }
            }
            default -> { /* Live contextual turns are evaluated on the unchanged normal route. */ }
        }
    }

    private void score(boolean matched) {
        evaluated++;
        if (matched) correct++;
    }
}
