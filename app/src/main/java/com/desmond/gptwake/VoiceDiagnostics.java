package com.desmond.gptwake;

import java.util.Arrays;

/** Process-local metrics. Producers can pass only a known event and numeric measurements. */
public final class VoiceDiagnostics {
    public enum Stage { MIC, VAD, ASR, GATE, INBOX, SOUND, REACQUIRE }

    public enum Event {
        MIC_START(Stage.MIC), MIC_FIRST_FRAME(Stage.MIC), MIC_MIN_BUFFER(Stage.MIC),
        MIC_INIT_ERROR(Stage.MIC), MIC_START_ERROR(Stage.MIC), MIC_READ_ERROR(Stage.MIC),
        MIC_PERMISSION(Stage.MIC), MIC_ERROR(Stage.MIC), MIC_STOP(Stage.MIC),
        VAD_ACCEPTED(Stage.VAD), VAD_SHORT(Stage.VAD), VAD_LONG(Stage.VAD),
        VAD_BUSY(Stage.VAD), VAD_ERROR(Stage.VAD),
        TRIAL_MARKED(Stage.VAD), TRIAL_NO_SEGMENT(Stage.VAD),
        TRIAL_ONE_SEGMENT(Stage.VAD), TRIAL_MULTIPLE_SEGMENTS(Stage.VAD),
        ASR_SUBMITTED(Stage.ASR), ASR_RUNNING(Stage.ASR), ASR_DONE(Stage.ASR),
        ASR_ERROR(Stage.ASR), ASR_STALE(Stage.ASR),
        FREE_START(Stage.ASR), FREE_EMPTY(Stage.ASR), FREE_TEXT(Stage.ASR), FREE_ERROR(Stage.ASR),
        GRAMMAR_START(Stage.ASR), GRAMMAR_EMPTY(Stage.ASR), GRAMMAR_TEXT(Stage.ASR), GRAMMAR_ERROR(Stage.ASR),
        GATE_CANDIDATE(Stage.GATE), GATE_MATCH(Stage.GATE), GATE_MISMATCH(Stage.GATE),
        GATE_NO_RULE(Stage.GATE), HIT_IGNORED(Stage.GATE), HIT_REPEAT(Stage.GATE),
        HIT_STANDBY(Stage.GATE), HIT_EVAL(Stage.GATE), HIT_CALL(Stage.GATE), HIT_ACCEPTED(Stage.GATE),
        INBOX_EXACT(Stage.INBOX), INBOX_FALLBACK(Stage.INBOX), INBOX_REJECTED(Stage.INBOX),
        INBOX_CONFLICT(Stage.INBOX), INBOX_PHRASE_UNAVAILABLE(Stage.INBOX), INBOX_DISPATCH(Stage.INBOX), INBOX_ALLOWED(Stage.INBOX),
        INBOX_DISABLED(Stage.INBOX), INBOX_LOCKED(Stage.INBOX), INBOX_SERVICE(Stage.INBOX),
        INBOX_CONTROLLER(Stage.INBOX), INBOX_TDLIB(Stage.INBOX), INBOX_SYNC(Stage.INBOX),
        INBOX_PARTIAL(Stage.INBOX), INBOX_READY(Stage.INBOX),
        SOUND_INBOX(Stage.SOUND), SOUND_NEURAL(Stage.SOUND), SOUND_CLIP(Stage.SOUND),
        SOUND_DISABLED(Stage.SOUND), SOUND_SILENT(Stage.SOUND), SOUND_UNAVAILABLE(Stage.SOUND),
        SOUND_RENDER_ERROR(Stage.SOUND), SOUND_RENDER_TIMEOUT(Stage.SOUND), SOUND_RENDERED(Stage.SOUND),
        SOUND_ASSET_ERROR(Stage.SOUND), SOUND_FOCUS_DENIED(Stage.SOUND), SOUND_FOCUS_LOST(Stage.SOUND),
        SOUND_TRACK_INIT(Stage.SOUND), SOUND_TRACK_WRITE(Stage.SOUND), SOUND_STARTED(Stage.SOUND),
        SOUND_DONE(Stage.SOUND), SOUND_INTERRUPTED(Stage.SOUND), SOUND_REPORT_CHANGED(Stage.SOUND),
        SOUND_TIMEOUT(Stage.SOUND), SOUND_ERROR(Stage.SOUND), SOUND_UNKNOWN(Stage.SOUND),
        MIC_RELEASED(Stage.REACQUIRE), MIC_RELEASE_PENDING(Stage.REACQUIRE),
        RETURN_START(Stage.REACQUIRE), RETURN_WAIT_CALL(Stage.REACQUIRE), RETURN_OK(Stage.REACQUIRE),
        RETURN_CAPTURE_ERROR(Stage.REACQUIRE), RETURN_TIMEOUT(Stage.REACQUIRE), RETURN_CANCELLED(Stage.REACQUIRE);

