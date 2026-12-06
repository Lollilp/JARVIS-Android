package com.desmond.cloudcore;

import static com.desmond.cloudcore.IntentEngine.Intent.NONE;

/** A diagnostic decision over local evidence. Cloud may confirm an existing candidate. */
final class HybridIntelligenceRouter {
    enum Disposition { ACCEPT, CLARIFICATION_REQUIRED, REJECT, NEEDS_CLOUD }
    enum Reason {
        LOCAL_MORPHOLOGY, LOCAL_SEMANTIC, LOCAL_CLARIFICATION, LOCAL_GUARD, LOCAL_ASR_ERROR,
        CONTEXT_RESOLVED, CONTEXT_CLARIFICATION, CONTEXT_REFUSED, SEMANTIC_REVIEW,
        CLOUD_CONFIRMED, CLOUD_GUARD, CLOUD_DISAGREEMENT, CLOUD_ERROR, CLOUD_MOCK
    }
    record Decision(Disposition disposition, Reason reason, IntentEngine.Reason detail, IntentEngine.Intent intent) {}

    static Decision route(IntentEngine.Outcome[] outcomes, ContextualDialogue.Result context, boolean cloudReview) {
        if (context.event() == ContextualDialogue.Event.NO_PENDING_REPLY && context.priorEnd() == null
                && outcomes[IntentEngine.Profile.MORPHOLOGICAL.ordinal()].decision().disposition()
                    == IntentEngine.Disposition.ACCEPT) {
            return local(outcomes, false);
        }
        if (context.event() != ContextualDialogue.Event.SINGLE_TURN) {
            var decision = context.decision();
            return switch (context.event()) {
                case OPENED -> new Decision(Disposition.CLARIFICATION_REQUIRED, Reason.CONTEXT_CLARIFICATION,
                        decision.reason(), NONE);
                case RESOLVED -> new Decision(Disposition.ACCEPT, Reason.CONTEXT_RESOLVED,
                        decision.reason(), decision.intent());
                default -> stopped(Disposition.REJECT, Reason.CONTEXT_REFUSED, decision.reason());
            };
        }
        return local(outcomes, cloudReview);
    }

    static Decision confirm(Decision pending, TrialRunner.Result review) {
        if (pending.disposition() != Disposition.NEEDS_CLOUD || pending.reason() != Reason.SEMANTIC_REVIEW) return pending;
        if (review.error() != null) return stopped(Disposition.REJECT, Reason.CLOUD_ERROR, null);
        if (review.cloud() != null && review.cloud().mock()) return stopped(Disposition.NEEDS_CLOUD, Reason.CLOUD_MOCK, null);
        if (review.cloud() == null || review.variant() != TrialRunner.Variant.NONE) {
            return stopped(Disposition.REJECT, Reason.CLOUD_ERROR, null);
        }
        var cloud = local(review.intents(), false);
        if (cloud.disposition() != Disposition.ACCEPT) {
            return stopped(Disposition.REJECT, Reason.CLOUD_GUARD, cloud.detail());
        }
        if (!pending.intent().equals(cloud.intent())) {
            return stopped(Disposition.REJECT, Reason.CLOUD_DISAGREEMENT, cloud.detail());
        }
        return new Decision(Disposition.ACCEPT, Reason.CLOUD_CONFIRMED, cloud.detail(), pending.intent());
    }

    static Decision standalone(IntentEngine.Outcome[] outcomes) {
        return local(outcomes, false);
    }

    static Decision asrError() {
        return stopped(Disposition.REJECT, Reason.LOCAL_ASR_ERROR, null);
    }

    private static Decision local(IntentEngine.Outcome[] outcomes, boolean cloudReview) {
        var morphology = outcomes[IntentEngine.Profile.MORPHOLOGICAL.ordinal()].decision();
        if (morphology.disposition() == IntentEngine.Disposition.ACCEPT) {
            return new Decision(Disposition.ACCEPT, Reason.LOCAL_MORPHOLOGY, morphology.reason(), morphology.intent());
        }
        if (morphology.reason() != IntentEngine.Reason.UNSUPPORTED_COMMAND) {
            return stopped(Disposition.REJECT, Reason.LOCAL_GUARD, morphology.reason());
        }
        var semantic = outcomes[IntentEngine.Profile.SEMANTIC.ordinal()].decision();
        return switch (semantic.disposition()) {
            case CLARIFICATION_REQUIRED -> stopped(Disposition.CLARIFICATION_REQUIRED,
                    Reason.LOCAL_CLARIFICATION, semantic.reason());
            case REJECT -> stopped(Disposition.REJECT, Reason.LOCAL_GUARD, semantic.reason());
            case ACCEPT -> new Decision(cloudReview ? Disposition.NEEDS_CLOUD : Disposition.ACCEPT,
                    cloudReview ? Reason.SEMANTIC_REVIEW : Reason.LOCAL_SEMANTIC, semantic.reason(), semantic.intent());
        };
    }

    private static Decision stopped(Disposition disposition, Reason reason, IntentEngine.Reason detail) {
        return new Decision(disposition, reason, detail, NONE);
    }
}
