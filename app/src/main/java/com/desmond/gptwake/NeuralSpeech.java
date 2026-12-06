package com.desmond.gptwake;

import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.os.Bundle;
import android.os.SystemClock;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import java.io.File;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static com.desmond.gptwake.VoiceDiagnostics.Event.*;
import static com.desmond.gptwake.VoiceDiagnostics.finish;

/** Explicit local engine and voice. Only renders to a short-lived private cache file.
 * Must be called on a worker. No transcript or rendered speech is retained intentionally. */
final class NeuralSpeech {
    static final String ENGINE = "ru.kost.ruvoice";
    static final String VOICE = "eugene-ru";
    static final int MAX_CHARS = 240;
    private NeuralSpeech() {}

    static boolean available(Context c) {
        try {
            PackageManager pm=c.getPackageManager();
            return pm.getApplicationInfo(ENGINE,0).enabled
                    && pm.checkPermission(android.Manifest.permission.INTERNET,ENGINE)
                    != PackageManager.PERMISSION_GRANTED;
        } catch(Exception e) { return false; }
    }

    private static boolean await(CountDownLatch latch,long deadline,BooleanSupplier abort)
            throws InterruptedException {
        while(!abort.getAsBoolean() && SystemClock.elapsedRealtime()<deadline) {
            if(latch.await(50,TimeUnit.MILLISECONDS))return !abort.getAsBoolean();
        }
        return false;
    }

    static boolean render(Context c,String text,File output,BooleanSupplier abort,VoiceDiagnostics.Operation metrics) {
        if(!available(c) || !validText(text) || abort.getAsBoolean())return false;
        TextToSpeech tts=null;
        long start=SystemClock.elapsedRealtime();
        long deadline=start+14000;
        try {
            CountDownLatch initialized=new CountDownLatch(1);
            AtomicInteger status=new AtomicInteger(TextToSpeech.ERROR);
            tts=new TextToSpeech(c.getApplicationContext(),value->{
                status.set(value);initialized.countDown();
            },ENGINE);
            if(!await(initialized,deadline,abort)||status.get()!=TextToSpeech.SUCCESS){
                finish(metrics, SystemClock.elapsedRealtime() >= deadline ? SOUND_RENDER_TIMEOUT : SOUND_RENDER_ERROR);
                return false;
            }
            Set<Voice> voices=tts.getVoices();
            Voice chosen=null;
            if(voices!=null) for(Voice v:voices) {
                if(VOICE.equals(v.getName()) && "ru".equals(v.getLocale().getLanguage())
                        && !v.isNetworkConnectionRequired()) { chosen=v;break; }
            }
            if(chosen==null||tts.setVoice(chosen)!=TextToSpeech.SUCCESS)return false;
            Voice actual=tts.getVoice();
            if(actual==null || !VOICE.equals(actual.getName()) || actual.isNetworkConnectionRequired())return false;
            if(tts.setSpeechRate(1f)!=TextToSpeech.SUCCESS||tts.setPitch(1f)!=TextToSpeech.SUCCESS)return false;
            tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            String id=UUID.randomUUID().toString();
            CountDownLatch done=new CountDownLatch(1);
            AtomicBoolean success=new AtomicBoolean();
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                @Override public void onStart(String uid){}
                @Override public void onDone(String uid){if(id.equals(uid)){success.set(true);done.countDown();}}
                @Override public void onError(String uid){if(id.equals(uid))done.countDown();}
                @Override public void onStop(String uid,boolean interrupted){if(id.equals(uid))done.countDown();}
            });
            if(abort.getAsBoolean())return false;
            if(tts.synthesizeToFile(text,new Bundle(),output,id)!=TextToSpeech.SUCCESS)return false;
            boolean ok=await(done,deadline,abort)&&success.get()&&output.length()>44&&output.length()<8_000_000;
            if (ok && metrics != null) metrics.event(SOUND_RENDERED, SystemClock.elapsedRealtime() - start);
            else if (SystemClock.elapsedRealtime() >= deadline) finish(metrics, SOUND_RENDER_TIMEOUT);
            L.i("NEURAL_RENDER ok="+ok+" elapsedMs="+(SystemClock.elapsedRealtime()-start));
            return ok;
        } catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
        catch(Exception e){L.i("NEURAL_RENDER_ERROR "+e.getClass().getSimpleName());return false;}
        finally {if(tts!=null){try{tts.stop();}catch(Exception ignored){}try{tts.shutdown();}catch(Exception ignored){}}}
    }

    static boolean validText(String text) {
        return text!=null && !text.trim().isEmpty() && text.length()<=MAX_CHARS;
    }
}
