package com.desmond.gptwake;

import android.app.NotificationManager;
import android.content.Context;
import android.media.*;
import android.os.*;
import android.speech.tts.*;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import java.util.function.BooleanSupplier;

/** Direct offline speech; no temporary WAV or transcript file. */
final class TelegramSpeech {
    private TelegramSpeech(){}
    static boolean speak(Context c,String text,BooleanSupplier abort){
        if(text==null||text.isEmpty()||text.length()>2200||abort.getAsBoolean()
            ||!WakeFeedback.enabled(c)||!WakeFeedback.neuralEnabled(c)||!NeuralSpeech.available(c))return false;
        AudioManager am=c.getSystemService(AudioManager.class);
        NotificationManager nm=c.getSystemService(NotificationManager.class);
        if(am==null||nm==null)return false;
        BooleanSupplier blocked=()->abort.getAsBoolean()||am.getRingerMode()!=AudioManager.RINGER_MODE_NORMAL||
            nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL||
            am.getStreamVolume(AudioManager.STREAM_MUSIC)==0;
        if(blocked.getAsBoolean())return false;
        TextToSpeech tts=null;boolean focused=false;
        AtomicBoolean lost=new AtomicBoolean();
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(v->{if(v<0)lost.set(true);}).build();
        try{
            CountDownLatch init=new CountDownLatch(1),done=new CountDownLatch(1);
            AtomicInteger status=new AtomicInteger(TextToSpeech.ERROR);
            AtomicBoolean success=new AtomicBoolean();
            tts=new TextToSpeech(c.getApplicationContext(),v->{status.set(v);init.countDown();},NeuralSpeech.ENGINE);
            if(!await(init,8000,blocked)||status.get()!=TextToSpeech.SUCCESS)return false;
            Set<Voice> voices=tts.getVoices(); Voice chosen=null;
            if(voices!=null)for(Voice v:voices)if(NeuralSpeech.VOICE.equals(v.getName())&&"ru".equals(v.getLocale().getLanguage())&&!v.isNetworkConnectionRequired()){chosen=v;break;}
            if(chosen==null||tts.setVoice(chosen)!=TextToSpeech.SUCCESS)return false;
            Voice actual=tts.getVoice();
            if(actual==null||!NeuralSpeech.VOICE.equals(actual.getName())||actual.isNetworkConnectionRequired())return false;
            if(tts.setAudioAttributes(attrs)!=TextToSpeech.SUCCESS)return false;
            String id=UUID.randomUUID().toString();
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener(){
                @Override public void onStart(String uid){}
                @Override public void onDone(String uid){if(id.equals(uid)){success.set(true);done.countDown();}}
                @Override public void onError(String uid){if(id.equals(uid))done.countDown();}
                @Override public void onStop(String uid,boolean interrupted){if(id.equals(uid))done.countDown();}
            });
            if(blocked.getAsBoolean())return false;
            focused=am.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if(!focused||lost.get()||blocked.getAsBoolean())return false;
            if(tts.speak(text,TextToSpeech.QUEUE_FLUSH,new Bundle(),id)!=TextToSpeech.SUCCESS)return false;
            return await(done,45000,()->blocked.getAsBoolean()||lost.get())&&success.get();
        }catch(InterruptedException e){Thread.currentThread().interrupt();return false;}
        catch(RuntimeException e){return false;}
        finally{
            if(tts!=null){try{tts.stop();}catch(RuntimeException ignored){}try{tts.shutdown();}catch(RuntimeException ignored){}}
            if(focused)am.abandonAudioFocusRequest(focus);
        }
    }
    private static boolean await(CountDownLatch l,long ms,BooleanSupplier abort)throws InterruptedException{
        long end=SystemClock.elapsedRealtime()+ms;
        while(!abort.getAsBoolean()&&SystemClock.elapsedRealtime()<end)
            if(l.await(50,TimeUnit.MILLISECONDS))return !abort.getAsBoolean();
        return false;
    }
}
