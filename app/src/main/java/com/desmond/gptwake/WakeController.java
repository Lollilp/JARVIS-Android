package com.desmond.gptwake;

import android.content.Context;
import android.content.res.AssetManager;
import android.os.SystemClock;
import com.desmond.hybridcore.HybridCore;
import com.desmond.hybridcore.ReadOnlyDialogue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Wake-word state machine. Every transition runs on one serial scheduled executor so that the
 * capture thread, the AudioManager callbacks and the service lifecycle can never race on state.
 */
public final class WakeController implements AudioProbe.WakeListener, AudioStateMonitor.Listener {

    public enum State {
        STARTING, KWS_MODEL_LOADING, KWS_LISTENING, MIC_HANDOFF, CHATGPT_LAUNCHING,
        VOICE_ACTIVE, EXTERNAL_COMMUNICATION, KWS_REACQUIRING, ERROR, STOPPED
    }

    private static final long HANDOFF_CAPTURE_GONE_TIMEOUT_MS = 500;
    private static final long HANDOFF_DRAIN_MS = 250;
    private static final long VOICE_CONFIRM_MS = 5000;
    private static final long DEEPLINK_CONFIRM_MS = 7000;
    private static final long VOICE_END_DEBOUNCE_MS = 1500;
    private static final long REACQUIRE_CONFIRM_MS = 3000;
    private static final int MAX_MIC_STARTS = 2;
    private static final long MIC_RETRY_DELAY_MS = 200;
    private static final long MIC_FAILURE_WINDOW_MS = 10_000;

