package com.desmond.cloudcore;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One confirmed, expiring verification. All state and counters are owned by the UI thread. */
final class CloudVerification {
    static final int VERSION = 1;
    static final long NETWORK_LIMIT_MS = 15_000;
    private static final int MAX_EVENTS = 128;
    private static final Set<String> INTENTS = Set.of("SMART_INBOX", "SHOW_TIME", "SHOW_DATE", "BATTERY_STATUS");

    enum Mode { LOCAL_ONLY, CLOUD_MOCK, CLOUD_VERIFICATION }
    enum Event {
        PROPOSED, CONFIRMED, DECLINED, BLOCKED, MOCK_REQUEST, REAL_REQUEST, GATEWAY_MOCK_REPLY,
        CANCELLED, EXPIRED, LATE_RESPONSE, DUPLICATE_RESPONSE, PROTOCOL_ERROR,
        INTENT_MISMATCH, NETWORK_ERROR, LOCAL_RECHECK_PASSED, LOCAL_RECHECK_REJECTED
    }
    enum Cause { USER, BACKGROUND, LOCKED, RESET, MODE_CHANGED, NEW_TRIAL, EXPIRED }
    record Entry(long attempt, long offsetMs, Event event, Mode mode, Cause cause, TrialRunner.Error error) {}
    record Offer(long number, Mode mode, long deadline, HybridIntelligenceRouter.Decision candidate) {}
    static final class Request {
        private final Offer offer;
        private final UUID id = UUID.randomUUID();
        private boolean started, observed;

        Request(Offer offer) { this.offer = offer; }
        Offer offer() { return offer; }
        UUID id() { return id; }
        @Override public String toString() { return "VerificationRequest[redacted]"; }
    }
    record Reply(int version, UUID id, TrialRunner.CloudReply evidence) {
        @Override public String toString() { return "VerificationReply[redacted]"; }
    }
    record Receipt(Reply reply, TrialRunner.Error error, boolean sent, long elapsedMs) {}
    record Trace(List<Entry> events, Map<Event, Long> counts, Map<TrialRunner.Error, Long> errors,
                 long dropped, long revision, VoiceMetrics.Duration latency,
                 long estimatedMicros, long reservedMicros, long costSamples) {}

    interface Transport {
        Reply verify(PcmClip clip, Request request, long timeoutMs, BooleanSupplier stopped) throws TrialRunner.CloudFailure;
    }

    private final ArrayDeque<Entry> timeline = new ArrayDeque<>();
    private final EnumMap<Event, Long> counts = new EnumMap<>(Event.class);
    private final EnumMap<TrialRunner.Error, Long> errors = new EnumMap<>(TrialRunner.Error.class);
    private final VoiceMetrics.Duration latency = new VoiceMetrics.Duration();
    private Offer offer;
    private Request active;
    private long origin = -1, nextOffer, dropped, revision, estimatedMicros, reservedMicros, costSamples;

    static boolean eligible(HybridIntelligenceRouter.Decision decision) {
        return decision != null && decision.disposition() == HybridIntelligenceRouter.Disposition.NEEDS_CLOUD
                && decision.reason() == HybridIntelligenceRouter.Reason.SEMANTIC_REVIEW
                && INTENTS.contains(decision.intent().id());
    }

    Offer offer() { return offer; }
    Request active() { return active; }

    void propose(Mode mode, long deadline, HybridIntelligenceRouter.Decision candidate, boolean blocked, long now) {
        if (!eligible(candidate) || mode == Mode.LOCAL_ONLY || blocked || now >= deadline || offer != null || active != null) {
            log(null, mode, Event.BLOCKED, null, null, now);
            return;
        }
        offer = new Offer(++nextOffer, mode, deadline, candidate);
        log(offer, mode, Event.PROPOSED, null, null, now);
    }

    Request confirm(Offer expected, Mode mode, boolean safe, long now) {
        if (!available(expected, mode, safe, now)) {
            log(expected, mode, Event.BLOCKED, null, null, now);
            return null;
        }
        offer = null;
        active = new Request(expected);
        log(expected, mode, Event.CONFIRMED, null, null, now);
        return active;
    }

