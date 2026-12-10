package com.desmond.gptwake;

import java.util.List;
import java.util.Objects;

/** A deliberate local memory of one check, with an independently editable user assessment. */
public record GoalExperience(long revision, long savedAtMs, OutcomeEvaluation.Evaluation evaluation,
                             Rating rating, long ratedAtMs) {
    public enum Rating { NONE, READY, NOT_READY, UNSURE }
    public enum Result { SAVED, UNCHANGED, DELETED, CONFLICT, DENIED, UNAVAILABLE, UNCERTAIN }

    public record History(long revision, List<GoalExperience> entries) {
        public History {
            entries = List.copyOf(entries);
        }
    }

    public GoalExperience {
        Objects.requireNonNull(evaluation);
        Objects.requireNonNull(rating);
        if (revision < 1 || !evaluation.saveable() || savedAtMs < evaluation.evaluatedAtMs()
                || (rating == Rating.NONE ? ratedAtMs != 0 : ratedAtMs < savedAtMs)) {
            throw new IllegalArgumentException("Invalid goal experience");
        }
    }

    public boolean current(long now) {
        return now >= savedAtMs && now - savedAtMs < CoreGoalMemory.MAX_AGE_MS;
    }

    public long visibleUntilMs() {
        return Math.min(savedAtMs, Long.MAX_VALUE - CoreGoalMemory.MAX_AGE_MS) + CoreGoalMemory.MAX_AGE_MS;
    }
}
