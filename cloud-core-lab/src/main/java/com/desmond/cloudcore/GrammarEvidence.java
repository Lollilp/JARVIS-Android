package com.desmond.cloudcore;

/** Non-text summary of the gates applied to ASR output by the morphological profile. */
enum GrammarEvidence {
    APPROVED_TEMPLATE,
    APPROVED_LITERAL,
    AGREEMENT_MISMATCH,
    SAFETY_REJECTED,
    INVALID_FORMAT,
    UNREGISTERED,
    UNAVAILABLE;

    static GrammarEvidence from(IntentEngine.Outcome[] outcomes) {
        return switch (outcomes[IntentEngine.Profile.MORPHOLOGICAL.ordinal()].decision().reason()) {
            case INFLECTED_FORM -> APPROVED_TEMPLATE;
            case ALLOWED_PHRASE, SYNONYM, ALTERNATIVE, PHONETIC_FORM -> APPROVED_LITERAL;
            case AGREEMENT_MISMATCH -> AGREEMENT_MISMATCH;
            case NEGATION, NAME_REQUIRED, CONFLICT -> SAFETY_REJECTED;
            case EMPTY, COMMAND_MISSING, AMBIGUOUS_FORM, TOO_LONG -> INVALID_FORMAT;
            case LIBRARY_UNAVAILABLE, PROFILE_UNAVAILABLE -> UNAVAILABLE;
            default -> UNREGISTERED;
        };
    }
}