        final Stage stage;
        Event(Stage stage) { this.stage = stage; }
        public Stage stage() { return stage; }
    }

    public enum Capture { UNKNOWN, ABSENT, SILENCED, LIVE }

    enum Speech { COMMAND, ACTIVATION, NAME_ONLY, UNCLASSIFIED, DICTATION }
    enum Name { FIRST, AFTER_GREETING, ELSEWHERE, MISSING, NO_TEXT, NOT_INSPECTED }
    enum Route { ROUTED, FREE_EMPTY, FREE_NOT_ROUTABLE, RESTRICTED_EMPTY, RESTRICTED_MISMATCH,
        RESTRICTED_ERROR, INBOX_CONFLICT, DICTATION_READY, DICTATION_REFUSED, ASR_ERROR }
    enum QueueState { IDLE, IN_FLIGHT, RESULT_READY }
    enum Alert { FOREGROUND, BACKGROUND, DEFERRED_AUDIO, DEFERRED_DRAFT, DEFERRED_RATE, COALESCED,
        REVOKED, EXPIRED, SKIPPED_STANDBY, SKIPPED_CALL, ATTEMPTED, TTS_UNAVAILABLE, HANDOFF_LOST }


    public enum Timing {
        VAD_END_ESTIMATE(Stage.VAD), VAD_SEGMENT_LENGTH(Stage.VAD), ASR_QUEUE(Stage.ASR), ASR_RESULT(Stage.ASR),
        CONTROLLER_QUEUE(Stage.GATE), SOUND_START(Stage.SOUND), MIC_RETURN(Stage.REACQUIRE);

        private final Stage stage;
        Timing(Stage stage) { this.stage = stage; }
        public Stage stage() { return stage; }
    }

    // Fixed bounds keep memory and snapshot cost independent of session duration.
    private static final int[] BOUNDS_MS = {10, 25, 50, 100, 200, 350, 500, 650, 800, 1000,
            1500, 2000, 3000, 5000, 8000, 12000, 20000};

    private volatile Session current;
    private boolean closed;

    synchronized void setEnabled(boolean enabled) {
        if (!enabled) discard();
        else if (!closed && current == null) current = new Session();
    }

    synchronized void reset() {
        if (current != null) {
            discard();
            current = new Session();
        }
    }

    synchronized void close() {
        closed = true;
        discard();
    }

    private void discard() {
        if (current != null) current.discard();
        current = null;
    }

    Session session() { return current; }
    synchronized Snapshot snapshot() { return current == null ? null : current.snapshot(); }

    /** A session handle is captured before posting work or starting a platform operation. */
    static final class Session {
        private final long[] counts = new long[Event.values().length];
        private final Event[] last = new Event[Stage.values().length];
        private final long[] millis = new long[Event.values().length];
        private final long[] timedOperation = new long[Event.values().length];
        private final long[] visibleOperation = new long[Stage.values().length];
        private final long[][] timings = new long[Timing.values().length][BOUNDS_MS.length + 1];
        private final String seriesId = java.util.UUID.randomUUID().toString();
        private final java.util.Map<String, Long> outcomes = new java.util.LinkedHashMap<>();
        private long revision;
        private long sequence;
        private long trialSequence, activeTrial;
        private int trialSegments;
        private boolean discarded;
        private HybridShadow shadow;
        private boolean shadowUnavailable;

        synchronized HybridShadow shadow() { return shadow; }

        synchronized void setShadow(com.desmond.hybridcore.HybridCore core, boolean unavailable, long now) {
            if (discarded) return;
            if (shadow != null) {
                shadow.close(now);
                revision += shadow.snapshot().revision();
            }
            revision++;
            shadow = core == null ? null : new HybridShadow(core);
            shadowUnavailable = unavailable;
        }