    boolean available(Offer expected, Mode mode, boolean safe, long now) {
        return safe && expected != null && offer == expected && active == null
                && expected.mode() == mode && now < expected.deadline();
    }

    void end(Cause cause, long now) {
        if (offer != null) {
            var event = switch (cause) {
                case USER -> Event.DECLINED;
                case EXPIRED -> Event.EXPIRED;
                default -> Event.CANCELLED;
            };
            log(offer, offer.mode(), event, cause, null, now);
            offer = null;
        }
        if (active != null) {
            // Keep no credentials, response or audio attached to a cancelled request.
            var current = active.offer();
            log(current, current.mode(), cause == Cause.EXPIRED ? Event.EXPIRED : Event.CANCELLED, cause, null, now);
            active = null;
        }
    }

    void started(Request request, long now) {
        if (request.started) return;
        request.started = true;
        var item = request.offer();
        log(item, item.mode(), item.mode() == Mode.CLOUD_MOCK ? Event.MOCK_REQUEST : Event.REAL_REQUEST, null, null, now);
    }

    /** Returns a diagnostic result only for a current, one-shot response. */
    HybridIntelligenceRouter.Decision finish(Request request, Receipt receipt, HybridIntelligenceRouter.Decision recheck,
                                             TrialRunner.Result evidence, boolean safe, long now) {
        var current = request.offer();
        Mode mode = current.mode();
        if (request.observed) {
            log(current, mode, Event.DUPLICATE_RESPONSE, null, null, now);
            return null;
        }
        request.observed = true;
        if (receipt.sent()) {
            started(request, now);
            if (mode == Mode.CLOUD_VERIFICATION) latency.add(receipt.elapsedMs());
        }
        if (request != active || !safe || now >= current.deadline()) {
            if (request == active) end(now >= current.deadline() ? Cause.EXPIRED : Cause.LOCKED, now);
            log(current, mode, Event.LATE_RESPONSE, null, null, now);
            return null;
        }
        active = null;
        var reply = receipt.reply();
        TrialRunner.Error error = receipt.error();
        if (error == null && !validReply(request, reply)) error = TrialRunner.Error.RESPONSE;
        if (error != null) {
            errors.merge(error, 1L, Long::sum);
            Event event = switch (error) {
                case RESPONSE, PROTOCOL_UNAVAILABLE -> Event.PROTOCOL_ERROR;
                case DUPLICATE -> Event.DUPLICATE_RESPONSE;
                default -> Event.NETWORK_ERROR;
            };
            log(current, mode, event, null, error, now);
            return current.candidate();
        }
        if (reply.evidence().mock() && mode == Mode.CLOUD_VERIFICATION) {
            log(current, mode, Event.GATEWAY_MOCK_REPLY, null, null, now);
        }
        if (!reply.evidence().mock()) {
            costSamples++;
            estimatedMicros += reply.evidence().estimatedMicros();
            reservedMicros = Math.max(reservedMicros, reply.evidence().reservedMicros());
        }
        if (!current.candidate().equals(recheck) || evidence == null) {
            log(current, mode, Event.LOCAL_RECHECK_REJECTED, null, null, now);
            return current.candidate();
        }
        var independent = HybridIntelligenceRouter.standalone(evidence.intents());
        if (independent.disposition() != HybridIntelligenceRouter.Disposition.ACCEPT || !INTENTS.contains(independent.intent().id())) {
            log(current, mode, Event.LOCAL_RECHECK_REJECTED, null, null, now);
            return current.candidate();
        }
        if (!independent.intent().equals(recheck.intent())) {
            log(current, mode, Event.INTENT_MISMATCH, null, null, now);
            return current.candidate();
        }
        log(current, mode, Event.LOCAL_RECHECK_PASSED, null, null, now);
        return HybridIntelligenceRouter.confirm(recheck, evidence);
    }

