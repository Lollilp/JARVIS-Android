package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;

/** Local greeting only: approved private WAV or bundled fallback. No network TTS. */
public final class WakeFeedback {
    private static final int ID = 7317;
    private static final String CHANNEL = "wake_confirmation";
    private final Context ctx;
    WakeFeedback(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public static boolean enabled(Context c) {
        return c.getSharedPreferences("wake_feedback", Context.MODE_PRIVATE).getBoolean("sound", true);
    }
    public static void setEnabled(Context c, boolean value) {
        c.getSharedPreferences("wake_feedback", Context.MODE_PRIVATE).edit().putBoolean("sound", value).apply();
    }
    public static boolean neuralEnabled(Context c) {
        return c.getSharedPreferences("wake_feedback",Context.MODE_PRIVATE).getBoolean("neural",true);
    }
    public static void setNeuralEnabled(Context c,boolean enabled) {
        c.getSharedPreferences("wake_feedback",Context.MODE_PRIVATE).edit().putBoolean("neural",enabled).apply();
    }
    public static boolean neuralAvailable(Context c) { return NeuralSpeech.available(c); }
    public static boolean previewNeural(Context c,String text) {
        if(WakeService.isForegroundNow() || AudioProbe.isRunning())return false;
        return new WakeFeedback(c).speakNeural(text,()->WakeService.isForegroundNow()||AudioProbe.isRunning());
    }
    // A disabled/silent/aborted request is handled silently, never via a louder fallback.
    // false means rendering unavailable; callers may use the existing recorded fallback.
    boolean speakNeural(String text,BooleanSupplier abort) {
        if(!neuralEnabled(ctx))return false;
        if(!enabled(ctx)||abort.getAsBoolean())return true;
        AudioManager am=ctx.getSystemService(AudioManager.class);
        NotificationManager nm=ctx.getSystemService(NotificationManager.class);
        if(am==null||nm==null||am.getRingerMode()!=AudioManager.RINGER_MODE_NORMAL
            ||nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL
            ||am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)==0)return true;
        java.io.File wav=null;
        MediaPlayer player=null;
        boolean focused=false,started=false;
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AtomicBoolean lost=new AtomicBoolean();
        AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(change->{if(change<0)lost.set(true);}).build();
        try {
            if(!NeuralSpeech.available(ctx)) { L.i("NEURAL_UNAVAILABLE");return false; }
            wav=java.io.File.createTempFile("jarvis-neural-",".wav",ctx.getCacheDir());
            if(!NeuralSpeech.render(ctx,text,wav,abort))return abort.getAsBoolean();
            if(abort.getAsBoolean() || am.getRingerMode()!=AudioManager.RINGER_MODE_NORMAL
                ||nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL
                ||am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)==0)return true;
            focused=am.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if(!focused||lost.get()||abort.getAsBoolean())return true;
            player=new MediaPlayer();
            player.setAudioAttributes(attrs);
            try(java.io.FileInputStream in=new java.io.FileInputStream(wav)){player.setDataSource(in.getFD());}
            player.prepare();
            if(abort.getAsBoolean()||lost.get())return true;
            player.start();started=true;
            L.i("NEURAL_PLAY_STARTED voice=eugene-ru");
            long deadline=SystemClock.elapsedRealtime()+20000;
            while(!abort.getAsBoolean()&&!lost.get()&&player.isPlaying()&&SystemClock.elapsedRealtime()<deadline)Thread.sleep(40);
            L.i("NEURAL_PLAY_END");
            return true;
        } catch(InterruptedException e){Thread.currentThread().interrupt();return true;}
        catch(Exception e){L.i("NEURAL_PLAY_ERROR "+e.getClass().getSimpleName());return started||abort.getAsBoolean();}
        finally{
            if(player!=null)player.release();
            if(focused)am.abandonAudioFocusRequest(focus);
            if(wav!=null && !wav.delete()) L.i("NEURAL_CACHE_CLEANUP_FAILED");
        }
    }
    boolean locked() {
        KeyguardManager kg = ctx.getSystemService(KeyguardManager.class);
        return kg == null || kg.isKeyguardLocked() || kg.isDeviceLocked();
    }
    private Intent voiceIntent() {
        return new Intent(Intent.ACTION_VIEW, Uri.parse("https://chat.com/?mode=voice"))
                .setPackage("com.openai.chatgpt").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
    void cancelNotification() {
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm != null) nm.cancel(ID);
            PendingIntent old = PendingIntent.getActivity(ctx, ID, voiceIntent(),
                    PendingIntent.FLAG_NO_CREATE | PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
            if (old != null) old.cancel();
        } catch (Exception e) { L.e("WAKE_NOTIFICATION_CANCEL_FAIL", e); }
    }
    void notifyLocked() {
        try {
            cancelNotification();
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm == null || !nm.areNotificationsEnabled()) return;
            if (android.os.Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            NotificationChannel channel = new NotificationChannel(CHANNEL,
                    ctx.getString(R.string.wake_feedback_channel), NotificationManager.IMPORTANCE_LOW);
            channel.setShowBadge(false);
            nm.createNotificationChannel(channel);
            PendingIntent open = PendingIntent.getActivity(ctx, ID, voiceIntent(),
                    PendingIntent.FLAG_CANCEL_CURRENT | PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
            NotificationCompat.Action action = new NotificationCompat.Action.Builder(
                    0, ctx.getString(R.string.wake_feedback_open), open).setAuthenticationRequired(true).build();
            nm.notify(ID, new NotificationCompat.Builder(ctx, CHANNEL)
                    .setSmallIcon(R.drawable.ic_mic)
                    .setContentTitle(ctx.getString(R.string.wake_feedback_title))
                    .setContentText(ctx.getString(R.string.wake_feedback_body))
                    .setContentIntent(open).addAction(action).setAutoCancel(true)
                    .setTimeoutAfter(60000).setLocalOnly(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .setOnlyAlertOnce(true).setSilent(true).build());
            L.i("WAKE_LOCKED_NOTIFICATION_POSTED");
        } catch (Exception e) { L.e("WAKE_NOTIFICATION_FAIL", e); }
    }
    void reportLocal(String report) {
        try {
            NotificationManager nm = ctx.getSystemService(NotificationManager.class);
            if (nm == null || !nm.areNotificationsEnabled()) return;
            if (android.os.Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return;
            NotificationChannel ch=new NotificationChannel("local_report",ctx.getString(R.string.local_title),NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            nm.notify(7318,new NotificationCompat.Builder(ctx,"local_report")
                    .setSmallIcon(R.drawable.ic_mic).setContentTitle(ctx.getString(R.string.local_title))
                    .setContentText(report).setStyle(new NotificationCompat.BigTextStyle().bigText(report))
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setLocalOnly(true)
                    .setAutoCancel(true).setSilent(true).setTimeoutAfter(120000).build());
        } catch(Exception e) { L.e("LOCAL_REPORT_FAIL",e); }
    }
    /** System activities only via a user-confirmed notification; never bypass keyguard. */
    boolean offerActivity(boolean camera) {
        try {
            NotificationManager nm=ctx.getSystemService(NotificationManager.class);
            if(nm==null || !nm.areNotificationsEnabled()) return false;
            if(android.os.Build.VERSION.SDK_INT>=33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED) return false;
            NotificationChannel ch=new NotificationChannel("local_report",ctx.getString(R.string.local_title),NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
            cancelLocalReport();
            Intent target=new Intent(camera?android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA:android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent open=PendingIntent.getActivity(ctx,camera?7320:7321,target,PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
            NotificationCompat.Action action=new NotificationCompat.Action.Builder(0,ctx.getString(R.string.device_open),open).setAuthenticationRequired(true).build();
            nm.notify(7318,new NotificationCompat.Builder(ctx,"local_report")
                .setSmallIcon(R.drawable.ic_mic).setContentTitle(ctx.getString(R.string.local_title))
                .setContentText(ctx.getString(camera?R.string.device_camera_offer:R.string.device_settings_offer))
                .setContentIntent(open).addAction(action).setAutoCancel(true).setSilent(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setLocalOnly(true).setTimeoutAfter(60000).build());
            return true;
        } catch(Exception e) { L.e("DEVICE_ACTIVITY_OFFER_FAIL",e); return false; }
    }
    void cancelLocalReport() {
        AppOffer.cancel(ctx);
        try {
            NotificationManager nm=ctx.getSystemService(NotificationManager.class);
            if(nm!=null) nm.cancel(7318);
            for(boolean camera:new boolean[]{true,false}) {
                Intent target=new Intent(camera?android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA:android.provider.Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                PendingIntent pi=PendingIntent.getActivity(ctx,camera?7320:7321,target,PendingIntent.FLAG_NO_CREATE|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
                if(pi!=null)pi.cancel();
            }
        } catch(Exception e) { L.e("LOCAL_REPORT_CANCEL_FAIL",e); }
    }
    /** Two pre-rendered neural voice segments, selected using one local clock snapshot. */
    void playTime(int hour,int minute,BooleanSupplier abort) {
        if(!enabled(ctx) || abort.getAsBoolean())return;
        if(speakNeural(RussianSpeechText.time(hour,minute),abort))return;
        AudioManager am=ctx.getSystemService(AudioManager.class);
        NotificationManager nm=ctx.getSystemService(NotificationManager.class);
        if(am==null || nm==null || am.getRingerMode()!=AudioManager.RINGER_MODE_NORMAL
            || nm.getCurrentInterruptionFilter()!=NotificationManager.INTERRUPTION_FILTER_ALL
            || am.getStreamVolume(AudioManager.STREAM_NOTIFICATION)==0)return;
        AudioAttributes attrs=new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AtomicBoolean lost=new AtomicBoolean();
        AudioFocusRequest focus=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(attrs).setOnAudioFocusChangeListener(change->{if(change<0)lost.set(true);}).build();
        boolean focused=false;
        try {
            focused=am.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if(!focused)return;
            long deadline=SystemClock.elapsedRealtime()+10000;
            for(int id:new int[]{ClockClips.HOURS[hour],ClockClips.MINUTES[minute]}) {
                if(abort.getAsBoolean() || lost.get() || SystemClock.elapsedRealtime()>=deadline)break;
                MediaPlayer p=MediaPlayer.create(ctx,id,attrs,0);
                if(p==null)break;
                try {
                    p.start();
                    while(!abort.getAsBoolean() && !lost.get() && p.isPlaying() && SystemClock.elapsedRealtime()<deadline)Thread.sleep(40);
                } finally {p.release();}
            }
        } catch(InterruptedException e){Thread.currentThread().interrupt();}
        catch(Exception e){L.e("CLOCK_PLAY_FAIL",e);}
        finally {if(focused)am.abandonAudioFocusRequest(focus);}
    }
    /** Runs on the existing serialized state worker with the microphone already released.
     * A bounded playback interval avoids delaying launch indefinitely. */
    void play(BooleanSupplier abort) { play(LocalVoicePack.GREETING, abort); }
    void play(String clip, BooleanSupplier abort) {
        if (!enabled(ctx) || abort.getAsBoolean()) return;
        AudioManager am = ctx.getSystemService(AudioManager.class);
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (am == null || nm == null || am.getRingerMode() != AudioManager.RINGER_MODE_NORMAL
                || nm.getCurrentInterruptionFilter() != NotificationManager.INTERRUPTION_FILTER_ALL
                || am.getStreamVolume(AudioManager.STREAM_NOTIFICATION) == 0) {
            L.i("WAKE_SOUND_SKIPPED_SILENT"); return;
        }
        AudioAttributes attrs = new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
        AtomicBoolean lost = new AtomicBoolean();
        AudioFocusRequest focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener(change -> {
                    if (change < 0) lost.set(true);
                }).build();
        MediaPlayer player = null;
        boolean focused = false;
        try {
            focused = am.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
            if (!focused || abort.getAsBoolean()) return;
            if (LocalVoicePack.available(ctx,clip)) {
                try (java.io.FileInputStream in = new java.io.FileInputStream(LocalVoicePack.file(ctx,clip))) {
                    player = new MediaPlayer();
                    player.setAudioAttributes(attrs);
                    player.setDataSource(in.getFD());
                    player.prepare();
                    L.i("WAKE_SOUND_SOURCE original clip="+clip);
                } catch (Exception error) {
                    if (player != null) player.release();
                    player = null;
                    L.e("WAKE_ORIGINAL_LOAD_FAIL", error);
                }
            }
            if (player == null && LocalVoicePack.GREETING.equals(clip)) {
                player = MediaPlayer.create(ctx, R.raw.jarvis_greeting, attrs, 0);
                L.i("WAKE_SOUND_SOURCE fallback");
            }
            if (player == null) { L.i("WAKE_SOUND_UNAVAILABLE"); return; }
            player.start();
            L.i("WAKE_SOUND_STARTED");
            long deadline = SystemClock.elapsedRealtime() + 3500;
            while (!abort.getAsBoolean() && !lost.get() && player.isPlaying()
                    && SystemClock.elapsedRealtime() < deadline) Thread.sleep(40);
            L.i("WAKE_SOUND_FINISHED");
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        catch (Exception e) { L.e("WAKE_SOUND_FAIL", e); }
        finally {
            if (player != null) player.release();
            if (focused) am.abandonAudioFocusRequest(focus);
        }
    }
}
