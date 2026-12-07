package com.desmond.gptwake;

import com.desmond.hybridcore.HybridCore;
import com.desmond.hybridcore.HybridCore.ReadOnlyIntent;
import java.util.EnumSet;
import java.util.Set;

import static com.desmond.hybridcore.HybridCore.ReadOnlyIntent.*;

/** Finite dispatch allowlist. A phrase becomes eligible only if signed V7 agrees with its intent. */
enum CoreReadOnlyRequest {
    BATTERY_ORIGINAL(HybridCore.BATTERY_REQUEST, BATTERY_STATUS, false),
    CURRENT_HOUR("джарвис который сейчас час", SHOW_TIME, true),
    CURRENT_TIME("джарвис скажи текущее время", SHOW_TIME, true),
    TODAY_NUMBER("джарвис какое сегодня число", SHOW_DATE, true),
    CURRENT_DATE("джарвис назови текущую дату", SHOW_DATE, true),
    BATTERY_REMAINING("джарвис сколько осталось заряда", BATTERY_STATUS, true),
    BATTERY_CURRENT("джарвис покажи текущий заряд батареи", BATTERY_STATUS, true);

    final String phrase;
    final ReadOnlyIntent intent;
    private final boolean natural;

    CoreReadOnlyRequest(String phrase, ReadOnlyIntent intent, boolean natural) {
        this.phrase = phrase;
        this.intent = intent;
        this.natural = natural;
    }

    boolean enabled(boolean battery, boolean naturalPhrases) {
        return (!natural || naturalPhrases) && (intent != BATTERY_STATUS || battery);
    }

    static Set<CoreReadOnlyRequest> verified(HybridCore core, boolean battery, boolean naturalPhrases) {
        var approved = EnumSet.noneOf(CoreReadOnlyRequest.class);
        for (var request : values()) {
            if (!request.enabled(battery, naturalPhrases)) continue;
            boolean matchesV7 = request == BATTERY_ORIGINAL ? core.supportsBatteryRequest()
                    : core.strictOrMorphologicalReadOnly(request.phrase) == request.intent;
            if (matchesV7) approved.add(request);
        }
        return Set.copyOf(approved);
    }

    static CoreReadOnlyRequest exact(Set<CoreReadOnlyRequest> approved, String phrase) {
        for (var request : approved) if (request.phrase.equals(phrase)) return request;
        return null;
    }
}
