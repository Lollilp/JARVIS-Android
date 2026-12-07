package com.desmond.gptwake;

import com.desmond.hybridcore.ReadOnlyDialogue.Capture;
import android.content.Context;
import android.content.res.AssetManager;
import com.k2fsa.sherpa.onnx.SileroVadModelConfig;
import com.k2fsa.sherpa.onnx.Vad;
import com.k2fsa.sherpa.onnx.VadModelConfig;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.LibVosk;
import org.vosk.LogLevel;

import static com.desmond.gptwake.VoiceDiagnostics.*;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;

/** Local, bounded speech-segment detection. No audio files, transcript logs, or network. */
final class RussianWakeEngine {
    private static final int RATE = 16000, WINDOW = 512;
    private static final String[] PHRASES = {
        RussianWakeGate.TARGET, RussianWakeGate.READY, RussianWakeGate.DIAGNOSTIC,
        RussianWakeGate.DISMISS, "привет как дела", "джарвис", "добрый вечер джарвис",
        "привет друг", "привет джарвис включи музыку", "привет жарко",
        "привет алекс", "привет сервис", "что нового", "доброе утро", "привет", "[unk]"
    };
    private static final String GRAMMAR = grammar();
    private static String grammar() {
        java.util.List<String> phrases = new java.util.ArrayList<>(Arrays.asList(PHRASES));
        phrases.addAll(Arrays.asList(RussianWakeGate.DEVICE));
        phrases.addAll(Arrays.asList(RussianWakeGate.GPT_PHRASES));
        return new JSONArray(phrases).toString();
    }
    private final java.util.Set<String> tdPhrases;
    private final String tdGrammar;
    static String tdGrammar(java.util.Set<String> phrases)throws Exception{
        JSONArray a=new JSONArray(GRAMMAR);for(String phrase:phrases)a.put(phrase);return a.toString();
    }
    private final Context context;
    private final CommandSnapshot commands;
    private final String customGrammar;
    private final TimerCatalog timers;
    private final String timerGrammar;
    private final AlarmCatalog alarms;
    private final String alarmGrammar;
    private volatile boolean alarmHealthy;
    private volatile boolean timerHealthy;
    private volatile boolean customHealthy;
    private final Model model;
    private final Decoder commandDecoder = this::decode;
    private final Vad vad;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "russian-asr"));
    private final float[] window = new float[WINDOW];
    private int length;
    private long vadSamples;
    private long generation, pendingGeneration;
    private record Recognition(String legacy, CoreContextGate.Observation context) {}
    private volatile Future<Recognition> pending;
    private volatile boolean segmentOpen;
    private int consecutiveAsrFailures;
    private final VoiceDiagnostics diagnostics;
    final int inboxVocabularySize;
    private Operation pendingMetrics;
    private Session pendingSession, hitSession;
    private Attempt hitAttempt;
    private CoreContextGate.Observation contextHit;
    private record ContextAttempt(WakeController owner, Capture capture,
                                  CoreContextGate.StandaloneCapture standalone) {}
    private ContextAttempt contextAttempt;
    private HybridShadow.Attempt shadowAttempt;

    private void resetShadowContext() {
        shadowAttempt = null;
        var session = diagnostics == null ? null : diagnostics.session();
        var shadow = session == null ? null : session.shadow();
        if (shadow != null) shadow.resetContext(android.os.SystemClock.elapsedRealtime());
    }

    private static void shadowModel(VoiceDiagnostics diagnostics, boolean loaded) {
        var session = diagnostics == null ? null : diagnostics.session();
        var shadow = session == null ? null : session.shadow();
        if (shadow != null) shadow.model(loaded);
    }

    Session hitDiagnostics() { return hitSession; }
    Attempt hitAttempt() { return hitAttempt; }
    CoreContextGate.Observation contextHit() { return contextHit; }
    boolean recognitionBusy() { return segmentOpen || pending != null; }
    private boolean active, closed;
    private String lastDictation;

    static RussianWakeEngine load(Context context, AssetManager assets, VoiceDiagnostics diagnostics) throws Exception {
        File dir = new File(context.getFilesDir(), "vosk-ru-022-beta");
        File ready = new File(dir, ".ready");
        if (!ready.isFile()) {
            copyAssets(assets, "ru-vosk", dir);
            if (!ready.createNewFile() && !ready.isFile()) throw new IOException("Model marker");
        }
        if (!new File(dir, "am/final.mdl").isFile() || !new File(dir, "graph/HCLr.fst").isFile())
            throw new IOException("Russian model incomplete");
        LibVosk.setLogLevel(LogLevel.WARNINGS);
        Model model = new Model(dir.getAbsolutePath());
        boolean ok = false;
        try {
            SileroVadModelConfig silero = new SileroVadModelConfig();
            silero.setModel("ja/silero_vad.onnx");
            silero.setThreshold(0.5f);
            silero.setMinSilenceDuration(0.45f);
            silero.setMinSpeechDuration(0.25f);
            silero.setMaxSpeechDuration(8f);
            silero.setWindowSize(WINDOW);
            VadModelConfig cfg = new VadModelConfig();
            cfg.setSileroVadModelConfig(silero);
            cfg.setSampleRate(RATE);
            cfg.setNumThreads(1);
            // Keep the tested grammar byte-for-byte for built-in candidates. Only custom
            // candidates use the extended grammar; failure cannot broaden the allowlist.
            CommandSnapshot snapshot=CommandSnapshot.empty();
            String customGrammar=GRAMMAR;
            try {
                java.util.List<CommandRegistry.Rule> rules=CommandStore.load(context);
                long suspendedMedia=rules.stream().filter(r->r.enabled&&r.action.media()).count();
                java.util.List<CommandRegistry.Rule> activeRules=new java.util.ArrayList<>();
                for(CommandRegistry.Rule r:rules)if(!r.action.media()&&(r.action!=CommandRegistry.Action.CALL_CONTACT||CallTargets.enabled(context))&&(r.action!=CommandRegistry.Action.TELEGRAM_CHAT||TelegramTargets.enabled(context)))activeRules.add(r);
                L.i("MEDIA_RULES_SUSPENDED count="+suspendedMedia);
                if(activeRules.stream().anyMatch(r->r.enabled)){
                    com.sun.jna.Function find=com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
                    snapshot=new CommandSnapshot(activeRules,word->find.invokeInt(new Object[]{
                        model.getPointer(),terminatedUtf8(word)
                    })>0);
                    JSONArray extended=new JSONArray(GRAMMAR);
                    for(String phrase:snapshot.phrases())extended.put(phrase);
                    customGrammar=extended.toString();
                    if(!snapshot.phrases().isEmpty()){
                        try(Recognizer probe=new Recognizer(model,RATE,customGrammar)){
                            // Constructor preflight; actual decoding remains exact and fail closed.
                        }
                    }
                    L.i("CUSTOM_RULES active="+snapshot.phrases().size()+" skippedVocabulary="+snapshot.skipped());
                }else L.i("CUSTOM_RULES active=0 skippedVocabulary=0");
            }catch(Exception|LinkageError err){
                snapshot=CommandSnapshot.empty();customGrammar=GRAMMAR;
                L.i("CUSTOM_RULES_DISABLED setup="+err.getClass().getSimpleName());
            }
            TimerCatalog timers=TimerCatalog.empty();String timerGrammar=GRAMMAR;
            if(MediaTimeControl.timerEnabled(context)){
                try{
                    java.util.List<CommandRegistry.Rule> rules=CommandStore.load(context);
                    com.sun.jna.Function find=com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
                    timers=new TimerCatalog(rules,word->find.invokeInt(new Object[]{model.getPointer(),terminatedUtf8(word)})>0);
                    JSONArray extended=new JSONArray(GRAMMAR);
                    for(String phrase:timers.phrases())extended.put(phrase);
                    timerGrammar=extended.toString();
                    if(!timers.phrases().isEmpty())try(Recognizer probe=new Recognizer(model,RATE,timerGrammar)){}
                    L.i("TIMER_RULES active="+timers.phrases().size()+" skippedVocabulary="+timers.skipped+" conflicts="+timers.conflicts);
                }catch(Exception|LinkageError err){
                    timers=TimerCatalog.empty();timerGrammar=GRAMMAR;L.i("TIMER_RULES_DISABLED setup="+err.getClass().getSimpleName());
                }
            }
            AlarmCatalog alarms=AlarmCatalog.empty();String alarmGrammar=GRAMMAR;
            if(MediaTimeControl.alarmEnabled(context)){
                try{
                    java.util.List<CommandRegistry.Rule> rules=CommandStore.load(context);
                    com.sun.jna.Function find=com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
                    alarms=new AlarmCatalog(rules,word->find.invokeInt(new Object[]{model.getPointer(),terminatedUtf8(word)})>0);
                    JSONArray extended=new JSONArray(GRAMMAR);
                    for(String phrase:alarms.phrases())extended.put(phrase);
                    alarmGrammar=extended.toString();
                    if(!alarms.phrases().isEmpty())try(Recognizer probe=new Recognizer(model,RATE,alarmGrammar)){}
                    L.i("ALARM_RULES active="+alarms.phrases().size()+" skippedVocabulary="+alarms.skipped+" conflicts="+alarms.conflicts);
                }catch(Exception|LinkageError err){
                    alarms=AlarmCatalog.empty();alarmGrammar=GRAMMAR;L.i("ALARM_RULES_DISABLED setup="+err.getClass().getSimpleName());
                }
            }
            java.util.Set<String> tdPhrases=java.util.Collections.emptySet();String tdGrammar=GRAMMAR;
            boolean vocabularyFailed = false;
            if (BuildConfig.TELEGRAM_ENABLED) try{
                com.sun.jna.Function find=com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
                tdPhrases=TdHandsFree.supported(word->find.invokeInt(new Object[]{model.getPointer(),terminatedUtf8(word)})>0);
                tdGrammar=tdGrammar(tdPhrases);
                if(!tdPhrases.isEmpty())try(Recognizer probe=new Recognizer(model,RATE,tdGrammar)){}
            }catch(Exception|LinkageError err){tdPhrases=java.util.Collections.emptySet();tdGrammar=GRAMMAR;vocabularyFailed=true;TdHandsFree.asrStatus("VOCABULARY_SETUP_FAILED");}
            int checks=0,replies=0;for(String phrase:tdPhrases){String action=TdHandsFree.canonical(phrase);if(TdHandsFree.CHECK.equals(action))checks++;if(TdHandsFree.REPLY.equals(action))replies++;}
            TdHandsFree.vocabularyStatus(checks,replies,tdPhrases.size());
            RussianWakeEngine engine = new RussianWakeEngine(context.getApplicationContext(), model, new Vad(assets, cfg),snapshot,customGrammar,timers,timerGrammar,alarms,alarmGrammar,tdPhrases,tdGrammar,diagnostics,vocabularyFailed ? -2 : checks);
            ok = true;
            L.i("RU_MODEL_READY");
            shadowModel(diagnostics, true);
            return engine;
        } finally { if (!ok) model.close(); }
    }

    private RussianWakeEngine(Context context,Model model, Vad vad,CommandSnapshot commands,String customGrammar,TimerCatalog timers,String timerGrammar,AlarmCatalog alarms,String alarmGrammar,java.util.Set<String> tdPhrases,String tdGrammar, VoiceDiagnostics diagnostics, int inboxVocabularySize) {
        this.diagnostics = diagnostics;
        this.inboxVocabularySize = inboxVocabularySize;
        this.tdPhrases=tdPhrases;this.tdGrammar=tdGrammar;
        this.context=context;this.model = model; this.vad = vad; this.commands=commands; this.customGrammar=customGrammar;
        customHealthy=!commands.phrases().isEmpty();
        this.timers=timers;this.timerGrammar=timerGrammar;timerHealthy=!timers.phrases().isEmpty();
        this.alarms=alarms;this.alarmGrammar=alarmGrammar;alarmHealthy=!alarms.phrases().isEmpty();
    }
    private static byte[] terminatedUtf8(String word){
        byte[] bytes=word.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return Arrays.copyOf(bytes,bytes.length+1);
    }
    CommandRegistry.Rule customRule(String token){return customHealthy?commands.rule(token):null;}

    Integer timerValue(String token){return timerHealthy?timers.value(token):null;}

    Integer alarmValue(String token){return alarmHealthy?alarms.value(token):null;}

    void newStream() {
        releaseStream();
        if (closed) throw new IllegalStateException("Russian engine closed");
        active = true;
    }

    void releaseStream() {
        resetShadowContext();
        contextAttempt = null;
        finish(pendingMetrics, ASR_STALE);
        active = false; generation++; consecutiveAsrFailures = 0; length = 0; vadSamples = 0; lastDictation=null;
        segmentOpen = false;
        Arrays.fill(window, 0f);
        if (!closed) vad.reset();
    }

    String accept(float[] samples, int rate) {
        hitSession = null;
        hitAttempt = null;
        contextHit = null;
        if (!active || closed) return null;
        if (rate != RATE) throw new IllegalArgumentException("Expected 16 kHz audio");
        final String tdCapture=TdHandsFree.captureId(context);
        final String dictation=tdCapture!=null?tdCapture:TelegramOffer.captureId();
        // Start with a fresh VAD window; never reinterpret an older command or buffered segment.
        if(!java.util.Objects.equals(lastDictation,dictation)){
            resetShadowContext();
            contextAttempt = null;
            finish(pendingMetrics, ASR_STALE);
            lastDictation=dictation;generation++;length=0;vadSamples=0;Arrays.fill(window,0f);vad.reset();
        }
        if (pending != null && pending.isDone()) {
            Recognition result;
            try {
                result = pending.get();
                consecutiveAsrFailures = 0;
            } catch (InterruptedException e) {
                finish(pendingMetrics, ASR_ERROR);
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (ExecutionException e) {
                boolean current = pendingGeneration == generation;
                finish(pendingMetrics, current ? ASR_ERROR : ASR_STALE);
                pending = null;
                pendingMetrics = null;
                pendingSession = null;
                if (!(e.getCause() instanceof Exception)) throw new IllegalStateException(e.getCause());
                if (current) {
                    if (++consecutiveAsrFailures > 1) throw new IllegalStateException(e.getCause());
                    // A single failure leaves AudioRecord alive. A repeated failure uses the
                    // normal error path. No partial decode is carried into the next segment.
                    resetShadowContext();
                    contextAttempt = null;
                    length = 0;
                    vadSamples = 0;
                    Arrays.fill(window, 0f);
                    vad.reset();
                    return null;
                }
                result = null;
            }
            pending = null;
            Attempt decodedAttempt = pendingMetrics == null ? null : pendingMetrics.attempt();
            finish(pendingMetrics, pendingGeneration == generation ? ASR_DONE : ASR_STALE);
            pendingMetrics = null;
            if (result != null && pendingGeneration == generation) {
                hitSession = pendingSession;
                hitAttempt = decodedAttempt;
                contextHit = result.context();
                pendingSession = null;
                return result.legacy();
            }
            pendingSession = null;
        }
        for (int i = 0; i < samples.length;) {
            int n = Math.min(WINDOW-length, samples.length-i);
            System.arraycopy(samples,i,window,length,n);
            i += n; length += n;
            if (length < WINDOW) continue;
            length = 0;
            Session session = diagnostics == null ? null : diagnostics.session();
            boolean watchContextOnset = (BuildConfig.CORE_CONTEXT_DIALOGUE || BuildConfig.CORE_BATTERY_VOICE
                    || BuildConfig.CORE_NATURAL_READ_ONLY)
                    && dictation == null && !segmentOpen;
            try {
                vad.acceptWaveform(window);
                segmentOpen = vad.isSpeechDetected();
                vadSamples += WINDOW;
            } catch (RuntimeException | LinkageError error) {
                record(session, VAD_ERROR);
                throw error;
            }
            if (watchContextOnset && segmentOpen) {
                var owner = WakeService.controller();
                if (owner != null) {
                    long microphone = AudioProbe.generation();
                    var capture = owner.contextCapture(microphone);
                    var standalone = owner.standaloneCapture(microphone);
                    contextAttempt = capture == null && standalone == null
                            ? null : new ContextAttempt(owner, capture, standalone);
                }
            }
            var shadow = session == null || dictation != null ? null : session.shadow();
            if (shadow != null && shadowAttempt == null && pending == null && segmentOpen) {
                shadowAttempt = shadow.begin(android.os.SystemClock.elapsedRealtime());
            }
            while (!vad.empty()) {
                var segment = vad.front();
                float[] speech = segment.getSamples();
                if (session != null) {
                    long tail = vadSamples - segment.getStart() - speech.length;
                    if (tail >= 0 && tail <= RATE * 60L)
                        session.timing(Timing.VAD_END_ESTIMATE, tail * 1000 / RATE);
                }
                vad.pop();
                var attempt = shadowAttempt;
                shadowAttempt = null;
                var contextual = contextAttempt;
                contextAttempt = null;
                // Drop overloaded or long segments rather than queue ambient audio.
                Event disposition = segmentDisposition(pending != null, speech.length);
                long segmentMs = speech.length * 1000L / RATE;
                record(session, disposition, segmentMs);
                Attempt diagnosticAttempt = null;
                if (session != null) {
                    var queue = pending == null ? QueueState.IDLE
                            : pending.isDone() ? QueueState.RESULT_READY : QueueState.IN_FLIGHT;
                    diagnosticAttempt = session.segment(disposition, queue, AudioStateMonitor.diagnosticCapture(), segmentMs);
                }
                if (disposition != VAD_ACCEPTED) {
                    if (attempt != null) attempt.owner().abandon(attempt, android.os.SystemClock.elapsedRealtime());
                    if (contextual != null && contextual.capture() != null && contextual.capture().reply())
                        contextual.owner().contextAsrFailed(contextual.capture());
                    Arrays.fill(speech,0f);
                    continue;
                }
                short[] pcm = new short[speech.length + RATE];
                for (int j=0;j<speech.length;j++)
                    pcm[RATE/4+j]=(short)Math.max(-32768,Math.min(32767,Math.round(speech[j]*32768f)));
                Arrays.fill(speech,0f);
                pendingGeneration = generation;
                pendingSession = session;
                Operation metrics = session == null ? null : session.begin(ASR_SUBMITTED, diagnosticAttempt);
                pendingMetrics = metrics;
                long captureGeneration = AudioProbe.generation();
                WakeController draftOwner = tdCapture == null ? null : WakeService.controller();
                var observed = attempt != null ? attempt
                        : shadow == null ? null : shadow.begin(android.os.SystemClock.elapsedRealtime());
                pending = worker.submit(() -> {
                    mark(metrics, ASR_RUNNING);
                    try {
                        if(tdCapture!=null){
                            TdHandsFree.DraftCompletion completion = null;
                            try {
                                if (tdCapture.equals(TdHandsFree.captureId(context))) {
                                    completion = TdHandsFree.completeForPlayback(context, tdCapture, decode(pcm, null));
                                }
                            } catch (Exception | LinkageError ignored) {
                                completion = TdHandsFree.completeForPlayback(context, tdCapture, "");
                            }
                            if (metrics != null) metrics.speech(Speech.DICTATION, Name.NOT_INSPECTED,
                                    completion != null && completion.saved() ? Route.DICTATION_READY : Route.DICTATION_REFUSED);
                            if (draftOwner != null && completion != null) draftOwner.tdDraftReady(captureGeneration, completion, session);
                            return null;
                        }
                        if(dictation!=null){
                            if (metrics != null) metrics.speech(Speech.DICTATION, Name.NOT_INSPECTED, Route.ROUTED);
                            try{
                                if(dictation.equals(TelegramOffer.captureId()))
                                    TelegramOffer.completeDictation(dictation,decode(pcm,null));
                            }catch(Exception|LinkageError ignored){
                                TelegramOffer.completeDictation(dictation,"");
                            }
                            return null;
                        }
                        return decodeRoutedCommand(pcm, metrics, observed, contextual);
                    } catch (Exception | LinkageError failure) {
                        if (contextual != null && contextual.capture() != null && contextual.capture().reply())
                            contextual.owner().contextAsrFailed(contextual.capture());
                        if (metrics != null) metrics.speech(Speech.UNCLASSIFIED, Name.NO_TEXT, Route.ASR_ERROR);
                        if (observed != null) observed.owner().abandon(observed, android.os.SystemClock.elapsedRealtime());
                        throw failure;
                    } finally { Arrays.fill(pcm,(short)0); }
                });
            }
        }
        return null;
    }

    private Recognition decodeRoutedCommand(short[] pcm, Operation metrics, HybridShadow.Attempt observed,
                                            ContextAttempt contextual) throws Exception {
        long start = System.nanoTime();
        String free = decodeCommand(pcm, null, metrics);
        String hit=null;
        boolean hf=TdHandsFree.armed();
        if(hf)TdHandsFree.segment();
        boolean otherCandidate=(customHealthy&&commands.candidate(free))||(timerHealthy&&timers.candidate(free))||(alarmHealthy&&alarms.candidate(free));
        boolean customConflict=TdHandsFree.alias(free)&&otherCandidate;
        boolean inbox=hf&&TdHandsFree.inboxMode()&&TdHandsFree.allowed(context);
        boolean inboxAttempt=false;
        if (metrics != null && TdHandsFree.CHECK.equals(TdHandsFree.canonical(free))) {
            if (customConflict) recordCurrent(metrics, INBOX_CONFLICT);
            if (!tdPhrases.contains(free)) recordCurrent(metrics, INBOX_PHRASE_UNAVAILABLE);
        }
        if(tdPhrases.contains(free)&&(!TdHandsFree.alias(free)||hf)&&!customConflict){
            TdHandsFree.asrStatus("CANDIDATE");
            try{
                String restricted=decodeCommand(pcm,tdGrammar,metrics);hit=TdHandsFree.match(free,restricted);
                if (TdHandsFree.CHECK.equals(hit)) recordCurrent(metrics, INBOX_EXACT);
                if(hit==null&&inbox&&TdHandsFree.CHECK.equals(TdHandsFree.canonical(free))){
                    inboxAttempt=true;
                    if(!otherCommand(restricted))hit=TdHandsFree.inboxReadMatch(free,restricted);
                    recordCurrent(metrics, hit == null ? INBOX_REJECTED : INBOX_FALLBACK);
                }
                if (hit == null && !inboxAttempt && TdHandsFree.CHECK.equals(TdHandsFree.canonical(free))) {
                    recordCurrent(metrics, INBOX_REJECTED);
                }
                TdHandsFree.asrStatus(hit==null?"REJECTED":inboxAttempt?"INBOX_CHECK_MATCHED":"MATCHED");
            }catch(Exception|LinkageError ignored){
                hit=null;
                if (TdHandsFree.CHECK.equals(TdHandsFree.canonical(free))) recordCurrent(metrics, INBOX_REJECTED);
                TdHandsFree.asrStatus("GRAMMAR_ERROR");
            }
        }else if(RussianWakeGate.allowed(free)
                && !(RussianWakeGate.DATE.equals(free) && customHealthy && commands.candidate(free))){
            recordCurrent(metrics, GATE_CANDIDATE);
            hit=RussianWakeGate.command(free,decodeCommand(pcm,GRAMMAR,metrics));
            recordCurrent(metrics, hit == null ? GATE_MISMATCH : GATE_MATCH);
        }else if(customHealthy&&commands.candidate(free)){
            try{
                hit=commands.match(free,decodeCommand(pcm,customGrammar,metrics));
            }catch(Exception|LinkageError err){
                customHealthy=false;
                L.i("CUSTOM_RULES_DISABLED decode="+err.getClass().getSimpleName());
            }
        }else if(timerHealthy&&timers.candidate(free)){
            try{hit=timers.match(free,decodeCommand(pcm,timerGrammar,metrics));}
            catch(Exception|LinkageError err){timerHealthy=false;L.i("TIMER_RULES_DISABLED decode="+err.getClass().getSimpleName());}
        }else if(alarmHealthy&&alarms.candidate(free)){
            try{hit=alarms.match(free,decodeCommand(pcm,alarmGrammar,metrics));}
            catch(Exception|LinkageError err){alarmHealthy=false;L.i("ALARM_RULES_DISABLED decode="+err.getClass().getSimpleName());}
        }
        // New read-only aliases use a separate grammar. Never modify the tested legacy grammar.
        // Existing rules have priority, and even a disabled custom rule reserves its phrase.
        if(hit==null && !otherCandidate && !commands.candidate(free)
                && !timers.candidate(free) && !alarms.candidate(free)
                && CoreAliasAccess.permitted(context, free)) {
            try {
                var find = com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
                boolean known = true;
                for (String word : free.split(" ")) {
                    if (find.invokeInt(new Object[]{model.getPointer(), terminatedUtf8(word)}) <= 0) {
                        known = false; break;
                    }
                }
                if (known) {
                    JSONArray grammar = new JSONArray(GRAMMAR);
                    grammar.put(free);
                    recordCurrent(metrics, GATE_CANDIDATE);
                    String restricted = decodeCommand(pcm, grammar.toString(), metrics);
                    if (CoreReadOnlyAliases.evaluate(true, BuildConfig.TELEGRAM_ENABLED, false,
                            CoreAliasAccess.permitted(context, free), true, free, restricted) != null) hit = free;
                    recordCurrent(metrics, hit == null ? GATE_MISMATCH : GATE_MATCH);
                }
            } catch(Exception | LinkageError failure) {
                // No alias result on vocabulary or decoder failure. Never retry with a weaker gate.
                hit = null;
                L.i("CORE_ALIAS_REFUSED");
            }
        }
        if(hit==null&&inbox&&!otherCandidate&&!RussianWakeGate.allowed(free)&&!tdPhrases.contains(free)&&TdHandsFree.inboxReadCandidate(free)){
            inboxAttempt=true;TdHandsFree.asrStatus("INBOX_CHECK_CANDIDATE");
            try{
                String restricted=decodeCommand(pcm,tdGrammar,metrics);
                if(tdPhrases.contains(restricted)&&!otherCommand(restricted)&&TdHandsFree.inboxMode()&&TdHandsFree.allowed(context))hit=TdHandsFree.inboxReadMatch(free,restricted);
                recordCurrent(metrics, hit == null ? INBOX_REJECTED : INBOX_FALLBACK);
                TdHandsFree.asrStatus(hit==null?"INBOX_CHECK_REJECTED":"INBOX_CHECK_MATCHED");
            }catch(Exception|LinkageError ignored){
                recordCurrent(metrics, INBOX_REJECTED);
                TdHandsFree.asrStatus("INBOX_CHECK_GRAMMAR_ERROR");
            }
        }
        if (metrics != null && hit == null && !free.isEmpty() && !RussianWakeGate.allowed(free)) {
            recordCurrent(metrics, GATE_NO_RULE);
        }
        if(hf&&hit==null&&!inboxAttempt&&!tdPhrases.contains(free)&&free.startsWith("джарвис "))TdHandsFree.asrStatus("NO_SUPPORTED_PHRASE");
        if (metrics != null) {
            var name = nameEvidence(free);
            var type = speechEvidence(free, hit, name);
            metrics.speech(type, name, routeEvidence(free, hit, customConflict, metrics.restricted()));
        }
        if (observed != null) {
            var evidence = observed.owner().compare(observed, free, hit, android.os.SystemClock.elapsedRealtime());
            if (metrics != null) metrics.hybrid(evidence);
        }
        L.i("RU_ASR_STATS decodeMs="+(System.nanoTime()-start)/1000000+" matched="+(hit!=null));
        var context = contextual == null ? null
                : CoreContextGate.verify(contextual.capture(), contextual.standalone(), hit, free, pcm,
                    this::reservedForContext, this::contextWordKnown,
                    (segment, grammar) -> decodeCommand(segment, grammar, metrics));
        return hit == null && context == null ? null : new Recognition(hit, context);
    }

    private boolean contextWordKnown(String word) {
        var find = com.sun.jna.NativeLibrary.getInstance("vosk").getFunction("vosk_model_find_word");
        return find.invokeInt(new Object[]{model.getPointer(), terminatedUtf8(word)}) > 0;
    }

    private boolean reservedForContext(String phrase) {
        if (RussianWakeGate.allowed(phrase) || CoreReadOnlyAliases.candidate(phrase) != null
                || tdPhrases.contains(phrase) || TdHandsFree.command(phrase)
                || commands.candidate(phrase) || timers.candidate(phrase) || alarms.candidate(phrase)) return true;
        // Includes disabled, vocabulary-filtered and otherwise inactive rules. An unreadable
        // catalog propagates to the context gate, which declines only the context route.
        return CommandStore.reserves(context, phrase);
    }

    static Name nameEvidence(String free) {
        if (free.isEmpty()) return Name.NO_TEXT;
        if ("джарвис".equals(free) || free.startsWith("джарвис ")) return Name.FIRST;
        if ("привет джарвис".equals(free) || free.startsWith("привет джарвис ")) return Name.AFTER_GREETING;
        if (free.contains(" джарвис ") || free.endsWith(" джарвис")) return Name.ELSEWHERE;
        return Name.MISSING;
    }

    static Speech speechEvidence(String free, String hit, Name name) {
        if (RussianWakeGate.TARGET.equals(free) || RussianWakeGate.TARGET.equals(hit) || "привет".equals(free)) {
            return Speech.ACTIVATION;
        }
        if ("джарвис".equals(free)) return Speech.NAME_ONLY;
        if (TdHandsFree.CHECK.equals(hit) || TdHandsFree.CHECK.equals(TdHandsFree.canonical(free))) {
            return Speech.INBOX_COMMAND;
        }
        if (name == Name.MISSING && TdHandsFree.CHECK.equals(TdHandsFree.canonical("джарвис " + free))) {
            return Speech.INBOX_WITHOUT_NAME;
        }
        return name == Name.FIRST ? Speech.COMMAND : Speech.UNCLASSIFIED;
    }

    static Route routeEvidence(String free, String hit, boolean conflict, Event restricted) {
        if (hit != null) return Route.ROUTED;
        if (free.isEmpty()) return Route.FREE_EMPTY;
        if (conflict) return Route.INBOX_CONFLICT;
        if (restricted == GRAMMAR_EMPTY) return Route.RESTRICTED_EMPTY;
        if (restricted == GRAMMAR_ERROR) return Route.RESTRICTED_ERROR;
        if (restricted == GRAMMAR_TEXT) return Route.RESTRICTED_MISMATCH;
        return Route.FREE_NOT_ROUTABLE;
    }

    static Event segmentDisposition(boolean busy, int samples) {
        if (busy) return VAD_BUSY;
        if (samples < RATE / 4) return VAD_SHORT;
        if (samples >= RATE * 7.9) return VAD_LONG;
        return VAD_ACCEPTED;
    }

    private static void recordCurrent(Operation operation, Event event) {
        if (operation != null) operation.recordRelated(event);
    }

    @FunctionalInterface
    interface Decoder {
        String decode(short[] pcm, String grammar) throws Exception;
    }

    private String decodeCommand(short[] pcm, String grammar, Operation metrics) throws Exception {
        return observeDecode(commandDecoder, pcm, grammar, metrics);
    }

    static String observeDecode(Decoder decoder, short[] pcm, String grammar, Operation metrics)
            throws Exception {
        if (metrics == null || !metrics.active()) return decoder.decode(pcm, grammar);
        boolean free = grammar == null;
        metrics.event(free ? FREE_START : GRAMMAR_START);
        long start = System.nanoTime();
        try {
            String result = decoder.decode(pcm, grammar);
            Event outcome = free ? (result.isEmpty() ? FREE_EMPTY : FREE_TEXT)
                                 : (result.isEmpty() ? GRAMMAR_EMPTY : GRAMMAR_TEXT);
            metrics.event(outcome, (System.nanoTime() - start) / 1_000_000L);
            return result;
        } catch (Exception | LinkageError error) {
            metrics.event(free ? FREE_ERROR : GRAMMAR_ERROR, (System.nanoTime() - start) / 1_000_000L);
            throw error;
        }
    }

    private boolean otherCommand(String phrase){
        return RussianWakeGate.allowed(phrase)||(customHealthy&&commands.candidate(phrase))||(timerHealthy&&timers.candidate(phrase))||(alarmHealthy&&alarms.candidate(phrase));
    }

    private String decode(short[] pcm, String grammar) throws Exception {
        return decode(model, pcm, grammar);
    }

    static String decode(Model model, short[] pcm, String grammar) throws Exception {
        StringBuilder out = new StringBuilder();
        try (Recognizer rec = grammar != null ? new Recognizer(model,RATE,grammar) : new Recognizer(model,RATE)) {
            short[] chunk = new short[4000];
            try {
                for (int i=0;i<pcm.length;i+=chunk.length) {
                    int n = Math.min(chunk.length,pcm.length-i);
                    System.arraycopy(pcm,i,chunk,0,n);
                    if (rec.acceptWaveForm(chunk,n)) append(out,rec.getResult());
                }
                append(out,rec.getFinalResult());
            } finally { Arrays.fill(chunk,(short)0); }
        }
        return out.toString().trim();
    }

    private static void append(StringBuilder out,String json) throws Exception {
        String t = new JSONObject(json).optString("text","").trim();
        if (!t.isEmpty()) { if(out.length()>0)out.append(' '); out.append(t); }
    }

    void release() {
        if (closed) return;
        releaseStream(); closed=true;
        try { vad.release(); }
        finally {
            // FIFO: native model closes only after any running decode has finished.
            worker.execute(() -> {
                try { model.close(); }
                finally { shadowModel(diagnostics, false); }
            });
            worker.shutdown();
        }
    }

    private static void copyAssets(AssetManager assets,String path,File dest) throws IOException {
        String[] children=assets.list(path);
        if(children!=null && children.length>0) {
            if(!dest.isDirectory()&&!dest.mkdirs())throw new IOException("Model directory");
            for(String child:children)copyAssets(assets,path+"/"+child,new File(dest,child));
        } else {
            try(InputStream in=assets.open(path);OutputStream out=new FileOutputStream(dest)) {
                byte[] buf=new byte[65536]; int n;
                while((n=in.read(buf))!=-1)out.write(buf,0,n);
            }
        }
    }
}
