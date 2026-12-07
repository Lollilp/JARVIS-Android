package com.desmond.gptwake;

import android.os.SystemClock;
import com.desmond.hybridcore.HybridCore;
import java.util.HashMap;
import java.util.Map;
import org.json.JSONException;
import org.json.JSONObject;

/** Opt-in comparison for the existing command stream. No command, audio or network interface. */
final class HybridShadow {
    enum Legacy { NO_MATCH, SMART_INBOX, SHOW_TIME, SHOW_DATE, OTHER }
    enum Match { AGREEMENT, DIFFERENT_INTENT, LEGACY_ONLY, SHADOW_ONLY, SHADOW_CLARIFICATION }
    record Attempt(HybridShadow owner, HybridCore.Turn turn) {}
    record Snapshot(long comparisons, long disagreements, long errors, long cpuMs, long elapsedUs,
                    long legacyDispatches, long voskLoads, long voskReleases, long activationsExcluded, Map<String, Long> routes,
                    Map<String, Long> guards, Map<String, Long> dialogue, Map<Match, Long> matches) {
        long revision() { return comparisons + errors + legacyDispatches + voskLoads + voskReleases + activationsExcluded; }

        Snapshot plus(Snapshot newer) {
            if (newer == null) return this;
            return new Snapshot(comparisons + newer.comparisons, disagreements + newer.disagreements,
                    errors + newer.errors, cpuMs + newer.cpuMs, elapsedUs + newer.elapsedUs,
                    legacyDispatches + newer.legacyDispatches, voskLoads + newer.voskLoads, voskReleases + newer.voskReleases,
                    activationsExcluded + newer.activationsExcluded, merge(routes, newer.routes),
                    merge(guards, newer.guards), merge(dialogue, newer.dialogue), merge(matches, newer.matches));
        }

        private static <K> Map<K, Long> merge(Map<K, Long> older, Map<K, Long> newer) {
            var sum = new HashMap<>(older);
            newer.forEach((key, value) -> sum.merge(key, value, Long::sum));
            return sum;
        }

        JSONObject json() throws JSONException {
            return new JSONObject()
                    .put("libraryVersion", HybridCore.LIBRARY_VERSION).put("verificationMode", "LOCAL_ONLY")
                    .put("comparisons", comparisons).put("disagreements", disagreements).put("errors", errors)
                    .put("workerCpuMs", cpuMs).put("elapsedUs", elapsedUs).put("legacyDispatches", legacyDispatches)
                    .put("activationsExcluded", activationsExcluded).put("voskLoads", voskLoads).put("voskReleases", voskReleases)
                    .put("shadowActions", 0).put("shadowNetworkRequests", 0)
                    .put("routes", new JSONObject(routes)).put("guards", new JSONObject(guards))
                    .put("dialogue", new JSONObject(dialogue)).put("agreement", counts(matches));
        }

        private static JSONObject counts(Map<Match, Long> matches) throws JSONException {
            var out = new JSONObject();
            for (var entry : matches.entrySet()) out.put(entry.getKey().name(), entry.getValue());
            return out;
        }
    }

    private final HybridCore.Session core;
    private final Map<String, Long> routes = new HashMap<>(), guards = new HashMap<>(), dialogue = new HashMap<>();
    private final Map<Match, Long> matches = new java.util.EnumMap<>(Match.class);
    private boolean closed;
    private long comparisons, disagreements, errors, cpuMs, elapsedUs, legacyDispatches, voskLoads, voskReleases, activationsExcluded;

    HybridShadow(HybridCore core) { this.core = core.newSession(); }

    synchronized Attempt begin(long now) {
        return closed ? null : new Attempt(this, core.begin(now));
    }

    record RouteEvidence(Legacy legacy, String decision, String intent, String reason) {}

    synchronized RouteEvidence compare(Attempt attempt, String free, String hit, long now) {
        if (closed || attempt == null || attempt.owner() != this) return null;
        long wall = System.nanoTime(), cpu = SystemClock.currentThreadTimeMillis();
        try {
            if (RussianWakeGate.TARGET.equals(free) || RussianWakeGate.TARGET.equals(hit)) {
                core.abandon(attempt.turn(), now);
                activationsExcluded++;
                return null;
            }
            var result = core.compare(attempt.turn(), free, now);
            if (result == null) return null;
            var legacy = legacy(hit);
            var match = classify(legacy, result);
            comparisons++;
            if (match != Match.AGREEMENT) disagreements++;
            matches.merge(match, 1L, Long::sum);
            routes.merge(legacy.name() + "/" + result.decision() + "/" + result.intent() + "/" + result.reason(), 1L, Long::sum);
            if (!result.guard().isEmpty()) guards.merge(result.guard(), 1L, Long::sum);
            dialogue.merge(result.dialogueEvent(), 1L, Long::sum);
            elapsedUs += Math.max(0, System.nanoTime() - wall) / 1_000L;
            cpuMs += Math.max(0, SystemClock.currentThreadTimeMillis() - cpu);
            return new RouteEvidence(legacy, result.decision(), result.intent(), result.reason());
        } catch (RuntimeException | LinkageError failure) {
            errors++;
            core.reset(HybridCore.End.ASR_FAILED, now);
            return null;
        }
    }

    synchronized void abandon(Attempt attempt, long now) {
        if (!closed && attempt != null && attempt.owner() == this) core.abandon(attempt.turn(), now);
    }

    synchronized void resetContext(long now) { core.reset(HybridCore.End.STREAM_RESET, now); }

    synchronized void close(long now) {
        closed = true;
        core.reset(HybridCore.End.CANCELLED, now);
    }

    synchronized void dispatch() { if (!closed) legacyDispatches++; }
    synchronized void model(boolean loaded) {
        if (!closed) {
            if (loaded) voskLoads++;
            else voskReleases++;
        }
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(comparisons, disagreements, errors, cpuMs, elapsedUs, legacyDispatches,
                voskLoads, voskReleases, activationsExcluded, Map.copyOf(routes), Map.copyOf(guards), Map.copyOf(dialogue), Map.copyOf(matches));
    }

    private static Legacy legacy(String hit) {
        if (hit == null) return Legacy.NO_MATCH;
        if (TdHandsFree.CHECK.equals(hit)) return Legacy.SMART_INBOX;
        if (RussianWakeGate.time(hit) || CoreReadOnlyAliases.candidate(hit) == CoreReadOnlyAliases.Intent.SHOW_TIME) return Legacy.SHOW_TIME;
        if (RussianWakeGate.DATE.equals(hit) || CoreReadOnlyAliases.candidate(hit) == CoreReadOnlyAliases.Intent.SHOW_DATE) return Legacy.SHOW_DATE;
        return Legacy.OTHER;
    }

    private static Match classify(Legacy legacy, HybridCore.Assessment result) {
        if ("CLARIFICATION_REQUIRED".equals(result.decision())) return Match.SHADOW_CLARIFICATION;
        if (!"ACCEPT".equals(result.decision())) return legacy == Legacy.NO_MATCH ? Match.AGREEMENT : Match.LEGACY_ONLY;
        if (legacy == Legacy.NO_MATCH) return Match.SHADOW_ONLY;
        return legacy.name().equals(result.intent()) ? Match.AGREEMENT : Match.DIFFERENT_INTENT;
    }
}
