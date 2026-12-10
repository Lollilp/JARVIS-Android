package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import com.desmond.gptwake.LocalExecutionEngine.Source;
import com.desmond.gptwake.StrategyEvaluationEngine.Route;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Compares saved phone preparation checks against an already validated current plan. */
public final class ExperienceCaseSelector {
    public enum Reason { ONLY_MATCH, TIME, CHARGE, SAVED_AT, SESSION_ID }

    public record Match(GoalExperience entry, long currentWindowSeconds, int currentCharge,
                        long timeDifferenceSeconds, int chargeDifference, Reason reason) {}

    private record Candidate(GoalExperience entry, long timeDifference, int chargeDifference) {}
    private static final long REVIEW_WINDOW_SECONDS = Duration.ofMinutes(DeparturePlanner.REVIEW_MINUTES).toSeconds();
    private static final Comparator<Candidate> ORDER = Comparator.comparingLong(Candidate::timeDifference)
            .thenComparingInt(Candidate::chargeDifference)
            .thenComparing(Comparator.comparingLong((Candidate c) -> c.entry().savedAtMs()).reversed())
            .thenComparing(c -> c.entry().evaluation().criteria().sessionId().toString());

    private ExperienceCaseSelector() {}

    /** Returns null when this snapshot and history supply no comparable case. */
    public static Match select(GoalPlan plan, Route route, List<GoalExperience> entries,
                               UUID currentRun, long nowMs) {
        if (plan == null || plan.goalId() != Goal.PREPARE_PHONE || route != Route.REQUIRED) return null;
        var current = plan.sourceSnapshot();
        long window = Duration.between(current.capturedAt(), current.departure()).toSeconds();
        if (window < REVIEW_WINDOW_SECONDS || current.observedCharge().isEmpty()) return null;

        int charge = current.observedCharge().getAsInt();
        var candidates = new ArrayList<Candidate>();
        for (var entry : entries) {
            var prior = entry.evaluation();
            var criteria = prior.criteria();
            var time = prior.time();
            var battery = prior.battery();
            if (!entry.current(nowMs) || criteria.goal() != plan.goalId() || criteria.route() != route
                    || criteria.sessionId().equals(currentRun) || criteria.minimum() != current.minimum()
                    || criteria.reviewMinutes() != DeparturePlanner.REVIEW_MINUTES
                    || time == null || time.source() != Source.DEVICE_CLOCK || time.value() < REVIEW_WINDOW_SECONDS
                    || battery == null || battery.source() != Source.BATTERY_MANAGER
                    || (battery.value() >= criteria.minimum()) != (charge >= current.minimum())) continue;

            // Both operands are nonnegative whole seconds. The signed difference cannot overflow.
            long timeDifference = Math.abs(time.value() - window);
            if (timeDifference <= REVIEW_WINDOW_SECONDS) {
                candidates.add(new Candidate(entry, timeDifference, Math.abs((int) battery.value() - charge)));
            }
        }
        if (candidates.isEmpty()) return null;
        candidates.sort(ORDER);
        var first = candidates.get(0);
        var reason = candidates.size() == 1 ? Reason.ONLY_MATCH : distinguish(first, candidates.get(1));
        return new Match(first.entry(), window, charge, first.timeDifference(), first.chargeDifference(), reason);
    }

    private static Reason distinguish(Candidate first, Candidate second) {
        if (first.timeDifference() != second.timeDifference()) return Reason.TIME;
        if (first.chargeDifference() != second.chargeDifference()) return Reason.CHARGE;
        if (first.entry().savedAtMs() != second.entry().savedAtMs()) return Reason.SAVED_AT;
        return Reason.SESSION_ID;
    }
}
