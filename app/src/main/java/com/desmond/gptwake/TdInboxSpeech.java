package com.desmond.gptwake;

import android.app.NotificationManager;
import android.content.Context;
import android.media.*;
import android.os.SystemClock;
import java.io.*;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static com.desmond.gptwake.VoiceDiagnostics.*;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;

/** Selects generic prebuilt natural-voice phrases; no runtime synthesis or external TTS of Telegram data. */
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
            ByteArrayOutputStream b=new ByteArrayOutputStream();byte[] buf=new byte[4096];int n;while((n=in.read(buf))!=-1){if(b.size()+n>RATE*2*8)throw new IOException();b.write(buf,0,n);}
            byte[] data=b.toByteArray();if(data.length==0||data.length%2!=0)throw new IOException();
            if(audio.size()+data.length>MAX_BYTES-RATE*4)return false;audio.write(data);return true;
        }catch(FileNotFoundException e){return false;}
    }
    private void fixed(String k)throws IOException{if(!clip(k))throw new IOException();}
    static String countKey(long n,boolean chats){
        if(n<0)throw new IllegalArgumentException();
        return n<=100?(chats?"c":"m")+n:(chats?"chats_over":"messages_over");
    }
    static String firstNameKey(String label){
        if(label==null)return null;
        String[] words=label.toLowerCase(Locale.ROOT).trim().split("\\s+");
        if(words.length==0||!words[0].matches("[а-яё]{1,24}"))return null;
        return key(words[0]);
    }
    private void sender(String label)throws IOException{
        String k=firstNameKey(label);
        if(k==null||!clip(k))fixed("sender_unknown");
        // Never spell or guess unknown names. The exact full title remains in the protected list.
    }
    static boolean speak(Context c, TdInbox.Snapshot s, Supplier<Event> abort, Session session){
        Operation metrics = begin(session, SOUND_INBOX);
        if (!s.active) { finish(metrics, SOUND_INTERRUPTED); return false; }
        Event abortReason = abort.get();
        if (abortReason != null) { finish(metrics, abortReason); return false; }
        if (!WakeFeedback.enabled(c)) { finish(metrics, SOUND_DISABLED); return false; }
        AudioManager am=c.getSystemService(AudioManager.class);NotificationManager nm=c.getSystemService(NotificationManager.class);
        if(am==null||nm==null){finish(metrics,SOUND_UNAVAILABLE);return false;}
        AtomicBoolean lost=new AtomicBoolean();
        Supplier<Event> blocked = () -> {
            Event reason = abort.get();
            if (reason != null) return reason;
            if (lost.get()) return SOUND_FOCUS_LOST;
            if (am.getRingerMode()!=AudioManager.RINGER_MODE_NORMAL ||
                    nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL ||
                    am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)==0) return SOUND_SILENT;
            return null;
        };
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(v->{if(v<0)lost.set(true);}).build();
        AudioTrack track=null;boolean focused=false;
        TdHandsFree.VoiceStatus status = TdHandsFree.voiceStatus("INBOX_REPORT");
        String terminal = "INBOX_INTERRUPTED";
        try{
            if((abortReason=blocked.get())!=null){finish(metrics,abortReason);terminal="INBOX_AUDIO_BLOCKED";return false;}
            TdInboxSpeech a=new TdInboxSpeech(c);a.fixed("sir");
            if(!s.complete)a.fixed("partial");
            if(s.total==0){a.fixed("zero");}
            else{a.fixed(countKey(s.total,false));a.fixed(countKey(s.rows.size(),true));}
            int spoken=0;
            for(TdInbox.Row row:s.rows){
                if(spoken>=3||a.audio.size()>RATE*2*15)break;
                if((abortReason=blocked.get())!=null){finish(metrics,abortReason);return false;}
                TdInboxSpeech item=new TdInboxSpeech(c);
                try{item.sender(row.name);item.fixed(countKey(row.count,false));}
                catch(IOException tooLong){break;}
                if(a.audio.size()+item.audio.size()>RATE*2*25)break;
                item.audio.writeTo(a.audio);spoken++;
            }
            if(spoken<s.rows.size())a.fixed("more");
            byte[] pcm=a.audio.toByteArray();
            if((abortReason=blocked.get())!=null){finish(metrics,abortReason);return false;}
            focused=am.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if(!focused){finish(metrics,SOUND_FOCUS_DENIED);terminal="INBOX_FOCUS_DENIED";return false;}
            if((abortReason=blocked.get())!=null){finish(metrics,abortReason);return false;}
            track=new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(pcm.length).setTransferMode(AudioTrack.MODE_STATIC).build();
            abortReason = null;
            if(track.getState()==AudioTrack.STATE_UNINITIALIZED||(abortReason=blocked.get())!=null){
                finish(metrics,abortReason == null ? SOUND_TRACK_INIT : abortReason);
                terminal="INBOX_TRACK_INIT_FAIL";return false;
            }
            if(track.write(pcm,0,pcm.length)!=pcm.length||track.getState()!=AudioTrack.STATE_INITIALIZED||(abortReason=blocked.get())!=null){
                finish(metrics,abortReason == null ? SOUND_TRACK_WRITE : abortReason);
                terminal="INBOX_TRACK_WRITE_FAIL";return false;
            }
            track.play();mark(metrics,SOUND_STARTED);status=TdHandsFree.updateVoiceStatus(status,"INBOX_PLAYING");
            long end=SystemClock.elapsedRealtime()+pcm.length*1000L/(RATE*2)+500;
            while(blocked.get()==null&&track.getPlaybackHeadPosition()<pcm.length/2&&SystemClock.elapsedRealtime()<end)Thread.sleep(40);
            abortReason=blocked.get();
            boolean completed=abortReason==null&&track.getPlaybackHeadPosition()>=pcm.length/2;
            finish(metrics,abortReason!=null ? abortReason : completed ? SOUND_DONE : SOUND_TIMEOUT);
            terminal = completed ? "INBOX_SPOKEN" : abortReason != null ? "INBOX_INTERRUPTED" : "INBOX_TIMEOUT";
            return completed;
        }catch(Exception|LinkageError ex){
            finish(metrics,ex instanceof IOException ? SOUND_ASSET_ERROR :
                    ex instanceof InterruptedException ? SOUND_INTERRUPTED : SOUND_ERROR);
            terminal="INBOX_AUDIO_ERROR_"+ex.getClass().getSimpleName();return false;
        }
        finally{
            try {
                if(track!=null){try{track.stop();}catch(RuntimeException ignored){}track.release();}
                if(focused)am.abandonAudioFocusRequest(focus);
            } finally {
                TdHandsFree.updateVoiceStatus(status,terminal);
            }
        }
    }
}
