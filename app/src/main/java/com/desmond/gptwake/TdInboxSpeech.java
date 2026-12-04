package com.desmond.gptwake;

import android.app.NotificationManager;
import android.content.Context;
import android.media.*;
import android.os.SystemClock;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Concatenates fixed, prebuilt eSpeak clips. No AI or external TTS receives Telegram data. */
final class TdInboxSpeech {
    private static final int RATE=22050, MAX_BYTES=RATE*2*35;
    private final Context c;
    private final ByteArrayOutputStream audio=new ByteArrayOutputStream();
    private TdInboxSpeech(Context c){this.c=c;}
    static String key(String word){
        StringBuilder b=new StringBuilder("w");
        word.codePoints().forEach(x->b.append('_').append(Integer.toHexString(x)));return b.toString();
    }
    private boolean clip(String key)throws IOException{
        try(InputStream in=c.getAssets().open("inbox-voice/"+key+".pcm")){
            ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(b.size()+n>RATE*2*5)throw new IOException();b.write(buf,0,n);}
            byte[] data=b.toByteArray();if(data.length==0||data.length%2!=0)throw new IOException();
            if(audio.size()+data.length>MAX_BYTES-RATE*4)return false;audio.write(data);return true;
        }catch(FileNotFoundException e){return false;}
    }
    private void fixed(String k)throws IOException{if(!clip(k))throw new IOException();}
    private void number(long n)throws IOException{
        if(n<=100){fixed("n"+n);return;}
        for(char d:Long.toString(n).toCharArray())fixed("n"+d);
    }
    private void sender(String label)throws IOException{
        String s=label.toLowerCase(Locale.ROOT).trim();
        String[] words=s.split("\\s+");int used=0;
        // Common names are spoken normally; unknown names are spelled, without runtime synthesis.
        for(String word:words){
            if(used>=2){fixed("more_name");break;}
            if(word.matches("[а-яёa-z]+")&&word.length()<=12){
                if(!clip(key(word))){
                    fixed("spell");
                    for(int cp:word.codePoints().toArray())if(!clip("l"+Integer.toHexString(cp)))throw new IOException();
                }
                used++;
            }else{fixed("more_name");break;}
        }
    }
    static boolean speak(Context c,TdInbox.Snapshot s,BooleanSupplier abort){
        if(!s.active||abort.getAsBoolean()||!WakeFeedback.enabled(c))return false;
        AudioManager am=c.getSystemService(AudioManager.class);NotificationManager nm=c.getSystemService(NotificationManager.class);
        if(am==null||nm==null)return false;
        AtomicBoolean lost=new AtomicBoolean();
        BooleanSupplier blocked=()->abort.getAsBoolean()||lost.get()||am.getRingerMode()!=AudioManager.RINGER_MODE_NORMAL||
            nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL||am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)==0;
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(v->{if(v<0)lost.set(true);}).build();
        AudioTrack track=null;boolean focused=false;
        try{
            if(blocked.getAsBoolean()){TdHandsFree.voiceStatus("INBOX_AUDIO_BLOCKED");return false;}
            TdInboxSpeech a=new TdInboxSpeech(c);a.fixed("sir");
            if(!s.complete)a.fixed("partial");
            a.fixed("messages");a.number(s.total);a.fixed("chats");a.number(s.rows.size());
            int spoken=0;
            for(TdInbox.Row row:s.rows){
                if(spoken>=3||a.audio.size()>RATE*2*15)break;
                if(blocked.getAsBoolean())return false;
                TdInboxSpeech item=new TdInboxSpeech(c);
                try{item.fixed("sender");item.sender(row.name);item.fixed("messages");item.number(row.count);}
                catch(IOException tooLong){break;}
                if(a.audio.size()+item.audio.size()>RATE*2*25)break;
                item.audio.writeTo(a.audio);spoken++;
            }
            if(spoken<s.rows.size())a.fixed("more");
            byte[] pcm=a.audio.toByteArray();
            if(blocked.getAsBoolean())return false;
            focused=am.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if(!focused||blocked.getAsBoolean())return false;
            track=new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.length).setTransferMode(AudioTrack.MODE_STATIC).build();
            if(track.getState()==AudioTrack.STATE_UNINITIALIZED||blocked.getAsBoolean()){TdHandsFree.voiceStatus("INBOX_TRACK_INIT_FAIL");return false;}
            if(track.write(pcm,0,pcm.length)!=pcm.length||track.getState()!=AudioTrack.STATE_INITIALIZED||blocked.getAsBoolean()){TdHandsFree.voiceStatus("INBOX_TRACK_WRITE_FAIL");return false;}
            track.play();TdHandsFree.voiceStatus("INBOX_PLAYING");long end=SystemClock.elapsedRealtime()+pcm.length*1000L/(RATE*2)+500;
            while(!blocked.getAsBoolean()&&track.getPlaybackHeadPosition()<pcm.length/2&&SystemClock.elapsedRealtime()<end)Thread.sleep(40);
            return !blocked.getAsBoolean()&&track.getPlaybackHeadPosition()>=pcm.length/2;
        }catch(Exception|LinkageError ex){TdHandsFree.voiceStatus("INBOX_AUDIO_ERROR_"+ex.getClass().getSimpleName());return false;}
        finally{if(track!=null){try{track.stop();}catch(RuntimeException ignored){}track.release();}if(focused)am.abandonAudioFocusRequest(focus);}
    }
}
