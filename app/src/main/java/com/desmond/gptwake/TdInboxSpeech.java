package com.desmond.gptwake;

import android.app.NotificationManager;
import android.content.Context;
import android.media.*;
import android.os.SystemClock;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

import static com.desmond.gptwake.VoiceDiagnostics.*;
import static com.desmond.gptwake.VoiceDiagnostics.Event.*;

/** Selects generic prebuilt natural-voice phrases; no runtime synthesis or external TTS of Telegram data. */
final class TdInboxSpeech {
    private static final int RATE=22050, MAX_BYTES=RATE*2*35;
    private static final byte[] GAP = new byte[RATE * 2 / 10];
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
            if(audio.size()+GAP.length+data.length>MAX_BYTES-RATE*4)return false;
            if (audio.size() != 0) audio.write(GAP);
            audio.write(data);return true;
        }catch(FileNotFoundException e){return false;}
    }
    private void fixed(String k)throws IOException{if(!clip(k))throw new IOException();}
    static String countKey(long n,boolean chats){
        if(n<0)throw new IllegalArgumentException();
        return n<=100?(chats?"c":"m")+n:(chats?"chats_over":"messages_over");
    }
    static String firstNameKey(String label){
        String name = SpeechNormalization.inboxName(label);
        return name == null ? null : key(name);
    }
    private void sender(String label)throws IOException{
        String k=firstNameKey(label);
        if(k==null||!clip(k))fixed("sender_unknown");
        // Never spell or guess unknown names. The exact full title remains in the protected list.
    }
    static boolean speak(Context c, TdInbox.Snapshot s, Supplier<Event> abort, Session session){
        Operation metrics = begin(session, SOUND_INBOX);
        if (!s.active) { finish(metrics, SOUND_INTERRUPTED); return false; }
        var status = new java.util.concurrent.atomic.AtomicReference<>(TdHandsFree.voiceStatus("INBOX_REPORT"));
        Event result = SOUND_ERROR;
        try {
            result = play(c, abort, metrics, audio -> {
                audio.fixed("sir");
                if (!s.complete) audio.fixed("partial");
                if (s.total == 0) audio.fixed("zero");
                else { audio.fixed(countKey(s.total, false)); audio.fixed(countKey(s.rows.size(), true)); }
                int spoken = 0;
                for (TdInbox.Row row : s.rows) {
                    if (spoken >= 3 || audio.audio.size() > RATE * 2 * 15 || abort.get() != null) break;
                    TdInboxSpeech item = new TdInboxSpeech(c);
                    item.sender(row.name);
                    item.fixed(countKey(row.count, false));
                    if (audio.audio.size() + GAP.length + item.audio.size() > RATE * 2 * 25) break;
                    audio.audio.write(GAP);
                    item.audio.writeTo(audio.audio);
                    spoken++;
                }
                if (spoken < s.rows.size()) audio.fixed("more");
            }, () -> status.set(TdHandsFree.updateVoiceStatus(status.get(), "INBOX_PLAYING")));
            return result == SOUND_DONE;
        } finally {
            TdHandsFree.updateVoiceStatus(status.get(),
                    result == SOUND_DONE ? "INBOX_SPOKEN" : result == SOUND_INTERRUPTED
                            ? "INBOX_INTERRUPTED" : "INBOX_" + result.name());
        }
    }

    static Event arrival(Context c, java.util.function.BooleanSupplier abort, Session session) {
        return play(c, () -> abort.getAsBoolean() ? SOUND_INTERRUPTED : null,
                begin(session, SOUND_ARRIVAL_CLIP), audio -> audio.fixed("arrival"), () -> {});
    }

    @FunctionalInterface private interface Assemble { void clips(TdInboxSpeech audio) throws IOException; }

    private static Event play(Context c, Supplier<Event> abort, Operation metrics,
                              Assemble source, Runnable onPlaying) {
        Event result = SOUND_ERROR;
        try {
            result = renderAndPlay(c, abort, metrics, source, onPlaying);
            return result;
        } finally {
            finish(metrics, result);
        }
    }

    private static Event renderAndPlay(Context c, Supplier<Event> abort, Operation metrics, Assemble source,
                                       Runnable onPlaying) {
        Event blockedAtStart = abort.get();
        if (blockedAtStart != null) return blockedAtStart;
        if (!WakeFeedback.enabled(c)) return SOUND_DISABLED;
        AudioManager am = c.getSystemService(AudioManager.class);
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (am == null || nm == null) return SOUND_UNAVAILABLE;
        AtomicBoolean lost = new AtomicBoolean();
        Supplier<Event> blocked = () -> {
            Event reason = abort.get();
            if (reason != null) return reason;
            if (lost.get()) return SOUND_FOCUS_LOST;
            if (am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL ||
                    nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL ||
                    am.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0) return SOUND_SILENT;
            return null;
        };
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(v->{if(v<0)lost.set(true);}).build();
        AudioTrack track = null;
        boolean focused = false;
        try {
            Event blockedNow = blocked.get();
            if (blockedNow != null) return blockedNow;
            TdInboxSpeech audio = new TdInboxSpeech(c);
            source.clips(audio);
            byte[] pcm = audio.audio.toByteArray();
            if ((blockedNow = blocked.get()) != null) return blockedNow;
            focused = am.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!focused) return SOUND_FOCUS_DENIED;
            if ((blockedNow = blocked.get()) != null) return blockedNow;
            track = new AudioTrack.Builder().setAudioAttributes(attrs).setAudioFormat(new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(pcm.length).setTransferMode(AudioTrack.MODE_STATIC).build();
            if (track.getState() == AudioTrack.STATE_UNINITIALIZED) return SOUND_TRACK_INIT;
            if ((blockedNow = blocked.get()) != null) return blockedNow;
            if (track.write(pcm, 0, pcm.length) != pcm.length ||
                    track.getState() != AudioTrack.STATE_INITIALIZED) return SOUND_TRACK_WRITE;
            if ((blockedNow = blocked.get()) != null) return blockedNow;
            track.play();
            mark(metrics, SOUND_STARTED);
            onPlaying.run();
            long end = SystemClock.elapsedRealtime() + pcm.length * 1000L / (RATE * 2) + 500;
            while (blocked.get() == null && track.getPlaybackHeadPosition() < pcm.length / 2 &&
                    SystemClock.elapsedRealtime() < end) Thread.sleep(40);
            blockedNow = blocked.get();
            if (blockedNow != null) return blockedNow;
            return track.getPlaybackHeadPosition() >= pcm.length / 2 ? SOUND_DONE : SOUND_TIMEOUT;
        } catch (IOException error) {
            return SOUND_ASSET_ERROR;
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            return SOUND_INTERRUPTED;
        } catch (RuntimeException | LinkageError error) {
            return SOUND_ERROR;
        } finally {
            try {
                if (track != null) {
                    try { track.stop(); } catch (RuntimeException ignored) {}
                    try { track.release(); } catch (RuntimeException ignored) {}
                }
            } finally {
                if (focused) try { am.abandonAudioFocusRequest(focus); } catch (RuntimeException ignored) {}
            }
        }
    }
}
