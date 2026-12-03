package com.desmond.gptwake;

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
    private final Model model;
    private final Vad vad;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "russian-asr"));
    private final float[] window = new float[WINDOW];
    private int length;
    private long generation, pendingGeneration;
    private Future<String> pending;
    private boolean active, closed;

    static RussianWakeEngine load(Context context, AssetManager assets) throws Exception {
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
            RussianWakeEngine engine = new RussianWakeEngine(model, new Vad(assets, cfg));
            ok = true;
            L.i("RU_MODEL_READY");
            return engine;
        } finally { if (!ok) model.close(); }
    }

    private RussianWakeEngine(Model model, Vad vad) {
        this.model = model; this.vad = vad;
    }

    void newStream() {
        releaseStream();
        if (closed) throw new IllegalStateException("Russian engine closed");
        active = true;
    }

    void releaseStream() {
        active = false; generation++; length = 0;
        Arrays.fill(window, 0f);
        if (!closed) vad.reset();
    }

    String accept(float[] samples, int rate) {
        if (!active || closed) return null;
        if (rate != RATE) throw new IllegalArgumentException("Expected 16 kHz audio");
        if (pending != null && pending.isDone()) {
            String hit;
            try { hit = pending.get(); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new IllegalStateException(e); }
            catch (ExecutionException e) { throw new IllegalStateException(e.getCause()); }
            pending = null;
            if (hit != null && pendingGeneration == generation) return hit;
        }
        for (int i = 0; i < samples.length;) {
            int n = Math.min(WINDOW-length, samples.length-i);
            System.arraycopy(samples,i,window,length,n);
            i += n; length += n;
            if (length < WINDOW) continue;
            length = 0; vad.acceptWaveform(window);
            while (!vad.empty()) {
                float[] speech = vad.front().getSamples();
                vad.pop();
                // Drop overloaded or long segments rather than queue ambient audio.
                if (pending != null || speech.length < RATE/4 || speech.length >= RATE*7.9) {
                    Arrays.fill(speech,0f);
                    continue;
                }
                short[] pcm = new short[speech.length + RATE];
                for (int j=0;j<speech.length;j++)
                    pcm[RATE/4+j]=(short)Math.max(-32768,Math.min(32767,Math.round(speech[j]*32768f)));
                Arrays.fill(speech,0f);
                pendingGeneration = generation;
                pending = worker.submit(() -> {
                    try {
                        long start = System.nanoTime();
                        String free = decode(pcm,false);
                        // Run the second recognizer only for exact free-mode candidates.
                        String hit = RussianWakeGate.allowed(free)
                                ? RussianWakeGate.command(free,decode(pcm,true)) : null;
                        L.i("RU_ASR_STATS decodeMs="+(System.nanoTime()-start)/1000000+" matched="+(hit!=null));
                        return hit;
                    } finally { Arrays.fill(pcm,(short)0); }
                });
            }
        }
        return null;
    }

    private String decode(short[] pcm, boolean limited) throws Exception {
        StringBuilder out = new StringBuilder();
        try (Recognizer rec = limited ? new Recognizer(model,RATE,GRAMMAR) : new Recognizer(model,RATE)) {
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
            worker.execute(model::close);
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
