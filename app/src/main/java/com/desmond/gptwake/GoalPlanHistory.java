package com.desmond.gptwake;

import com.desmond.gptwake.CoreGoalSession.Goal;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.OptionalInt;
import java.util.UUID;

/** Stores two historical snapshots in the same preferences transaction as the v1 goal draft. */
record GoalPlanHistory(GoalPlan latest, GoalPlan previous) {
    private static final String VERSION = "1";
    private static final int MAX_LENGTH = 512;
    private static final DateTimeFormatter LOCAL_DEADLINE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT);

    String encode(String draft) {
        return String.join("\n", VERSION, draft, latest.planId().toString(), latest.createdAt().toString(),
                encodeRevision(latest), previous == null ? "" : encodeRevision(previous));
    }

    private static String encodeRevision(GoalPlan revision) {
        var snapshot = revision.sourceSnapshot();
        return String.join("|", Long.toString(revision.version()), snapshot.capturedAt().toString(),
                snapshot.departure().toString(), Integer.toString(snapshot.minimum()),
                snapshot.observedCharge().isPresent() ? Integer.toString(snapshot.observedCharge().getAsInt()) : "?");
    }

    static GoalPlanHistory decode(String encoded, String draft, Goal goal) {
        if (encoded == null || draft == null || goal == null || encoded.length() > MAX_LENGTH) return null;
        var fields = encoded.split("\n", -1);
        if (fields.length != 6 || !VERSION.equals(fields[0]) || !draft.equals(fields[1])) return null;
        try {
            var id = UUID.fromString(fields[2]);
            var created = Instant.parse(fields[3]);
            var latest = decodeRevision(fields[4], goal, id, created);
            var previous = fields[5].isEmpty() ? null : decodeRevision(fields[5], goal, id, created);
            if (previous == null ? latest.version() != 1 : previous.version() != latest.version() - 1) return null;
            var history = new GoalPlanHistory(latest, previous);
            return encoded.equals(history.encode(draft)) ? history : null;
        } catch (IllegalArgumentException | DateTimeException invalid) {
            return null;
        }
    }

    private static GoalPlan decodeRevision(String encoded, Goal goal, UUID id, Instant created) {
        var fields = encoded.split("\\|", -1);
        if (fields.length != 5) throw new IllegalArgumentException("Invalid snapshot");
        long version = Long.parseLong(fields[0]);
        var captured = ZonedDateTime.parse(fields[1]);
        var departure = ZonedDateTime.parse(fields[2]);
        var request = DeparturePlanner.validate(LOCAL_DEADLINE.format(departure), fields[3], captured.getZone());
        if (request.error() != null || !request.departure().equals(departure)
                || (version == 1 && !created.equals(captured.toInstant()))) {
            throw new IllegalArgumentException("Invalid departure or first revision");
        }
        OptionalInt charge = fields[4].equals("?") ? OptionalInt.empty()
                : CoreBatteryStatus.capacity(Integer.parseInt(fields[4]));
        var snapshot = DeparturePlanner.plan(request, captured, charge);
        return GoalDecompositionEngine.revision(goal, snapshot, id, version, created);
    }
}
