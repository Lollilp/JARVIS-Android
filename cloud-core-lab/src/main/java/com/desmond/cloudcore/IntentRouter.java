package com.desmond.cloudcore;

import java.util.Optional;

/** Pure contract for a future consumer. No actions, Android dependencies or fallback to candidates. */
final class IntentRouter {
    enum Mode { DIAGNOSTIC }
    record Route(String intentId, IntentEngine.Profile profile, Mode mode) {}

    static Optional<Route> plan(IntentEngine.Outcome[] comparison) {
        var profile = IntentEngine.Profile.MORPHOLOGICAL;
        var decision = comparison[profile.ordinal()].decision();
        if (decision.intent().equals(IntentEngine.Intent.NONE)) return Optional.empty();
        return switch (decision.reason()) {
            case ALLOWED_PHRASE, INFLECTED_FORM, SYNONYM, ALTERNATIVE, PHONETIC_FORM ->
                    Optional.of(new Route(decision.intent().id(), profile, Mode.DIAGNOSTIC));
            default -> Optional.empty();
        };
    }
}
