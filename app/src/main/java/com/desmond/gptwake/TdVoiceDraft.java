package com.desmond.gptwake;

import android.Manifest;
import android.app.Activity;
import android.content.pm.PackageManager;
import android.content.res.AssetManager;
import android.media.*;
import android.os.SystemClock;
import java.io.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;
import org.vosk.LibVosk;
import org.vosk.LogLevel;

/** Explicit seven-second local recording of the user's own reply. Never consumes incoming text. */
final class TdVoiceDraft {
    private static final AtomicBoolean ACTIVE=new AtomicBoolean();
    private final AtomicBoolean canceled=new AtomicBoolean();
    void cancel(){canceled.set(true);}
    static boolean running(){return ACTIVE.get();}
    private boolean allowed(Activity a){
        return !canceled.get()&&!a.isFinishing()&&a.hasWindowFocus()&&TdAuthorization.unlocked(a)&&CommandStore.editable()
            &&TdAuthorization.INSTANCE.state()==TdAuthorization.State.READY&&a.checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED;
    }
    @android.annotation.SuppressLint("MissingPermission") // checked in allowed(), immediately before opening and starting the recorder
    boolean start(Activity a,Consumer<String> result,Runnable recording){
        if(!allowed(a)||!ACTIVE.compareAndSet(false,true))return false;
        new Thread(()->{
            String text="";AudioRecord audio=null;
            boolean ownsCapture = false;
            try{
                File dir=new File(a.getFilesDir(),"td-vosk-ru-022");
                File ready=new File(dir,".ready");
                if(!ready.isFile()){copy(a.getAssets(),"ru-vosk",dir);if(!ready.createNewFile()&&!ready.isFile())throw new IOException();}
                LibVosk.setLogLevel(LogLevel.WARNINGS);
                try(Model model=new Model(dir.getAbsolutePath());Recognizer rec=new Recognizer(model,16000)){
                    if(!allowed(a))return;
                    int min=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);
                    if(min<=0)return;
                    ownsCapture = AudioProbe.claimManualCapture(this);
                    if (!ownsCapture || !allowed(a)) return;
                    audio=new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(6400,min));
                    if(audio.getState()!=AudioRecord.STATE_INITIALIZED||!allowed(a))return;
                    audio.startRecording();a.runOnUiThread(()->{if(allowed(a))recording.run();});
                    short[] buf=new short[1600];StringBuilder out=new StringBuilder();long end=SystemClock.elapsedRealtime()+7000;
                    while(allowed(a)&&SystemClock.elapsedRealtime()<end){
                        int n=audio.read(buf,0,buf.length,AudioRecord.READ_BLOCKING);
                        if(n<0)break;
                        if(n>0&&rec.acceptWaveForm(buf,n))append(out,rec.getResult());
                    }
                    java.util.Arrays.fill(buf,(short)0);
                    if(allowed(a)){append(out,rec.getFinalResult());if(out.length()<=1024)text=out.toString().trim();}
                }
            }catch(Exception|LinkageError ignored){}
            finally{
                boolean released = true;
                if (audio != null) {
                    try { audio.stop(); } catch (RuntimeException ignored) {}
                    try { audio.release(); }
                    catch (RuntimeException | LinkageError error) { released = false; }
                }
                if (ownsCapture) AudioProbe.releaseManualCapture(this, released);
                ACTIVE.set(false);final String value=text;
                a.runOnUiThread(()->result.accept(allowed(a)?value:""));
            }
        },"td-local-dictation").start();return true;
    }
    private static void append(StringBuilder out,String json)throws Exception{
        String s=new JSONObject(json).optString("text","").trim();
        if(!s.isEmpty()&&out.length()+s.length()+1<=1024){if(out.length()>0)out.append(' ');out.append(s);}
    }
    private void copy(AssetManager assets,String path,File dest)throws IOException{
        if(canceled.get())throw new IOException();
        String[] children=assets.list(path);
        if(children!=null&&children.length>0){
            if(!dest.isDirectory()&&!dest.mkdirs())throw new IOException();
            for(String child:children)copy(assets,path+"/"+child,new File(dest,child));
        }else try(InputStream in=assets.open(path);OutputStream out=new FileOutputStream(dest)){
            byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1){if(canceled.get())throw new IOException();out.write(b,0,n);}
        }
    }
}
