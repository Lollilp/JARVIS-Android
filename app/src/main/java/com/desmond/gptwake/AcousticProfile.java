package com.desmond.gptwake;

import android.content.Context;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Looper;

/** Experimental, local selection. Default capture is unchanged. */
public enum AcousticProfile {
    STANDARD, SPEECH, EFFECTS;
    private static final String PREF="acoustic_lab_v1";
    public static AcousticProfile read(Context c){
        try{return valueOf(c.getSharedPreferences(PREF,Context.MODE_PRIVATE).getString("profile","STANDARD"));}
        catch(RuntimeException e){return STANDARD;}
    }
    public static boolean save(Context c,AcousticProfile p){
        if(p==null||Looper.myLooper()!=Looper.getMainLooper()||!CommandStore.editable()||!MediaTimeControl.labEnabled(c))return false;
        return c.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit().putString("profile",p.name()).commit();
    }
    static AcousticProfile forSession(Context c){
        return MediaTimeControl.labEnabled(c)&&WakeWordStore.read(c).language==WakeLanguage.RUSSIAN?read(c):STANDARD;
    }
    int source(){
        return this==SPEECH?MediaRecorder.AudioSource.VOICE_RECOGNITION:MediaRecorder.AudioSource.MIC;
    }
    static final class Effects implements AutoCloseable {
        private AcousticEchoCanceler aec;
        private NoiseSuppressor ns;
        Effects(int session){
            boolean echo=false,noise=false;
            try{
                if(AcousticEchoCanceler.isAvailable()){
                    aec=AcousticEchoCanceler.create(session);
                    if(aec!=null){aec.setEnabled(true);echo=aec.getEnabled();}
                }
            }catch(RuntimeException e){L.i("ACOUSTIC_AEC_UNAVAILABLE");}
            try{
                if(NoiseSuppressor.isAvailable()){
                    ns=NoiseSuppressor.create(session);
                    if(ns!=null){ns.setEnabled(true);noise=ns.getEnabled();}
                }
            }catch(RuntimeException e){L.i("ACOUSTIC_NS_UNAVAILABLE");}
            L.i("ACOUSTIC_FX aec="+echo+" ns="+noise);
        }
        @Override public void close(){
            if(aec!=null)try{aec.release();}catch(RuntimeException ignored){}
            if(ns!=null)try{ns.release();}catch(RuntimeException ignored){}
        }
    }
}
