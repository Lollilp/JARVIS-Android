package com.desmond.gptwake;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;

/** Deterministic advice for one goal. A plan contains observations and manual instructions. */
public final class DeparturePlanner {
    public static final int REVIEW_MINUTES = 5;
    private static final DateTimeFormatter LOCAL_DEADLINE =
            DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);

    public enum InputError { DEADLINE, NON_UNIQUE_DEADLINE, MINIMUM, UNAVAILABLE }
    public enum Warning { EXPIRED, SHORT_REVIEW_WINDOW, UNKNOWN_CHARGE, LOW_CHARGE }
    public enum Step {
        REVIEW_DEADLINE, REVISE_DEADLINE, CHECK_CHARGE, CHARGE, CHARGE_IF_BELOW, RECHECK_CHARGE, CONFIRM_MANUALLY
    }

    record Request(ZonedDateTime departure, int minimum, InputError error) {}
    public record Plan(ZonedDateTime capturedAt, ZonedDateTime departure, int minimum, OptionalInt observedCharge,
                       List<Warning> warnings, List<Step> steps) {
        public Plan {
            warnings = List.copyOf(warnings);
            steps = List.copyOf(steps);
        }
    }

    private DeparturePlanner() {}

    static Request validate(String localDeparture, String minimum, ZoneId zone) {
        if (localDeparture.length() != 16) return invalid(InputError.DEADLINE);
        LocalDateTime local;
        try {
            local = LocalDateTime.parse(localDeparture, LOCAL_DEADLINE);
        } catch (DateTimeParseException invalid) {
            return invalid(InputError.DEADLINE);
        }
        var offsets = zone.getRules().getValidOffsets(local);
        if (offsets.size() != 1) return invalid(InputError.NON_UNIQUE_DEADLINE);
        if (minimum.isEmpty() || minimum.length() > 3
                || minimum.chars().anyMatch(c -> c < '0' || c > '9')) return invalid(InputError.MINIMUM);
        int level = Integer.parseInt(minimum);
        if (CoreBatteryStatus.capacity(level).isEmpty()) return invalid(InputError.MINIMUM);
        return new Request(ZonedDateTime.ofStrict(local, offsets.get(0), zone), level, null);
    }

    static Plan plan(Request request, ZonedDateTime capturedAt, OptionalInt reading) {
        var charge = CoreBatteryStatus.capacity(reading.orElse(-1));
        var warnings = new ArrayList<Warning>(2);
        var steps = new ArrayList<Step>(4);
        Duration remaining = Duration.between(capturedAt.toInstant(), request.departure().toInstant());
        boolean expired = remaining.compareTo(Duration.ZERO) <= 0;
        boolean shortReview = !expired && remaining.compareTo(Duration.ofMinutes(REVIEW_MINUTES)) < 0;
        if (expired) warnings.add(Warning.EXPIRED);
        if (shortReview) warnings.add(Warning.SHORT_REVIEW_WINDOW);
        boolean lowCharge = charge.isPresent() && charge.getAsInt() < request.minimum();
        if (charge.isEmpty()) warnings.add(Warning.UNKNOWN_CHARGE);
        if (lowCharge) warnings.add(Warning.LOW_CHARGE);

        steps.add(Step.REVIEW_DEADLINE);
        if (expired || shortReview) {
            steps.add(Step.REVISE_DEADLINE);
        } else {
            if (charge.isEmpty()) {
                steps.add(Step.CHECK_CHARGE);
                steps.add(Step.CHARGE_IF_BELOW);
            } else if (lowCharge) {
                steps.add(Step.CHARGE);
                steps.add(Step.RECHECK_CHARGE);
            }
            steps.add(Step.CONFIRM_MANUALLY);
        }
        return new Plan(capturedAt, request.departure(), request.minimum(), charge, warnings, steps);
    }

    private static Request invalid(InputError error) { return new Request(null, 0, error); }
}