    static boolean validReply(Request request, Reply reply) {
        return reply != null && reply.version() == VERSION && request.id().equals(reply.id())
                && reply.evidence() != null
                && (request.offer().mode() != Mode.CLOUD_MOCK || reply.evidence().mock());
    }

    Trace trace() {
        return new Trace(List.copyOf(timeline), Map.copyOf(counts), Map.copyOf(errors), dropped, revision,
                latency, estimatedMicros, reservedMicros, costSamples);
    }

    private void log(Offer item, Mode mode, Event event, Cause cause, TrialRunner.Error error, long now) {
        if (origin < 0) origin = now;
        if (timeline.size() == MAX_EVENTS) {
            timeline.removeFirst();
            dropped++;
        }
        revision++;
        counts.merge(event, 1L, Long::sum);
        timeline.addLast(new Entry(item == null ? 0 : item.number(), now - origin, event, mode, cause, error));
    }

    // Strict wire framing. The only provider content is an independent transcript;
    // no provider-supplied intent, prompt, confidence, action or tool is part of this contract.
    static Reply readReply(JsonReader reader) throws IOException {
        var values = new HashMap<String, Object>();
        reader.beginObject();
        while (reader.hasNext()) {
            String name = reader.nextName();
            Object value = switch (name) {
                case "text", "request_id", "variant", "estimate_basis" -> {
                    if (reader.peek() != JsonToken.STRING) throw new IOException("Invalid string");
                    yield reader.nextString();
                }
                case "version", "provider_ms", "gateway_ms", "estimated_micros", "reserved_total_micros" -> {
                    if (reader.peek() != JsonToken.NUMBER) throw new IOException("Invalid number");
                    String number = reader.nextString();
                    if (!number.matches("0|[1-9][0-9]{0,15}")) throw new IOException("Invalid integer");
                    yield Long.valueOf(number);
                }
                case "mock" -> reader.nextBoolean();
                default -> throw new IOException("Unknown verification field");
            };
            if (values.putIfAbsent(name, value) != null) throw new IOException("Duplicate verification field");
        }
        reader.endObject();
        if (reader.peek() != JsonToken.END_DOCUMENT || values.size() != 10) throw new IOException("Invalid verification object");
        String text = (String) values.get("text"), id = (String) values.get("request_id");
        String basis = (String) values.get("estimate_basis");
        long provider = (long) values.get("provider_ms"), gateway = (long) values.get("gateway_ms");
        long estimate = (long) values.get("estimated_micros"), reserved = (long) values.get("reserved_total_micros");
        long version = (long) values.get("version");
        boolean mock = (boolean) values.get("mock");
        if (version != VERSION || text.length() > 4096
                || !id.matches("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}")
                || !"none".equals(values.get("variant"))
                || (mock ? (!"mock".equals(basis) || estimate != 0)
                         : !Set.of("provider_duration", "duration_estimate").contains(basis))
                || provider > gateway || gateway > 60_000 || estimate > 5_000_000 || reserved > 5_000_000) {
            throw new IOException("Invalid verification metadata");
        }
        return new Reply(VERSION, UUID.fromString(id), new TrialRunner.CloudReply(text, mock, provider, gateway, estimate,
                "provider_duration".equals(basis), reserved));
    }

    static Reply mock(Request request) throws TrialRunner.CloudFailure {
        String text = switch (request.offer().candidate().intent().id()) {
            case "SMART_INBOX" -> "джарвис сообщения";
            case "SHOW_TIME" -> "джарвис который час";
            case "SHOW_DATE" -> "джарвис какая сегодня дата";
            case "BATTERY_STATUS" -> "джарвис заряд батареи";
            default -> throw new TrialRunner.CloudFailure(TrialRunner.Error.RESPONSE);
        };
        // A synthetic fixture exercises confirmation. Hybrid never upgrades a mock to ACCEPT.
        return new Reply(VERSION, request.id(), new TrialRunner.CloudReply(text, true, 0, 0, 0, false, 0));
    }
}