    // Also serializes teardown with the next service instance after a quick Stop/Start.
    private static final ScheduledExecutorService EXEC =
            Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "wake-state"));

    private final Context ctx;
    private final KwsEngine kws;
    private final WakeFeedback feedback;
    private final ScheduledExecutorService exec;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean stopped = new AtomicBoolean();
    private final Object readOnlyLock = new Object();
    private volatile long readOnlyLifecycle;
    private volatile ReadOnlyDialogue contextDialogue;
    private volatile java.util.Set<CoreReadOnlyRequest> standaloneRequests = java.util.Set.of();

    private volatile State state = State.STOPPED;
    private long launchStartedAt;
    private boolean deeplinkTried;
    private long voiceEndCandidateSince;
    private long lastAcceptedHitMs;
    private volatile long rawHits;
    private volatile long acceptedHits;
    private volatile long suppressedHits;
    private volatile long sessionStartedMs = -1;
    private volatile long sessionCpuStartMs;
    private volatile long confirmedVoiceSessions;
    private volatile long localCommands;
    private volatile boolean standby;
    private final VoiceDiagnostics diagnostics = new VoiceDiagnostics();
    private final java.util.concurrent.atomic.AtomicLong shadowSettings = new java.util.concurrent.atomic.AtomicLong();
    private VoiceDiagnostics.Operation returnMetrics;
    private long phase;
    private long lastCaptureFailure = -MIC_FAILURE_WINDOW_MS;
    private int captureFailures;
    private volatile String microphoneFault = "";
    private volatile String lastLocalReport = "";

    @Override
    public VoiceDiagnostics.Session diagnosticSession() { return diagnostics.session(); }

    public VoiceDiagnostics.Snapshot voiceDiagnostics() { return diagnostics.snapshot(); }

    public void setVoiceDiagnostics(boolean enabled) {
        if (!enabled) {
            diagnostics.setEnabled(false);
            return;
        }
        android.os.PowerManager power = ctx.getSystemService(android.os.PowerManager.class);
        android.app.KeyguardManager keyguard = ctx.getSystemService(android.app.KeyguardManager.class);
        if (!stopped.get() && power != null && power.isInteractive()
                && keyguard != null && !keyguard.isKeyguardLocked()) diagnostics.setEnabled(true);
    }

    public record ShadowStatus(boolean enabled, boolean unavailable, long comparisons, long disagreements, long dispatches) {}

    public ShadowStatus shadowStatus() {
        var session = diagnostics.session();
        var shadow = session == null ? null : session.shadow();
        var stats = session == null ? null : session.shadowTotals();
        return new ShadowStatus(shadow != null, session != null && session.shadowUnavailable(),
                stats == null ? 0 : stats.comparisons(), stats == null ? 0 : stats.disagreements(),
                stats == null ? 0 : stats.legacyDispatches());
    }

    public void setHybridShadow(boolean enabled) {
        long setting = shadowSettings.incrementAndGet();
        var session = diagnostics.session();
        if (session == null) return;
        if (!enabled) {
            session.setShadow(null, false, android.os.SystemClock.elapsedRealtime());
            return;
        }
        if (!TdHandsFree.unlocked(ctx) || stopped.get()) return;
        exec.execute(() -> {
            if (setting != shadowSettings.get() || session != diagnostics.session()
                    || !TdHandsFree.unlocked(ctx) || stopped.get() || session.shadow() != null) return;
            try (var contract = ctx.getAssets().open(com.desmond.hybridcore.HybridCore.CONTRACT_ASSET);
                 var bundle = ctx.getAssets().open(com.desmond.hybridcore.HybridCore.LIBRARY_ASSET)) {
                var core = com.desmond.hybridcore.HybridCore.open(contract, bundle);
                synchronized (session) {
                    if (setting == shadowSettings.get() && TdHandsFree.unlocked(ctx) && !stopped.get()) {
                        session.setShadow(core, false, android.os.SystemClock.elapsedRealtime());
                    }
                }
            } catch (Exception | LinkageError invalidLibrary) {
                synchronized (session) {
                    if (setting == shadowSettings.get()) session.setShadow(null, true, android.os.SystemClock.elapsedRealtime());
                }
            }
        });
    }

    public String shadowReport() {
        var session = diagnostics.session();
        if (session == null || !TdHandsFree.unlocked(ctx)) return null;
        try {
            var json = session.report();
            if (json == null) return null;
            json.put("appVersionName", BuildConfig.VERSION_NAME).put("appVersionCode", BuildConfig.VERSION_CODE);
            json.put("telegramEnabled", BuildConfig.TELEGRAM_ENABLED);
            json.put("denisPreparedSelected", WakeFeedback.preparedVoiceSelected(ctx));
            json.put("microphone", AudioStateMonitor.diagnosticCapture().name()).put("controller", state.name());
            json.put("microphoneOwner", AudioProbe.diagnosticOwner());
            if (!microphoneFault.isEmpty()) json.put("microphoneFault", microphoneFault);
            var power = ctx.getSystemService(android.os.PowerManager.class);
            if (power != null) json.put("thermalStatus", power.getCurrentThermalStatus());
            long pss = android.os.Debug.getPss();
            if (pss > 0) json.put("processPssKb", pss);
            return diagnostics.session() == session && TdHandsFree.unlocked(ctx) ? json.toString(2) : null;
        } catch (org.json.JSONException | RuntimeException unavailable) {
            return null;
        }
    }

    private static void markShadowDispatch(VoiceDiagnostics.Session session, VoiceDiagnostics.Attempt attempt) {
        var shadow = session == null ? null : session.shadow();
        if (shadow != null) shadow.dispatch();
        if (session != null) session.dispatched(attempt);
    }

    public void resetVoiceDiagnostics() { diagnostics.reset(); }

    public void markVoiceDiagnosticTrial() {
        VoiceDiagnostics.Session session = diagnostics.session();
        if (session == null || state != State.KWS_LISTENING
                || WakeWordStore.read(ctx).language != WakeLanguage.RUSSIAN) return;
        long trial = session.markTrial();
        if (trial != 0) later(() -> session.finishTrial(trial), 12000);
    }

    public WakeController(Context c) {
        this(c, new KwsEngine(), EXEC, new WakeFeedback(c));
    }

    WakeController(Context c, KwsEngine kws, ScheduledExecutorService exec) {
        this(c, kws, exec, null);
    }

    WakeController(Context c, KwsEngine kws, ScheduledExecutorService exec, WakeFeedback feedback) {
        this.ctx = c.getApplicationContext();
        this.feedback = feedback;
        this.kws = kws;
        this.kws.setAppContext(this.ctx);
        this.kws.setDiagnostics(diagnostics);
        if (feedback != null) feedback.setDiagnostics(diagnostics);
        this.exec = exec;
    }

    boolean callsAllowed(){return !stopped.get()&&!standby&&state!=State.ERROR&&state!=State.STOPPED&&!hasCommunication();}

    public State state() {
        return state;
    }

    public String microphoneFault() { return microphoneFault; }

    public KwsEngine engine() {
        return kws;
    }

    private void set(State s) {
        if (stopped.get() && s != State.STOPPED) return;
        if (state != s) {
            L.i("STATE " + state + " -> " + s);
            Measure.event("STATE", Measure.jstr("from", state.name()) + "," + Measure.jstr("to", s.name()));
            state = s;
            phase++;
        }
    }

    public void start() {
        if (!started.compareAndSet(false, true)) return;
        post(() -> {
            sessionCpuStartMs = android.os.Process.getElapsedCpuTime();
            sessionStartedMs = SystemClock.elapsedRealtime();
            set(State.STARTING);
            AudioStateMonitor.install(ctx);
            KwsEngine.customKeywordLine = WakeWordStore.keywordLine(ctx);
            KwsEngine.keywordsThreshold = WakeWordStore.threshold(ctx);
            L.i("WAKEWORD phrase=" + WakeWordStore.phrase(ctx));
            AudioStateMonitor.setListener(this);
            AudioProbe.bind(kws, this);
            AudioProbe.setFeeding(false);   // capture first, feed after the model is ready
            boolean captureDeferred = hasCommunication();
            if (!captureDeferred) AudioProbe.start("FGS");
            set(State.KWS_MODEL_LOADING);
            loadModel(captureDeferred);
        });
    }

    private void loadModel(boolean captureDeferred) {
        try {
            AssetManager am = ctx.getAssets();
            kws.configure(WakeWordStore.read(ctx));
            kws.load(am);
            if (stopped.get()) return;
            if ((BuildConfig.CORE_CONTEXT_DIALOGUE || BuildConfig.CORE_BATTERY_VOICE || BuildConfig.CORE_NATURAL_READ_ONLY)
                    && !BuildConfig.TELEGRAM_ENABLED) {
                try (var contract = am.open(HybridCore.CONTRACT_ASSET);
                     var v7 = am.open(HybridCore.LIBRARY_ASSET)) {
                    var core = HybridCore.open(contract, v7);
                    if (BuildConfig.CORE_CONTEXT_DIALOGUE) contextDialogue = core.newReadOnlyDialogue();
                    standaloneRequests = CoreReadOnlyRequest.verified(core, BuildConfig.CORE_BATTERY_VOICE,
                            BuildConfig.CORE_NATURAL_READ_ONLY);
                } catch (Exception | LinkageError unavailable) {
                    L.i("CORE_CONTEXT_LIBRARY_UNAVAILABLE");
                }
            }
            if (hasCommunication()) {
                pauseForCommunication();
                return;
            }
            // A call may have ended while the model was loading, before any capture was started.
            if (captureDeferred) AudioProbe.start("FGS");
            if (!prepareStream()) return;
            AudioProbe.setFeeding(true);
            if (AudioProbe.isRunning()) {
                set(State.KWS_LISTENING);
                L.i("KWS_READY");
            } else {
                long loading = phase;
                later(() -> {
                    if (!currentPhase(loading, null)) return;
                    if (state == State.KWS_MODEL_LOADING && !AudioProbe.isRunning()) {
                        reacquire(diagnosticSession());
                    }
                }, REACQUIRE_CONFIRM_MS);
            }
        } catch (Throwable t) {
            fail("KWS_MODEL_LOAD_FAIL", t);
        }
    }

    // ---------------- capture callbacks ----------------

    @Override
    public void onFirstFrame() { onFirstFrame(AudioProbe.generation()); }

    @Override
    public void onFirstFrame(long capture) {
        var session = diagnosticSession();
        post(() -> {
            if (!currentCapture(capture, session)) return;
            L.i("MIC_RECORDING confirmed");
            if (state == State.KWS_MODEL_LOADING && kws.isLoaded() && AudioProbe.isRunning()) {
                if (hasCommunication()) pauseForCommunication();
                else {
                    set(State.KWS_LISTENING);
                    L.i("KWS_READY");
                }
            }
        });
    }

    @Override
    public void onCaptureError(String reason) { onCaptureError(AudioProbe.generation(), reason, false); }

    @Override
    public void onCaptureError(long capture, String reason, boolean retryable) {
        var session = diagnosticSession();
        post(() -> {
            if (!currentCapture(capture, session)) return;
            invalidateContextDialogue();
            if (state != State.KWS_LISTENING && state != State.KWS_MODEL_LOADING && state != State.KWS_REACQUIRING) return;
            if (!retryable) {
                fail("MIC_CAPTURE_FAILED", null);
            } else if (state != State.KWS_REACQUIRING) {
                long now = SystemClock.elapsedRealtime();
                if (now - lastCaptureFailure >= MIC_FAILURE_WINDOW_MS) captureFailures = 0;
                lastCaptureFailure = now;
                if (++captureFailures > MAX_MIC_STARTS) fail("MIC_REPEATED_FAILURE", null);
                else reacquire(session);
            }
        });
    }

    @Override
    public void onKeyword(String hit) { onKeyword(hit, diagnosticSession()); }

    @Override
    public void onKeyword(String hit, VoiceDiagnostics.Session session) { onKeyword(AudioProbe.generation(), hit, session, null); }

    @Override
    public void onKeyword(long capture, String hit, VoiceDiagnostics.Session session, VoiceDiagnostics.Attempt attempt) {
        long queued = session == null ? 0 : System.nanoTime();
        post(() -> {
            if (!currentCapture(capture, session)) return;
            if (session != null) session.timing(VoiceDiagnostics.Timing.CONTROLLER_QUEUE,
                    (System.nanoTime() - queued) / 1_000_000L);
            if (state != State.KWS_LISTENING) {
                VoiceDiagnostics.record(session, VoiceDiagnostics.Event.HIT_IGNORED);
                L.i("KWS_HIT_IGNORED state=" + state);
                return;
            }
            invalidateContextDialogue(); // An independently accepted legacy result retains precedence.
            final CommandRegistry.Rule rule=CommandSnapshot.isCustom(hit)?kws.customRule(hit):null;
            if(CommandSnapshot.isCustom(hit)&&rule==null){
                L.i("CUSTOM_RULE_REJECTED");
                resumeListening(false);
                return;
            }
            final Integer timer=TimerCatalog.isToken(hit)?kws.timerValue(hit):null;
            if(TimerCatalog.isToken(hit)&&(timer==null||!TimerCatalog.validSeconds(timer))){
                L.i("TIMER_TOKEN_REJECTED");resumeListening(false);return;
            }
            final Integer alarm=AlarmCatalog.isToken(hit)?kws.alarmValue(hit):null;
            if(AlarmCatalog.isToken(hit)&&(alarm==null||!AlarmCatalog.valid(alarm))){
                L.i("ALARM_TOKEN_REJECTED");resumeListening(false);return;
            }
            final String keyword=alarm!=null?"@action:alarm":timer!=null?"@action:timer":rule==null?hit:rule.action.canonical;
            final boolean coreAlias = CoreReadOnlyAliases.candidate(keyword) != null;
            if (coreAlias && (WakeWordStore.read(ctx).language != WakeLanguage.RUSSIAN
                    || !CoreAliasAccess.permitted(ctx, keyword))) { resumeListening(false); return; }
            if(RussianWakeGate.DISMISS.equals(keyword)||RussianWakeGate.STANDBY.equals(keyword)){CallOffer.cancel(ctx);TelegramOffer.cancel(ctx);}
            if (standby && !RussianWakeGate.standbyAllows(keyword)) {
                VoiceDiagnostics.record(session, VoiceDiagnostics.Event.HIT_STANDBY);
                L.i("STANDBY_IGNORED");
                resumeListening(false);
                return;
            }
            rawHits++;
            long now = SystemClock.elapsedRealtime();
            if (acceptedHits > 0 && now - lastAcceptedHitMs < Cfg.refractoryMs) {
                suppressedHits++;
                Measure.event("KWS_HIT", Measure.jstr("keyword", keyword)
                        + "," + Measure.jstr("class", "DUPLICATE_SUPPRESSED")
                        + ",\"sinceLastMs\":" + (now - lastAcceptedHitMs)
                        + ",\"raw\":" + rawHits + ",\"accepted\":" + acceptedHits
                        + ",\"suppressed\":" + suppressedHits
                        + "," + Measure.jstr("trial", TrialLog.currentTrialId()));
                VoiceDiagnostics.record(session, VoiceDiagnostics.Event.HIT_REPEAT);
                L.i("KWS_HIT_SUPPRESSED keyword=" + keyword
                        + " sinceLastMs=" + (now - lastAcceptedHitMs)
                        + " raw=" + rawHits + " accepted=" + acceptedHits
                        + " suppressed=" + suppressedHits);
                resumeListening(false);
                return;
            }
            lastAcceptedHitMs = now;
            CallOffer.cancel(ctx);TelegramOffer.cancel(ctx);
            if(TdHandsFree.armed()&&!TdHandsFree.command(keyword))TdHandsFree.cancel(ctx);
            if(TdHandsFree.armed()&&RussianWakeGate.STANDBY.equals(keyword)){TdHandsFree.end(ctx);TdAuthorization.INSTANCE.disconnect(false);}
            acceptedHits++;
            Measure.event("KWS_HIT", Measure.jstr("keyword", keyword)
                    + "," + Measure.jstr("class", TrialLog.active() ? "TP_USER" : "UNATTRIBUTED")
                    + ",\"raw\":" + rawHits + ",\"accepted\":" + acceptedHits
                    + ",\"suppressed\":" + suppressedHits
                    + ",\"inTrial\":" + TrialLog.active()
                    + "," + Measure.jstr("trial", TrialLog.currentTrialId()));
            L.i("KWS_HIT_ACCEPTED keyword=" + keyword
                    + " raw=" + rawHits + " accepted=" + acceptedHits
                    + " suppressed=" + suppressedHits);

            if (Cfg.evalMode) {
                VoiceDiagnostics.record(session, VoiceDiagnostics.Event.HIT_EVAL);
                L.i("KWS_EVAL_HIT keyword=" + keyword + " timestamp=" + now
                        + " (evaluation mode, ChatGPT not launched)");
                resumeListening(true);
                return;
            }
            if (hasCommunication()) {
                VoiceDiagnostics.record(session, VoiceDiagnostics.Event.HIT_CALL);
                L.i("EXTERNAL_COMMUNICATION_DETECTED at wake, not launching");
                pauseForCommunication();
                return;
            }
            VoiceDiagnostics.record(session, VoiceDiagnostics.Event.HIT_ACCEPTED);
            boolean russian = WakeWordStore.read(ctx).language == WakeLanguage.RUSSIAN;
            if (russian) {
                if(TdHandsFree.command(keyword)){
                    if (!BuildConfig.TELEGRAM_ENABLED) { resumeListening(false); return; }
                    markShadowDispatch(session, attempt); runTdHandsFree(keyword, session);return;
                }
                if(timer!=null){markShadowDispatch(session, attempt); runMediaTime(null,timer,session);return;}
                if(alarm!=null){markShadowDispatch(session, attempt); runAlarm(alarm,session);return;}
                if(rule!=null&&rule.action.media()){L.i("MEDIA_SUSPENDED");resumeListening(false);return;}
                if(rule!=null&&rule.action==CommandRegistry.Action.CALL_CONTACT){markShadowDispatch(session, attempt); runCall(rule,session);return;}
                if(rule!=null&&rule.action==CommandRegistry.Action.TELEGRAM_CHAT){
                    if (!BuildConfig.TELEGRAM_ENABLED) { resumeListening(false); return; }
                    markShadowDispatch(session, attempt); runTelegram(rule,session);return;
                }
                if(rule!=null&&rule.action.systemControl()){
                    markShadowDispatch(session, attempt); runSystemControl(rule,session);
                    return;
                }
                if (coreAlias) { markShadowDispatch(session, attempt); runDevice(keyword, null, session); return; }
                if (RussianWakeGate.local(keyword)) {
                    if(rule!=null)L.i("CUSTOM_RULE_ACCEPTED action="+rule.action.name());
                    markShadowDispatch(session, attempt);
                    if (RussianWakeGate.device(keyword)) runDevice(keyword,rule,session);
                    else runLocal(keyword,rule,session);
                    return;
                }
                // In Russian mode only explicit GPT phrases may enter the ChatGPT launch path.
                if (!RussianWakeGate.launchesGpt(keyword)) {
                    L.i("RU_COMMAND_NOT_ALLOWED");
                    resumeListening(false);
                    return;
                }
            }
            if(alarm!=null||timer!=null||rule!=null){resumeListening(false);return;}
            markShadowDispatch(session, attempt);
            set(State.MIC_HANDOFF);
            handoff(() -> launchChatGpt(russian, session), session);
        });
    }

    /** Eval-mode / duplicate path: rebuild the stream and resume after the refractory window. */
    private void resumeListening(boolean withRefractory) {
        AudioProbe.setFeeding(false);
        long delay = withRefractory ? Cfg.refractoryMs : 200;
        long resuming = phase;
        long capture = AudioProbe.generation();
        later(() -> {
            if (!currentPhase(resuming, diagnosticSession()) || !currentCapture(capture, diagnosticSession())) return;
            if (state != State.KWS_LISTENING) return;
            if (hasCommunication()) {
                pauseForCommunication();
                return;
            }
            if (!AudioProbe.isRunning()) {
                L.i("KWS_RESUME_REACQUIRE captureNotRunning");
                reacquire(diagnosticSession());
                return;
            }
            if (!prepareStream()) return;
            AudioProbe.setFeeding(true);
            set(State.KWS_LISTENING);
            L.i("KWS_RESUMED afterMs=" + delay);
        }, delay);
    }

    private volatile Object confirmedActionListeningSession =
            BuildConfig.CORE_CONFIRMED_ACTION ? new Object() : null;

    Object confirmedActionListeningSession() {
        return confirmedActionListeningSession;
    }

    /** Rebuilds the decoding stream so a new keyword or threshold takes effect immediately. */
    public void restartStream() {
        if (BuildConfig.CORE_CONFIRMED_ACTION) confirmedActionListeningSession = new Object();
        invalidateContextDialogue();
        post(() -> {
            // New settings are read at the next stream creation after a call/handoff finishes.
            if (state != State.KWS_LISTENING || !kws.isLoaded()) {
                L.i("STREAM_RESTART_DEFERRED state=" + state);
                return;
            }
            AudioProbe.setFeeding(false);
            set(State.KWS_MODEL_LOADING);
            if (!prepareStream()) return;
            AudioProbe.setFeeding(true);
            set(State.KWS_LISTENING);
            L.i("STREAM_RESTARTED");
        });
    }

    public String counters() {
        return "raw=" + rawHits + " accepted=" + acceptedHits + " suppressed=" + suppressedHits;
    }

    private boolean prepareStream() {
        // Read one settings snapshot at each resume, including edits made during a voice call.
        kws.configure(WakeWordStore.read(ctx));
        KwsEngine.keywordsThreshold = WakeWordStore.threshold(ctx);
        try {
            kws.load(ctx.getAssets());
            if (stopped.get()) return false;
            if (hasCommunication()) {
                pauseForCommunication();
                return false;
            }
            kws.newStream();
            return true;
        } catch (Exception error) {
            throw new IllegalStateException("Cannot prepare wake word recognition", error);
        }
    }

    private boolean contextEligible() {
        return BuildConfig.CORE_CONTEXT_DIALOGUE && readOnlyEligible();
    }

    private boolean readOnlyEligible() {
        if (BuildConfig.TELEGRAM_ENABLED || stopped.get()
                || standby || Cfg.evalMode || Cfg.micOnly || feedback == null
                || !WakeService.isForegroundNow() || !WakeService.isContextUiForeground()
                || WakeWordStore.read(ctx).language != WakeLanguage.RUSSIAN || hasCommunication()
                || DeviceActions.locked(ctx)) return false;
        var power = ctx.getSystemService(android.os.PowerManager.class);
        return power != null && power.isInteractive();
    }

    private boolean contextVoiceAvailable() {
        return WakeFeedback.enabled(ctx) && WakeFeedback.neuralEnabled(ctx) && WakeFeedback.neuralAvailable(ctx);
    }

    ReadOnlyDialogue.Capture contextCapture(long microphone) {
        var dialogue = contextDialogue;
        return dialogue != null && state == State.KWS_LISTENING && contextEligible()
                ? dialogue.capture(microphone, SystemClock.elapsedRealtime()) : null;
    }

    void contextAsrFailed(ReadOnlyDialogue.Capture capture) {
        var dialogue = contextDialogue;
        if (dialogue != null) dialogue.reply(capture, null, SystemClock.elapsedRealtime());
    }

    void invalidateContextDialogue() {
        if (contextDialogue == null && standaloneRequests.isEmpty()) return;
        synchronized (readOnlyLock) {
            invalidateReadOnlyLocked();
        }
    }

    private long invalidateReadOnlyLocked() {
        long lifecycle = ++readOnlyLifecycle;
        var dialogue = contextDialogue;
        if (dialogue != null) dialogue.reset(SystemClock.elapsedRealtime());
        return lifecycle;
    }

    @Override
    public void onContext(long microphone, CoreContextGate.Observation observation) {
        post(() -> {
            if (observation.standalone() != null) {
                handleStandalone(microphone, observation.standalone());
                return;
            }
            var dialogue = contextDialogue;
            if (dialogue == null || state != State.KWS_LISTENING
                    || microphone != AudioProbe.generation() || microphone != observation.capture().microphone()) return;
            if (!contextEligible() || !contextVoiceAvailable() || !AudioProbe.isRunning()
                    || !AudioStateMonitor.hasOwnLiveCapture()) {
                invalidateContextDialogue();
            } else if (handleContext(dialogue, observation)) {
                return;
            }
            if (observation.matched() != null) resumeListening(false);
        });
    }

    private boolean handleContext(ReadOnlyDialogue dialogue, CoreContextGate.Observation observation) {
        ReadOnlyDialogue.Prompt prompt = null;
        ReadOnlyDialogue.Reply reply = null;
        long lifecycle;
        synchronized (readOnlyLock) {
            lifecycle = readOnlyLifecycle;
            long now = SystemClock.elapsedRealtime();
            if (observation.capture().reply()) reply = dialogue.reply(observation.capture(), observation.matched(), now);
            else prompt = dialogue.open(observation.capture(), observation.matched(), now);
        }
        if (!contextPlaybackAllowed(lifecycle)) return false;
        if (prompt != null) {
            askContextQuestion(dialogue, prompt, lifecycle);
            return true;
        }
        if (reply == null) return false;
        L.i("CORE_CONTEXT_REPLY_" + reply.end());
        if (reply.end() != ReadOnlyDialogue.End.RESOLVED || reply.choice() == null) return false;
        speakContextResult(reply.choice(), lifecycle);
        return true;
    }

    private boolean contextPlaybackAllowed(long lifecycle) {
        return lifecycle == readOnlyLifecycle && contextEligible() && contextVoiceAvailable();
    }

    CoreContextGate.StandaloneCapture standaloneCapture(long microphone) {
        long lifecycle = readOnlyLifecycle;
        var approved = standaloneRequests;
        return !approved.isEmpty() && state == State.KWS_LISTENING && readOnlyEligible()
                ? new CoreContextGate.StandaloneCapture(readOnlyLock, microphone, lifecycle, approved) : null;
    }

    private boolean standaloneEnabled(CoreReadOnlyRequest request) {
        return request.enabled(BuildConfig.CORE_BATTERY_VOICE, BuildConfig.CORE_NATURAL_READ_ONLY)
                && standaloneRequests.contains(request);
    }

    private boolean standaloneUnreserved(CoreReadOnlyRequest request) {
        try {
            return !CommandStore.reserves(ctx, request.phrase);
        } catch (RuntimeException unreadable) {
            return false;
        }
    }

    private void handleStandalone(long microphone, CoreContextGate.Standalone result) {
        var capture = result.capture();
        var request = result.request();
        if (capture.owner() != readOnlyLock || capture.microphone() != microphone
                || microphone != AudioProbe.generation() || state != State.KWS_LISTENING) return;
        if (!standaloneEnabled(request) || !capture.approved().contains(request)) {
            resumeListening(false);
            return;
        }
        boolean eligible = readOnlyEligible() && contextVoiceAvailable() && AudioProbe.isRunning()
                && AudioStateMonitor.hasOwnLiveCapture() && standaloneUnreserved(request);
        long playbackLifecycle;
        synchronized (readOnlyLock) {
            // A standalone command consumes the segment and closes any pending time/date choice.
            playbackLifecycle = capture.lifecycle() == readOnlyLifecycle ? invalidateReadOnlyLocked() : -1;
        }
        if (!eligible || playbackLifecycle < 0) {
            resumeListening(false);
            return;
        }
        var session = diagnosticSession();
        set(State.MIC_HANDOFF);
        handoff(() -> {
            java.util.function.BooleanSupplier abort = () -> playbackLifecycle != readOnlyLifecycle
                    || state != State.MIC_HANDOFF || !standaloneEnabled(request) || !readOnlyEligible()
                    || !contextVoiceAvailable()
                    || AudioProbe.hasWorker() || AudioProbe.releaseFailed();
            if (!abort.getAsBoolean() && AudioStateMonitor.ownCaptureCleared() && standaloneUnreserved(request)
                    && !abort.getAsBoolean()) {
                switch (request.intent) {
                    case SHOW_TIME -> reportDeviceTime(abort, session, false);
                    case SHOW_DATE -> reportDeviceDate(abort, session, false);
                    case BATTERY_STATUS -> {
                        var percent = CoreBatteryReader.read(ctx);
                        if (!abort.getAsBoolean() && standaloneUnreserved(request)) {
                            feedback.speakNeural(CoreAddressMemory.batterySpeech(ctx, percent.orElse(-1)), abort, session);
                        }
                    }
                }
            }
            reacquire(session);
        }, session);
    }

    private void askContextQuestion(ReadOnlyDialogue dialogue, ReadOnlyDialogue.Prompt prompt, long lifecycle) {
        var session = diagnosticSession();
        scheduleContextExpiry(dialogue, prompt, prompt.replyDeadline());
        scheduleContextExpiry(dialogue, prompt, prompt.hardDeadline());
        set(State.MIC_HANDOFF);
        handoff(() -> {
            java.util.function.BooleanSupplier abort = () -> !contextPlaybackAllowed(lifecycle)
                    || !dialogue.needsPlayback(prompt, SystemClock.elapsedRealtime());
            boolean played = !abort.getAsBoolean() && feedback.speakContextQuestion(abort, session);
            if (!played || !contextPlaybackAllowed(lifecycle)
                    || !dialogue.requestCapture(prompt, SystemClock.elapsedRealtime())) {
                invalidateContextDialogue();
            } else {
                L.i("CORE_CONTEXT_QUESTION_COMPLETED");
            }
            reacquire(session);
        }, session);
    }

    private void scheduleContextExpiry(ReadOnlyDialogue dialogue, ReadOnlyDialogue.Prompt prompt, long deadline) {
        later(() -> {
            long now = SystemClock.elapsedRealtime();
            if (now < deadline) scheduleContextExpiry(dialogue, prompt, deadline);
            else dialogue.expire(prompt, now);
        }, Math.max(0, deadline - SystemClock.elapsedRealtime()));
    }

    private void speakContextResult(ReadOnlyDialogue.Choice choice, long lifecycle) {
        var session = diagnosticSession();
        set(State.MIC_HANDOFF);
        handoff(() -> {
            java.util.function.BooleanSupplier abort = () -> !contextPlaybackAllowed(lifecycle);
            if (!abort.getAsBoolean()) {
                switch (choice) {
                    case SHOW_TIME -> reportDeviceTime(abort, session, false);
                    case SHOW_DATE -> reportDeviceDate(abort, session, false);
                }
            }
            reacquire(session);
        }, session);
    }

    public long sessionElapsedMs() {
        long start = sessionStartedMs;
        return start < 0 ? 0 : Math.max(0, SystemClock.elapsedRealtime() - start);
    }

    /** Process-wide CPU time, not device battery drain or estimated energy. */
    public long sessionCpuMs() {
        return sessionStartedMs < 0 ? 0 : Math.max(0, android.os.Process.getElapsedCpuTime() - sessionCpuStartMs);
    }

    public long confirmedVoiceSessions() { return confirmedVoiceSessions; }

    public long rawHits() {
        return rawHits;
    }

    public long acceptedHits() {
        return acceptedHits;
    }

    public long suppressedHits() {
        return suppressedHits;
    }

    public void resetCounters() {
        post(() -> {
            rawHits = 0;
            acceptedHits = 0;
            suppressedHits = 0;
            lastAcceptedHitMs = 0;
            L.i("KWS_COUNTERS_RESET");
        });
    }

    public long localCommands() { return localCommands; }
    public String lastLocalReport() { return lastLocalReport; }

    private void runAlarm(int minuteOfDay,VoiceDiagnostics.Session session){
        localCommands++;
        set(State.MIC_HANDOFF);
        handoff(()->{
            if(state!=State.MIC_HANDOFF||stopped.get())return;
            if(hasCommunication()){pauseForCommunication();return;}
            MediaTimeControl.Result result=MediaTimeControl.alarm(ctx,minuteOfDay);
            int report=R.string.device_failed;
            switch(result){
                case LOCKED:report=R.string.media_time_locked;break;
                case PERMISSION:report=R.string.system_direct_permission;break;
                case UNAVAILABLE:report=R.string.alarm_unavailable;break;
                case DUPLICATE:report=R.string.alarm_duplicate;break;
                default:break;
            }
            lastLocalReport=result==MediaTimeControl.Result.REQUESTED
                ?ctx.getString(R.string.alarm_requested,minuteOfDay/60,minuteOfDay%60):ctx.getString(report);
            if(feedback!=null&&!stopped.get())feedback.speakNeural(lastLocalReport,()->stopped.get()||hasCommunication(),session);
            L.i("ALARM_RESULT "+result.name());
            if(!stopped.get())reacquire(session);
        }, session);
    }

    private void runMediaTime(CommandRegistry.Rule rule,Integer seconds,VoiceDiagnostics.Session session){
        localCommands++;
        set(State.MIC_HANDOFF);
        handoff(()->{
            if(state!=State.MIC_HANDOFF||stopped.get())return;
            if(hasCommunication()){pauseForCommunication();return;}
            boolean timer=seconds!=null;
            MediaTimeControl.Result result=timer?MediaTimeControl.timer(ctx,seconds):MediaTimeControl.media(ctx,rule.action);
            boolean requested=result==MediaTimeControl.Result.REQUESTED;
            int report=R.string.device_failed;
            switch(result){
                case REQUESTED:report=timer?R.string.timer_requested:R.string.media_requested;break;
                case LOCKED:report=R.string.media_time_locked;break;
                case PERMISSION:report=R.string.system_direct_permission;break;
                case UNAVAILABLE:report=timer?R.string.timer_unavailable:R.string.media_unavailable;break;
                case DUPLICATE:report=R.string.timer_duplicate;break;
                default:break;
            }
            lastLocalReport=timer&&requested?ctx.getString(R.string.timer_requested,seconds):ctx.getString(report);
            // Successful media commands must not take audio focus or publish a notification.
            if(feedback!=null&&!stopped.get()&&(timer||!requested)){
                feedback.speakNeural(lastLocalReport,()->stopped.get()||hasCommunication(),session);
            }
            L.i("MEDIA_TIME_RESULT type="+(timer?"TIMER":"MEDIA")+" result="+result.name());
            if(!stopped.get())reacquire(session);
        }, session);
    }

    private void runCall(CommandRegistry.Rule rule,VoiceDiagnostics.Session session){
        localCommands++;
        set(State.MIC_HANDOFF);
        handoff(()->{
            if(state!=State.MIC_HANDOFF||stopped.get())return;
            if(hasCommunication()){pauseForCommunication();return;}
            boolean ok=CallOffer.offer(ctx,rule.target);
            if(stopped.get())CallOffer.cancel(ctx);
            lastLocalReport=ctx.getString(ok?R.string.call_offer:R.string.call_unavailable);
            if(feedback!=null&&!stopped.get())feedback.speakNeural(lastLocalReport,()->stopped.get()||hasCommunication(),session);
            L.i("CALL_RESULT offered="+ok);
            if(!stopped.get())reacquire(session);
        }, session);
    }

    private void tdSpeak(int res, VoiceDiagnostics.Session session){
        if(feedback!=null&&!stopped.get()){
            boolean ok=feedback.speakNeural(ctx.getString(res),()->stopped.get()||hasCommunication()||!TdHandsFree.unlocked(ctx),session);
            TdHandsFree.voiceStatus(ok?"TTS_HANDLED":"TTS_UNAVAILABLE");
        }
    }
    private void runTdHandsFree(String keyword, VoiceDiagnostics.Session session){
        if (session != null && !TdHandsFree.CHECK.equals(keyword)) session.privateDialog();
        VoiceDiagnostics.Session inboxMetrics = TdHandsFree.CHECK.equals(keyword) ? session : null;
        VoiceDiagnostics.record(inboxMetrics, VoiceDiagnostics.Event.INBOX_DISPATCH);
        TdHandsFree.asrStatus("DISPATCHED");
        localCommands++;set(State.MIC_HANDOFF);
        handoff(()->{
            if(state!=State.MIC_HANDOFF||stopped.get())return;
            if(hasCommunication()){
                VoiceDiagnostics.record(inboxMetrics, VoiceDiagnostics.Event.INBOX_CONTROLLER);
                pauseForCommunication();return;
            }
            if(!TdHandsFree.allowed(ctx,inboxMetrics)){
                TdHandsFree.cancel(ctx);tdSpeak(R.string.hf_inactive,session);reacquire(session);return;
            }
            switch(keyword){
                case TdHandsFree.CHECK:
                    if(TdHandsFree.inboxMode()){
                        TdInbox.Snapshot report=TdAuthorization.INSTANCE.inbox();TdInboxReviewActivity.offer(ctx);
                        if(!report.active||!report.connected){
                            VoiceDiagnostics.record(inboxMetrics, VoiceDiagnostics.Event.INBOX_SYNC);
                            tdSpeak(R.string.inbox_sync,session);
                        }
                        else {
                            VoiceDiagnostics.record(inboxMetrics, report.complete ? VoiceDiagnostics.Event.INBOX_READY
                                                                                : VoiceDiagnostics.Event.INBOX_PARTIAL);
                            boolean spoken=TdInboxSpeech.speak(ctx, report, () -> {
                                if (stopped.get() || hasCommunication() || !TdHandsFree.inboxMode() || !TdHandsFree.allowed(ctx))
                                    return VoiceDiagnostics.Event.SOUND_INTERRUPTED;
                                return TdInbox.sameReport(report, TdAuthorization.INSTANCE.inbox())
                                        ? null : VoiceDiagnostics.Event.SOUND_REPORT_CHANGED;
                            }, session);
                            if(!spoken&&TdHandsFree.allowed(ctx)&&TdHandsFree.inboxMode()){
                                L.i("INBOX_REPORT_NOT_COMPLETED");tdSpeak(R.string.inbox_open,session);
                            }
                        }
                    }else{
                        VoiceDiagnostics.record(inboxMetrics, VoiceDiagnostics.Event.INBOX_DISABLED);
                        tdSpeak(TdAuthorization.INSTANCE.messages().id!=0?R.string.hf_has_message:R.string.hf_no_message,session);
                    }break;
                case TdHandsFree.REPLY:
                    if(TdHandsFree.inboxMode()){tdSpeak(R.string.inbox_reply_manual,session);break;}
                    tdSpeak(R.string.hf_dictate,session);if(!stopped.get()&&TdHandsFree.allowed(ctx))TdHandsFree.asrStatus(TdHandsFree.begin(ctx)?"DICTATION_ARMED":"DICTATION_UNAVAILABLE");break;
                case TdHandsFree.REVIEW:
                    String text=TdHandsFree.ownDraft(ctx);
                    if(text==null)tdSpeak(R.string.hf_no_draft,session);
                    else if(feedback!=null)feedback.speakNeural(SpeechNormalization.russianPlayback(text),
                            ()->stopped.get()||hasCommunication()||!TdHandsFree.allowed(ctx)||TdHandsFree.ownDraft(ctx)==null,session);
                    break;
                case TdHandsFree.CONFIRM:
                    tdSpeak(TdHandsFree.offer(ctx)?R.string.hf_review_notice:R.string.hf_no_draft,session);break;
                case TdHandsFree.CANCEL:
                    TdHandsFree.cancel(ctx);tdSpeak(R.string.hf_cancelled,session);break;
                case TdHandsFree.DISCONNECT:
                    TdHandsFree.end(ctx);TdAuthorization.INSTANCE.disconnect(false);tdSpeak(R.string.hf_disconnected,session);break;
                default:break;
            }
            if(!stopped.get())reacquire(session);
        }, session);
    }
    static final long TD_ALERT_TTL_MS = 20_000;
    private static final long TD_ALERT_MIN_INTERVAL_MS = 5_000;
    private static final long TD_ALERT_POLL_MS = 250;
    private static final int TD_ALERT_CAPACITY = 4;
    enum Arrival { PLAY, REVOKED, EXPIRED, STANDBY, CALL, AUDIO_BUSY, DRAFT_BUSY, RATE_LIMIT }
    private record IncomingAlert(Object scope, long expires,
                                 java.util.function.BooleanSupplier relevant, VoiceDiagnostics.Session diagnostics) {}
    private static final class PendingAlert {
        final IncomingAlert first;
        final java.util.List<java.util.function.BooleanSupplier> checks = new java.util.ArrayList<>();
        PendingAlert(IncomingAlert first) {
            this.first = first;
            checks.add(first.relevant());
        }
        boolean relevant() { return checks.stream().anyMatch(java.util.function.BooleanSupplier::getAsBoolean); }
    }
    // TDLib can arrive while the controller is rendering audio. Bound ingress before posting.
    private final java.util.ArrayDeque<IncomingAlert> incomingAlerts = new java.util.ArrayDeque<>();
    private long lastPlayedTdAlert = -1;
    private Object lastPlayedAlertScope;
    private PendingAlert pendingTdAlert;
    private PendingAlert playingTdAlert;

    static Arrival arrivalDecision(boolean allowed, boolean expired, boolean standby, boolean call, State state,
                                   boolean draftBusy, boolean rateLimited) {
        if (expired) return Arrival.EXPIRED;
        if (standby) return Arrival.STANDBY;
        if (call || state == State.EXTERNAL_COMMUNICATION || state == State.VOICE_ACTIVE
                || state == State.CHATGPT_LAUNCHING) return Arrival.CALL;
        if (!allowed || state == State.ERROR || state == State.STOPPED) return Arrival.REVOKED;
        if (draftBusy) return Arrival.DRAFT_BUSY;
        if (state != State.KWS_LISTENING) return Arrival.AUDIO_BUSY;
        return rateLimited ? Arrival.RATE_LIMIT : Arrival.PLAY;
    }

    void tdArrival(Object scope, boolean foreground, java.util.function.BooleanSupplier relevant) {
        var session = diagnosticSession();
        var incoming = new IncomingAlert(scope, SystemClock.elapsedRealtime() + TD_ALERT_TTL_MS,
                relevant, session);
        noteArrival(session, foreground ? VoiceDiagnostics.Alert.FOREGROUND : VoiceDiagnostics.Alert.BACKGROUND);
        boolean schedule;
        synchronized (incomingAlerts) {
            if (stopped.get()) return;
            if (incomingAlerts.size() >= TD_ALERT_CAPACITY) {
                noteArrival(session, VoiceDiagnostics.Alert.CAPACITY);
                return;
            }
            schedule = incomingAlerts.isEmpty();
            incomingAlerts.addLast(incoming);
        }
        if (schedule) post(this::drainTdArrivals);
    }

    private void drainTdArrivals() {
        java.util.List<IncomingAlert> batch;
        synchronized (incomingAlerts) {
            batch = new java.util.ArrayList<>(incomingAlerts);
            incomingAlerts.clear();
        }
        for (var incoming : batch) enqueueTdArrival(incoming);
    }

    private void enqueueTdArrival(IncomingAlert incoming) {
        var session = incoming.diagnostics();
        if (incoming.scope() == null || incoming.scope() != TdHandsFree.alertScope() || !TdHandsFree.unlocked(ctx)) {
            noteArrival(session, VoiceDiagnostics.Alert.REVOKED);
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now >= incoming.expires()) {
            noteArrival(session, VoiceDiagnostics.Alert.EXPIRED);
            return;
        }
        if (pendingTdAlert != null && pendingTdAlert.first.scope() == incoming.scope()
                && now < pendingTdAlert.first.expires()) {
            if (pendingTdAlert.checks.size() >= TD_ALERT_CAPACITY) {
                noteArrival(session, VoiceDiagnostics.Alert.CAPACITY);
            } else {
                pendingTdAlert.checks.add(incoming.relevant());
                noteArrival(session, VoiceDiagnostics.Alert.COALESCED);
            }
            return;
        }
        if (pendingTdAlert != null) {
            noteArrival(pendingTdAlert.first.diagnostics(), pendingTdAlert.first.scope() == incoming.scope()
                    ? VoiceDiagnostics.Alert.EXPIRED : VoiceDiagnostics.Alert.REVOKED);
        }
        var alert = new PendingAlert(incoming);
        pendingTdAlert = alert;
        processTdArrival(alert, null);
    }

    private void processTdArrival(PendingAlert alert, Arrival preceding) {
        if (pendingTdAlert != alert) return;
        long now = SystemClock.elapsedRealtime();
        var first = alert.first;
        var session = first.diagnostics();
        boolean allowed = first.scope() == TdHandsFree.alertScope() && TdHandsFree.allowed(ctx);
        var decision = arrivalDecision(allowed, now >= first.expires(), standby, hasCommunication(), state,
                TdHandsFree.busy(), lastPlayedAlertScope == first.scope()
                        && now - lastPlayedTdAlert < TD_ALERT_MIN_INTERVAL_MS);
        if (decision == Arrival.PLAY && (AudioProbe.pausedForHit() || kws.recognitionBusy())) {
            decision = Arrival.AUDIO_BUSY;
        }
        switch (decision) {
            case AUDIO_BUSY, DRAFT_BUSY, RATE_LIMIT -> {
                if (decision != preceding) noteArrival(session, switch (decision) {
                    case AUDIO_BUSY -> VoiceDiagnostics.Alert.DEFERRED_AUDIO;
                    case DRAFT_BUSY -> VoiceDiagnostics.Alert.DEFERRED_DRAFT;
                    default -> VoiceDiagnostics.Alert.DEFERRED_RATE;
                });
                var deferred = decision;
                later(() -> processTdArrival(alert, deferred), Math.min(TD_ALERT_POLL_MS, first.expires() - now));
            }
            case PLAY -> {
                pendingTdAlert = null;
                if (!alert.relevant()) {
                    noteArrival(session, VoiceDiagnostics.Alert.NO_LONGER_UNREAD);
                    return;
                }
                playingTdAlert = alert;
                set(State.MIC_HANDOFF);
                handoff(() -> playTdArrival(alert), session);
            }
            default -> {
                pendingTdAlert = null;
                noteArrival(session, switch (decision) {
                    case EXPIRED -> VoiceDiagnostics.Alert.EXPIRED;
                    case STANDBY -> VoiceDiagnostics.Alert.SKIPPED_STANDBY;
                    case CALL -> VoiceDiagnostics.Alert.SKIPPED_CALL;
                    default -> VoiceDiagnostics.Alert.REVOKED;
                });
            }
        }
    }

    private void playTdArrival(PendingAlert alert) {
        var first = alert.first;
        var session = first.diagnostics();
        try {
            if (playingTdAlert != alert || alertRevoked(alert)) {
                if (playingTdAlert == alert) completeTdArrival(alert, VoiceDiagnostics.Alert.REVOKED);
            } else if (SystemClock.elapsedRealtime() >= first.expires()) {
                completeTdArrival(alert, VoiceDiagnostics.Alert.EXPIRED);
            } else if (!alert.relevant()) {
                completeTdArrival(alert, VoiceDiagnostics.Alert.NO_LONGER_UNREAD);
            } else {
                if (TdHandsFree.inboxMode()) TdInboxReviewActivity.offer(ctx);
                noteArrival(session, VoiceDiagnostics.Alert.ATTEMPTED);
                var outcome = feedback == null ? VoiceDiagnostics.Event.SOUND_UNAVAILABLE
                        : feedback.playArrival(() -> alertRevoked(alert) || !alert.relevant()
                                || SystemClock.elapsedRealtime() >= first.expires(), session);
                if (outcome == VoiceDiagnostics.Event.SOUND_DONE) {
                    lastPlayedTdAlert = SystemClock.elapsedRealtime();
                    lastPlayedAlertScope = first.scope();
                }
                var terminal = switch (outcome) {
                    case SOUND_DONE -> VoiceDiagnostics.Alert.PLAYED;
                    case SOUND_DISABLED, SOUND_SILENT -> VoiceDiagnostics.Alert.SOUND_SUPPRESSED;
                    case SOUND_INTERRUPTED, SOUND_REPORT_CHANGED ->
                            SystemClock.elapsedRealtime() >= first.expires() ? VoiceDiagnostics.Alert.EXPIRED
                                    : alertRevoked(alert) ? VoiceDiagnostics.Alert.REVOKED
                                    : !alert.relevant() ? VoiceDiagnostics.Alert.NO_LONGER_UNREAD
                                    : VoiceDiagnostics.Alert.SOUND_FAILED;
                    case SOUND_FOCUS_DENIED, SOUND_FOCUS_LOST -> VoiceDiagnostics.Alert.FOCUS_REJECTED;
                    case SOUND_UNAVAILABLE -> VoiceDiagnostics.Alert.TTS_UNAVAILABLE;
                    default -> VoiceDiagnostics.Alert.SOUND_FAILED;
                };
                completeTdArrival(alert, terminal);
                if (!alertRevoked(alert)) TdHandsFree.voiceStatus("ALERT_" + terminal.name());
            }
        } finally {
            if (!stopped.get()) reacquire(session);
        }
    }

    private boolean alertRevoked(PendingAlert alert) {
        return stopped.get() || standby || hasCommunication() || alert.first.scope() != TdHandsFree.alertScope()
                || !TdHandsFree.unlocked(ctx) || !TdHandsFree.allowed(ctx) || TdHandsFree.busy();
    }

    private void completeTdArrival(PendingAlert alert, VoiceDiagnostics.Alert outcome) {
        if (playingTdAlert != alert) return;
        playingTdAlert = null;
        noteArrival(alert.first.diagnostics(), outcome);
    }

    void revokeTdAlerts() { post(this::cancelTdAlerts); }

    private void cancelTdAlerts() {
        if (pendingTdAlert != null) noteArrival(pendingTdAlert.first.diagnostics(), VoiceDiagnostics.Alert.REVOKED);
        pendingTdAlert = null;
        if (playingTdAlert != null) completeTdArrival(playingTdAlert, VoiceDiagnostics.Alert.REVOKED);
        synchronized (incomingAlerts) {
            for (var alert : incomingAlerts) noteArrival(alert.diagnostics(), VoiceDiagnostics.Alert.REVOKED);
            incomingAlerts.clear();
        }
    }

    private static void noteArrival(VoiceDiagnostics.Session session, VoiceDiagnostics.Alert event) {
        if (session != null) session.alert(event);
    }

    void tdDraftReady(long capture, TdHandsFree.DraftCompletion completion, VoiceDiagnostics.Session session){
        post(()->{
            if (!currentCapture(capture, session)) return;
            if (state != State.KWS_LISTENING || !TdHandsFree.validEpoch(ctx, completion.epoch())) {
                stale(session);
                return;
            }
            set(State.MIC_HANDOFF);handoff(()->{
                if(state!=State.MIC_HANDOFF||stopped.get())return;
                if(TdHandsFree.validEpoch(ctx, completion.epoch())) {
                    tdSpeak(completion.saved() ? R.string.hf_draft_ready : R.string.hf_no_draft, session);
                }
                if(!stopped.get())reacquire(session);
            }, session);
        });
    }

    private void runTelegram(CommandRegistry.Rule rule,VoiceDiagnostics.Session session){
        localCommands++;
        set(State.MIC_HANDOFF);
        handoff(()->{
            if(state!=State.MIC_HANDOFF||stopped.get())return;
            if(hasCommunication()){pauseForCommunication();return;}
            boolean ok=TelegramOffer.offer(ctx,rule.target);
            if(stopped.get())TelegramOffer.cancel(ctx);
            lastLocalReport=ctx.getString(ok?R.string.telegram_offer:R.string.telegram_unavailable);
            if(feedback!=null&&!stopped.get())feedback.speakNeural(lastLocalReport,()->stopped.get()||hasCommunication(),session);
            L.i("TELEGRAM_RESULT offered="+ok);
            if(!stopped.get())reacquire(session);
        }, session);
    }

    private void runSystemControl(CommandRegistry.Rule rule,VoiceDiagnostics.Session session){
        localCommands++;
        L.i("CUSTOM_RULE_ACCEPTED action="+rule.action.name());
        set(State.MIC_HANDOFF);
        handoff(()->{
            if(state!=State.MIC_HANDOFF||stopped.get())return;
            if(hasCommunication()){pauseForCommunication();return;}
            boolean ok=false;
            int report=R.string.device_failed;
            final boolean direct=rule.action==CommandRegistry.Action.OPEN_APP&&DirectAppLaunch.enabled(ctx);
            if(rule.action==CommandRegistry.Action.OPEN_APP){
                if(direct){
                    DirectAppLaunch.Result result=DirectAppLaunch.request(ctx,rule.target);
                    ok=result==DirectAppLaunch.Result.REQUESTED;
                    switch(result){
                        case REQUESTED:report=R.string.system_direct_requested;break;
                        case LOCKED:report=R.string.system_direct_locked;break;
                        case PERMISSION:report=R.string.system_direct_permission;break;
                        case UNAVAILABLE:report=R.string.system_app_unavailable;break;
                        default:report=R.string.device_failed;break;
                    }
                }else{
                    ok=AppOffer.offer(ctx,rule.target);
                    report=ok?R.string.system_app_offer:R.string.system_app_unavailable;
                    if(stopped.get())AppOffer.cancel(ctx);
                }
            }else{
                SystemControl.Result result=SystemControl.brightness(ctx,rule.action);
                ok=result==SystemControl.Result.OK;
                switch(result){
                    case OK:report=R.string.system_brightness_ok;break;
                    case LOCKED:report=R.string.system_brightness_locked;break;
                    case PERMISSION:report=R.string.system_brightness_permission;break;
                    case AUTO:report=R.string.system_brightness_auto;break;
                    default:break;
                }
            }
            lastLocalReport=ctx.getString(report);
            if(feedback!=null&&!stopped.get()){
                if(!direct&&(rule.action!=CommandRegistry.Action.OPEN_APP||!ok))feedback.reportLocal(lastLocalReport);
                boolean spoken=feedback.speakNeural(CommandSnapshot.answer(rule,ok,lastLocalReport),()->stopped.get()||hasCommunication(),session);
                if(!spoken&&ok)feedback.play(LocalVoicePack.DISMISS,()->stopped.get()||hasCommunication(),session);
            }
            L.i("SYSTEM_CONTROL_RESULT action="+rule.action.name()+" ok="+ok);
            if(!stopped.get())reacquire(session);
        }, session);
    }

    private void runDevice(String keyword,CommandRegistry.Rule rule,VoiceDiagnostics.Session session) {
        localCommands++;
        L.i("LOCAL_DEVICE_ACCEPTED command="+keyword);
        set(State.MIC_HANDOFF);
        handoff(() -> {
            if(state!=State.MIC_HANDOFF || stopped.get())return;
            if(hasCommunication()){pauseForCommunication();return;}
            boolean ok=false;
            boolean offer=false;
            var alias = CoreReadOnlyAliases.candidate(keyword);
            if (alias != null && !CoreAliasAccess.permitted(ctx, keyword)) { reacquire(session); return; }
            java.util.function.BooleanSupplier abortSpeech = () -> stopped.get() || hasCommunication()
                    || (alias != null && DeviceActions.locked(ctx));
            if(RussianWakeGate.time(keyword) || alias == CoreReadOnlyAliases.Intent.SHOW_TIME) {
                reportDeviceTime(abortSpeech, session, true);
                ok=true;
            } else if (RussianWakeGate.DATE.equals(keyword) || alias == CoreReadOnlyAliases.Intent.SHOW_DATE) {
                reportDeviceDate(abortSpeech, session, true);
                ok = true;
            } else {
                int report=R.string.device_failed;
                switch(keyword) {
                    case RussianWakeGate.TORCH_ON:
                        if(DeviceActions.locked(ctx))report=R.string.device_torch_locked;
                        else if((ok=DeviceActions.torch(ctx,true)))report=R.string.device_torch_on;
                        break;
                    case RussianWakeGate.TORCH_OFF:
                        if((ok=DeviceActions.torch(ctx,false)))report=R.string.device_torch_off;
                        break;
                    case RussianWakeGate.LOUDER:
                    case RussianWakeGate.QUIETER:
                        if((ok=DeviceActions.volume(ctx,RussianWakeGate.LOUDER.equals(keyword))))report=R.string.device_volume;
                        break;
                    case RussianWakeGate.CAMERA:
                    case RussianWakeGate.SETTINGS:
                        offer=true;
                        boolean camera=RussianWakeGate.CAMERA.equals(keyword);
                        if((ok=feedback!=null && feedback.offerActivity(camera)))report=camera?R.string.device_camera_offer:R.string.device_settings_offer;
                        break;
                    case RussianWakeGate.STANDBY:
                        standby=true;ok=true;report=R.string.device_standby;
                        if(feedback!=null){feedback.cancelNotification();feedback.cancelLocalReport();}
                        break;
                    case RussianWakeGate.ACTIVATE:
                        standby=false;ok=true;report=R.string.device_active;
                        break;
                    default:break;
                }
                lastLocalReport=ctx.getString(report);
                if(feedback!=null) {
                    if(!offer || !ok)feedback.reportLocal(lastLocalReport);
                    boolean spoken=feedback.speakNeural(CommandSnapshot.answer(rule,ok,lastLocalReport),()->stopped.get()||hasCommunication(),session);
                    if(!spoken && ok)feedback.play(LocalVoicePack.DISMISS,()->stopped.get()||hasCommunication(),session);
                }
            }
            L.i("LOCAL_DEVICE_RESULT ok="+ok+" command="+keyword);
            if(!stopped.get())reacquire(session);
        }, session);
    }

    private void reportDeviceTime(java.util.function.BooleanSupplier abort, VoiceDiagnostics.Session session,
                                  boolean notify) {
        var now = java.time.LocalTime.now();
        if (!notify && abort.getAsBoolean()) return;
        lastLocalReport = ctx.getString(R.string.device_time, now.getHour(), now.getMinute());
        if (feedback != null) {
            if (notify) feedback.reportLocal(lastLocalReport);
            feedback.playTime(now.getHour(), now.getMinute(), abort, session);
        }
    }

    private void reportDeviceDate(java.util.function.BooleanSupplier abort, VoiceDiagnostics.Session session,
                                  boolean notify) {
        var today = java.time.LocalDate.now();
        var format = java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.LONG)
                .withLocale(ctx.getResources().getConfiguration().getLocales().get(0));
        if (!notify && abort.getAsBoolean()) return;
        lastLocalReport = ctx.getString(R.string.device_date, today.format(format));
        if (feedback != null) {
            if (notify) feedback.reportLocal(lastLocalReport);
            feedback.speakNeural(RussianSpeechText.date(today), abort, session);
        }
    }
    private void runLocal(String keyword,CommandRegistry.Rule rule,VoiceDiagnostics.Session session) {
        // Check the real listening state before releasing capture for audio playback.
        boolean modelReady = kws.isLoaded();
        boolean micReady = AudioProbe.isRunning() && AudioStateMonitor.hasOwnLiveCapture();
        String clip;
        if (RussianWakeGate.TARGET.equals(keyword)) {
            clip = LocalVoicePack.GREETING;
            lastLocalReport = ctx.getString(R.string.greeting_local_report);
        } else if (RussianWakeGate.DIAGNOSTIC.equals(keyword)) {
            clip = LocalVoicePack.DIAGNOSTIC;
            lastLocalReport = ctx.getString(R.string.local_report_diagnostic,
                    ctx.getString(modelReady ? R.string.local_ok : R.string.local_not_ready),
                    ctx.getString(micReady ? R.string.local_ok : R.string.local_not_ready),
                    acceptedHits, sessionElapsedMs()/1000L);
        } else if (RussianWakeGate.DISMISS.equals(keyword)) {
            clip = LocalVoicePack.DISMISS;
            lastLocalReport = ctx.getString(R.string.local_report_dismiss);
            if (feedback != null) { feedback.cancelNotification(); feedback.cancelLocalReport(); }
        } else {
            clip = LocalVoicePack.READY;
            lastLocalReport = ctx.getString(R.string.local_report_ready);
        }
        localCommands++;
        L.i("LOCAL_COMMAND_ACCEPTED command="+keyword);
        set(State.MIC_HANDOFF);
        handoff(() -> {
            if (state != State.MIC_HANDOFF || stopped.get()) return;
            if (hasCommunication()) { pauseForCommunication(); return; }
            if (feedback != null) {
                if (RussianWakeGate.DIAGNOSTIC.equals(keyword)) feedback.reportLocal(lastLocalReport);
                if (RussianWakeGate.TARGET.equals(keyword)) {
                    feedback.play(clip, () -> stopped.get() || hasCommunication(), session);
                } else {
                    String answer=RussianWakeGate.READY.equals(keyword)
                        ? RussianSpeechText.ready(java.util.concurrent.ThreadLocalRandom.current().nextInt(3))
                        : RussianWakeGate.DISMISS.equals(keyword)
                        ? RussianSpeechText.dismiss(java.util.concurrent.ThreadLocalRandom.current().nextInt(3))
                        : lastLocalReport;
                    answer=CommandSnapshot.answer(rule,RussianWakeGate.READY.equals(keyword),answer);
                    if(!feedback.speakNeural(answer,()->stopped.get()||hasCommunication(),session))
                        feedback.play(clip, () -> stopped.get() || hasCommunication(), session);
                }
            }
            if (stopped.get()) return;
            L.i("LOCAL_COMMAND_DONE command="+keyword);
            reacquire(session);
        }, session);
    }

    private void handoff(Runnable next, VoiceDiagnostics.Session session) {
        long t0 = SystemClock.elapsedRealtime();
        L.i("MIC_RELEASE_BEGIN");
        AudioProbe.setFeeding(false);
        AudioProbe.stop();                       // stop + join + release
        if (AudioProbe.hasWorker()) {
            fail("MIC_RELEASE_TIMEOUT", null);
            return;
        }
        if (AudioProbe.releaseFailed()) {
            fail("MIC_RELEASE_FAILED", null);
            return;
        }
        kws.releaseStream();

        long deadline = SystemClock.elapsedRealtime() + HANDOFF_CAPTURE_GONE_TIMEOUT_MS;
        while (!stopped.get() && AudioStateMonitor.hasOwnCaptureConfig()
                && SystemClock.elapsedRealtime() < deadline) {
            try {
                Thread.sleep(25);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        boolean pending = AudioStateMonitor.hasOwnCaptureConfig();
        VoiceDiagnostics.record(session, pending ? VoiceDiagnostics.Event.MIC_RELEASE_PENDING
                                                 : VoiceDiagnostics.Event.MIC_RELEASED, SystemClock.elapsedRealtime() - t0);
        L.i("MIC_RELEASE_DONE elapsedMs=" + (SystemClock.elapsedRealtime() - t0)
                + " ownConfigStillPresent=" + pending);

        long handoff = phase;
        later(() -> {
            if (currentPhase(handoff, session)) next.run();
        }, HANDOFF_DRAIN_MS);
    }

    private void launchChatGpt(boolean explicitRussianCommand, VoiceDiagnostics.Session session) {
        if (state != State.MIC_HANDOFF) return;
        if (hasCommunication()) {
            pauseForCommunication();
            return;
        }
        if (feedback != null) {
            try {
                feedback.cancelNotification();
                if (explicitRussianCommand) feedback.play(LocalVoicePack.DISMISS, () -> stopped.get() || hasCommunication(), session);
                else feedback.play(() -> stopped.get() || hasCommunication());
            } catch (Exception e) { L.e("WAKE_FEEDBACK_FAIL", e); }
            if (stopped.get()) return;
            if (hasCommunication()) {
                pauseForCommunication();
                return;
            }
            if (feedback.locked()) {
                L.i("WAKE_LOCKED_WAIT_FOR_USER");
                feedback.notifyLocked();
                reacquire(session);
                return;
            }
        }
        set(State.CHATGPT_LAUNCHING);
        launchStartedAt = SystemClock.elapsedRealtime();
        deeplinkTried = false;
        L.i("CHATGPT_LAUNCH_ATTEMPT route=AssistantActivity");
        GptLauncher.launchDirect(ctx);
        scheduleVoiceConfirm(session, VOICE_CONFIRM_MS);
    }

    private void scheduleVoiceConfirm(VoiceDiagnostics.Session session, long delay) {
        long launch = phase;
        later(() -> { if (currentPhase(launch, session)) checkVoiceConfirm(session); }, delay);
    }

    private void checkVoiceConfirm(VoiceDiagnostics.Session session) {
        if (state != State.CHATGPT_LAUNCHING) return;
        if (AudioStateMonitor.isVoiceConfirmed()) {
            confirmVoice();
            return;
        }
        if (feedback != null && feedback.locked()) {
            L.i("WAKE_LOCKED_BEFORE_FALLBACK");
            feedback.notifyLocked();
            reacquire();
            return;
        }
        if (!deeplinkTried) {
            deeplinkTried = true;
            L.i("VOICE_CONFIRM_TIMEOUT after=" + (SystemClock.elapsedRealtime() - launchStartedAt)
                    + "ms, falling back once");
            L.i("CHATGPT_LAUNCH_ATTEMPT route=deeplink");
            GptLauncher.launchDeeplink(ctx);
            scheduleVoiceConfirm(session, DEEPLINK_CONFIRM_MS);
            return;
        }
        L.i("VOICE_CONFIRM_TIMEOUT final, giving up and restoring KWS");
        reacquire(session);
    }

    private void confirmVoice() {
        confirmedVoiceSessions++;
        L.i("VOICE_CONFIRMED latencyMs=" + (SystemClock.elapsedRealtime() - launchStartedAt));
        set(State.VOICE_ACTIVE);
        voiceEndCandidateSince = 0;
    }

    // ---------------- audio state callbacks ----------------

    @Override
    public void onAudioStateChanged(String why) {
        if ((contextDialogue != null || !standaloneRequests.isEmpty()) && (hasCommunication() || (state == State.KWS_LISTENING
                && "recordingConfig".equals(why) && !AudioStateMonitor.hasOwnLiveCapture()))) {
            invalidateContextDialogue();
        }
        post(() -> {
            switch (state) {
                case KWS_LISTENING:
                case KWS_MODEL_LOADING:
                case KWS_REACQUIRING:
                    if (hasCommunication()) pauseForCommunication();
                    break;
                case CHATGPT_LAUNCHING:
                    if (AudioStateMonitor.isVoiceConfirmed()) confirmVoice();
                    break;
                case VOICE_ACTIVE:
                    evaluateVoiceEnd();
                    break;
                case EXTERNAL_COMMUNICATION:
                    if (!hasCommunication()) {
                        L.i("EXTERNAL_COMMUNICATION ended");
                        reacquire();
                    }
                    break;
                default:
                    break;
            }
        });
    }

    private void evaluateVoiceEnd() {
        boolean ended = !AudioStateMonitor.isCommunicationMode()
                && !AudioStateMonitor.hasRealCommunicationCapture();
        long now = SystemClock.elapsedRealtime();
        if (!ended) {
            voiceEndCandidateSince = 0;
            return;
        }
        if (voiceEndCandidateSince == 0) {
            voiceEndCandidateSince = now;
            long activeVoice = phase;
            later(() -> {
                if (currentPhase(activeVoice, null) && state == State.VOICE_ACTIVE) evaluateVoiceEnd();
            }, VOICE_END_DEBOUNCE_MS + 100);
            return;
        }
        if (now - voiceEndCandidateSince >= VOICE_END_DEBOUNCE_MS) {
            L.i("VOICE_ENDED");
            reacquire();
        }
    }

    /** Re-acquires the microphone inside the existing FGS. No ShimActivity on this path. */
    private void reacquire() { reacquire(diagnosticSession()); }

    private void reacquire(VoiceDiagnostics.Session session) {
        if (stopped.get() || state == State.KWS_REACQUIRING) return;
        if (hasCommunication()) {
            VoiceDiagnostics.record(session, VoiceDiagnostics.Event.RETURN_WAIT_CALL);
            pauseForCommunication();
            return;
        }
        finishReturn(VoiceDiagnostics.Event.RETURN_CANCELLED);
        returnMetrics = VoiceDiagnostics.begin(session, VoiceDiagnostics.Event.RETURN_START);
        set(State.KWS_REACQUIRING);
        L.i("MIC_REACQUIRE_BEGIN");
        AudioProbe.setFeeding(false);
        if (AudioProbe.hasWorker() && !AudioProbe.isRunning()) AudioProbe.stop();
        startReacquire(phase, 1, session, returnMetrics);
    }

    private void startReacquire(long returning, int attempt, VoiceDiagnostics.Session session,
                               VoiceDiagnostics.Operation metrics) {
        if (!currentPhase(returning, session)) return;
        if (AudioProbe.releaseFailed()) {
            fail("MIC_RELEASE_FAILED", null);
            return;
        }
        // Keep retry events in the recovery operation so its terminal status stays visible.
        VoiceDiagnostics.mark(metrics, VoiceDiagnostics.Event.MIC_RECOVERY_ATTEMPT);
        AudioProbe.start("REACQUIRE");
        pollReacquire(returning, SystemClock.elapsedRealtime(), attempt, session, metrics);
    }

    /** A single recovery operation owns at most two starts; stale polls cannot start capture. */
    private void pollReacquire(long returning, long t0, int attempt, VoiceDiagnostics.Session session,
                              VoiceDiagnostics.Operation metrics) {
        if (!currentPhase(returning, session)) return;
        if (hasCommunication()) {
            pauseForCommunication();
            return;
        }
        boolean running = AudioProbe.isRunning();
        boolean live = AudioStateMonitor.hasOwnLiveCapture();
        if (running && live) {
            if (!prepareStream()) return;
            var dialogue = contextDialogue;
            if (dialogue != null && contextEligible()) {
                dialogue.captureReady(AudioProbe.generation(), SystemClock.elapsedRealtime());
            }
            AudioProbe.setFeeding(true);
            microphoneFault = "";
            set(State.KWS_LISTENING);
            VoiceDiagnostics.finish(metrics, VoiceDiagnostics.Event.RETURN_OK);
            if (returnMetrics == metrics) returnMetrics = null;
            L.i("MIC_REACQUIRE_OK latencyMs=" + (SystemClock.elapsedRealtime() - t0)
                    + " attempts=" + attempt);
            L.i("KWS_READY");
            return;
        }
        if (SystemClock.elapsedRealtime() - t0 >= REACQUIRE_CONFIRM_MS) {
            if (attempt < MAX_MIC_STARTS) {
                AudioProbe.stop();
                later(() -> startReacquire(returning, attempt + 1, session, metrics), MIC_RETRY_DELAY_MS);
                return;
            }
            L.i("MIC_REACQUIRE_FAIL running=" + running + " liveCapture=" + live
                    + " own=" + AudioStateMonitor.ownCaptureState());
            VoiceDiagnostics.finish(metrics, VoiceDiagnostics.Event.RETURN_TIMEOUT);
            fail("MIC_REACQUIRE_TIMEOUT", null);
            return;
        }
        later(() -> pollReacquire(returning, t0, attempt, session, metrics), 100);
    }

    private boolean currentPhase(long expected, VoiceDiagnostics.Session session) {
        return phase == expected || stale(session);
    }

    private static boolean currentCapture(long expected, VoiceDiagnostics.Session session) {
        return AudioProbe.generation() == expected || stale(session);
    }

    private static boolean stale(VoiceDiagnostics.Session session) {
        VoiceDiagnostics.record(session, VoiceDiagnostics.Event.MIC_STALE_CALLBACK);
        return false;
    }

    private void finishReturn(VoiceDiagnostics.Event outcome) {
        VoiceDiagnostics.finish(returnMetrics, outcome);
        returnMetrics = null;
    }

    boolean isStopped() {
        return stopped.get();
    }

    public void stop() {
        if (!stopped.compareAndSet(false, true)) return;
        invalidateContextDialogue();
        diagnostics.close();
        if(TdHandsFree.armed()){TdHandsFree.end(ctx);TdAuthorization.INSTANCE.disconnect(false);}
        CallOffer.cancel(ctx);TelegramOffer.cancel(ctx);
        AppOffer.cancel(ctx);
        exec.execute(() -> {
            try {
                cancelTdAlerts();
                AudioProbe.setFeeding(false);
                AudioProbe.stop();
                AudioProbe.bind(null, null);
                AudioStateMonitor.clearListener(this);
                if (!AudioProbe.hasWorker()) kws.release();
            } finally {
                if (feedback != null) { feedback.cancelNotification(); feedback.cancelLocalReport(); }
                set(State.STOPPED);
            }
        });
    }

    private static boolean hasCommunication() {
        return AudioStateMonitor.isCommunicationMode()
                || AudioStateMonitor.hasRealCommunicationCapture();
    }

    private void pauseForCommunication() {
        invalidateContextDialogue();
        finishReturn(VoiceDiagnostics.Event.RETURN_WAIT_CALL);
        cancelTdAlerts();
        if(TdHandsFree.armed())TdHandsFree.cancel(ctx);
        CallOffer.cancel(ctx);TelegramOffer.cancel(ctx);
        set(State.EXTERNAL_COMMUNICATION);
        AudioProbe.setFeeding(false);
        AudioProbe.stop();
        if (!AudioProbe.hasWorker()) kws.releaseStream();
    }

    private void fail(String reason, Throwable error) {
        invalidateContextDialogue();
        finishReturn(VoiceDiagnostics.Event.RETURN_CAPTURE_ERROR);
        microphoneFault = reason;
        cancelTdAlerts();
        L.e(reason, error);
        if(TdHandsFree.armed()){TdHandsFree.end(ctx);TdAuthorization.INSTANCE.disconnect(false);}
        CallOffer.cancel(ctx);TelegramOffer.cancel(ctx);
        AppOffer.cancel(ctx);
        if (feedback != null) feedback.cancelNotification();
        AudioProbe.setFeeding(false);
        if (!AudioProbe.hasWorker() || !"MIC_RELEASE_TIMEOUT".equals(reason)) AudioProbe.stop();
        if (!AudioProbe.hasWorker()) kws.releaseStream();
        set(State.ERROR);
    }

    private void runIfActive(Runnable task) {
        if (stopped.get()) return;
        try {
            task.run();
        } catch (Throwable error) {
            fail("WAKE_CONTROLLER_FAIL", error);
        }
    }

    private void post(Runnable task) {
        if (!stopped.get()) exec.execute(() -> runIfActive(task));
    }

    private void later(Runnable task, long delayMs) {
        if (!stopped.get()) exec.schedule(() -> runIfActive(task), delayMs, TimeUnit.MILLISECONDS);
    }
}