        synchronized boolean shadowUnavailable() { return shadowUnavailable; }

        Session() { Arrays.fill(millis, -1); }

        synchronized void record(Event event, long durationMs) {
            if (!discarded) {
                visibleOperation[event.stage.ordinal()] = ++sequence;
                update(event, durationMs, sequence, true);
            }
        }

        synchronized Operation begin(Event event) {
            if (discarded) return null;
            record(event, -1);
            return new Operation(this, event.stage, sequence);
        }

        private void update(Event event, long durationMs, long operation, boolean visible) {
            revision++;
            int index = event.ordinal();
            counts[index]++;
            if (durationMs >= 0 && operation >= timedOperation[index]) {
                millis[index] = durationMs;
                timedOperation[index] = operation;
            }
            if (visible) last[event.stage.ordinal()] = event;
        }

        synchronized void event(Operation op, Event event, long durationMs, boolean end) {
            if (discarded || op.finished || op.stage != event.stage) return;
            op.finished = end;
            update(event, durationMs, op.sequence, visibleOperation[op.stage.ordinal()] == op.sequence);
            switch (event) {
                case ASR_RUNNING -> timing(Timing.ASR_QUEUE, op.elapsedMs());
                case ASR_DONE -> timing(Timing.ASR_RESULT, durationMs);
                case SOUND_STARTED -> timing(Timing.SOUND_START, op.elapsedMs());
                case RETURN_OK -> timing(Timing.MIC_RETURN, durationMs);
                default -> { }
            }
        }

        synchronized void related(Operation op, Event event) {
            if (!discarded && !op.finished) record(event, -1);
        }

        synchronized boolean active(Operation op) { return !discarded && !op.finished; }

        synchronized long markTrial() {
            if (discarded || activeTrial != 0) return 0;
            activeTrial = ++trialSequence;
            trialSegments = 0;
            record(Event.TRIAL_MARKED, -1);
            return activeTrial;
        }

        synchronized void segmentEmitted() {
            if (!discarded && activeTrial != 0) trialSegments++;
        }

        synchronized void finishTrial(long id) {
            if (discarded || id == 0 || id != activeTrial) return;
            activeTrial = 0;
            record(trialSegments == 0 ? Event.TRIAL_NO_SEGMENT
                    : trialSegments == 1 ? Event.TRIAL_ONE_SEGMENT : Event.TRIAL_MULTIPLE_SEGMENTS, -1);
            trialSegments = 0;
        }

        synchronized void timing(Timing timing, long ms) {
            if (discarded || ms < 0) return;
            int bucket = 0;
            while (bucket < BOUNDS_MS.length && ms > BOUNDS_MS[bucket]) bucket++;
            timings[timing.ordinal()][bucket]++;
            revision++;
        }

        private void outcome(String key) {
            if (discarded) return;
            outcomes.merge(key, 1L, Long::sum);
            revision++;
        }

        synchronized void segment(Event disposition, QueueState queue, Capture microphone, long ms) {
            outcome("segment/" + disposition.name() + "/" + queue.name() + "/" + microphone.name());
            timing(Timing.VAD_SEGMENT_LENGTH, ms);
        }

        synchronized void speech(Speech type, Name name, Route result) {
            outcome("speech/" + type.name() + "/" + name.name() + "/" + result.name());
        }

        synchronized void alert(Alert event) { outcome("alert/" + event.name()); }

        synchronized org.json.JSONObject report() throws org.json.JSONException {
            if (discarded) return null;
            var data = shadow == null ? null : shadow.snapshot();
            var json = data == null ? new org.json.JSONObject() : data.json();
            var eventCounts = new org.json.JSONObject();
            var lastMs = new org.json.JSONObject();
            for (Event event : Event.values()) {
                if (counts[event.ordinal()] > 0) eventCounts.put(event.name(), counts[event.ordinal()]);
                if (millis[event.ordinal()] >= 0) lastMs.put(event.name(), millis[event.ordinal()]);
            }
            var durationStats = new org.json.JSONObject();
            Snapshot summary = snapshot();
            for (Timing timing : Timing.values()) {
                long samples = summary.timingCount(timing);
                if (samples != 0) durationStats.put(timing.name(), new org.json.JSONObject()
                        .put("samples", samples).put("p50UpperMs", summary.timingUpperMs(timing, 50))
                        .put("p95UpperMs", summary.timingUpperMs(timing, 95)));
            }
            return json.put("schemaVersion", 2).put("seriesId", seriesId)
                    .put("revision", revision + (data == null ? 0 : data.revision()))
                    .put("shadowEnabled", data != null).put("verificationMode", "LOCAL_ONLY")
                    .put("shadowActions", 0).put("shadowNetworkRequests", 0)
                    .put("events", eventCounts).put("lastDurationsMs", lastMs)
                    .put("timing", durationStats).put("outcomes", new org.json.JSONObject(outcomes));
        }

        synchronized Snapshot snapshot() {
            long[][] copy = new long[timings.length][];
            for (int i = 0; i < copy.length; i++) copy[i] = timings[i].clone();
            return new Snapshot(counts.clone(), last.clone(), millis.clone(), copy, activeTrial != 0);
        }

        synchronized void discard() {
            discarded = true;
            if (shadow != null) shadow.close(android.os.SystemClock.elapsedRealtime());
            shadow = null;
            shadowUnavailable = false;
            outcomes.clear();
            Arrays.fill(counts, 0);
            Arrays.fill(last, null);
            Arrays.fill(millis, -1);
            for (long[] timing : timings) Arrays.fill(timing, 0);
            activeTrial = 0;
            trialSegments = 0;
        }
    }

    static final class Operation {
        private final Session session;
        private final Stage stage;
        private final long sequence;
        private final long started = System.nanoTime();
        private boolean finished;
        private Event restricted;

        Operation(Session session, Stage stage, long sequence) {
            this.session = session;
            this.stage = stage;
            this.sequence = sequence;
        }

        void event(Event event) { session.event(this, event, -1, false); }
        void event(Event event, long durationMs) {
            if (event == Event.GRAMMAR_EMPTY || event == Event.GRAMMAR_TEXT || event == Event.GRAMMAR_ERROR) restricted = event;
            session.event(this, event, durationMs, false);
        }
        Event restricted() { return restricted; }
        void speech(Speech type, Name name, Route result) {
            synchronized (session) {
                if (session.active(this)) session.speech(type, name, result);
            }
        }
        long elapsedMs() { return (System.nanoTime() - started) / 1_000_000L; }
        void finish(Event event) { session.event(this, event, elapsedMs(), true); }
        void recordRelated(Event event) { session.related(this, event); }
        boolean active() { return session.active(this); }
    }

    static void record(Session session, Event event) { record(session, event, -1); }

    static void record(Session session, Event event, long durationMs) {
        if (session != null) session.record(event, durationMs);
    }

    static Operation begin(Session session, Event event) {
        return session == null ? null : session.begin(event);
    }

    static void mark(Operation op, Event event) { if (op != null) op.event(event); }
    static void finish(Operation op, Event event) { if (op != null) op.finish(event); }

    public static final class Snapshot {
        private final long[] counts;
        private final Event[] last;
        private final long[] millis;

        private final long[][] timings;
        private final boolean trialActive;

        private Snapshot(long[] counts, Event[] last, long[] millis, long[][] timings, boolean trialActive) {
            this.counts = counts;
            this.last = last;
            this.millis = millis;
            this.timings = timings;
            this.trialActive = trialActive;
        }

        public long count(Event event) { return counts[event.ordinal()]; }
        public Event last(Stage stage) { return last[stage.ordinal()]; }
        public long durationMs(Event event) { return millis[event.ordinal()]; }
        public boolean trialActive() { return trialActive; }

        public long timingCount(Timing timing) {
            long count = 0;
            for (long value : timings[timing.ordinal()]) count += value;
            return count;
        }

        /** Upper bound of the sampled percentile's bucket. -1 is empty, -2 is overflow. */
        public int timingUpperMs(Timing timing, int percentile) {
            if (percentile < 1 || percentile > 100) throw new IllegalArgumentException("percentile");
            long count = timingCount(timing);
            if (count == 0) return -1;
            long rank = (long) Math.ceil(count * (percentile / 100.0));
            long seen = 0;
            long[] buckets = timings[timing.ordinal()];
            for (int i = 0; i < BOUNDS_MS.length; i++) {
                seen += buckets[i];
                if (seen >= rank) return BOUNDS_MS[i];
            }
            return -2;
        }
    }
}
