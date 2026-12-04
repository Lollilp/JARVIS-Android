package com.desmond.gptwake;

import android.content.Context;
import android.content.Intent;
import android.os.PowerManager;
import android.os.Looper;
import android.provider.Settings;

/** Only owner-selected launcher targets, never arbitrary intents. Local opt-in, not exported. */
public final class DirectAppLaunch {
    private DirectAppLaunch(){}
    private static final String PREF="direct_app_launch_v1", KEY="enabled";
    public static boolean enabled(Context c){
        return c.getSharedPreferences(PREF,Context.MODE_PRIVATE).getBoolean(KEY,false);
    }
    public static boolean setEnabled(Context c,boolean value){
        if(Looper.myLooper()!=Looper.getMainLooper()||!CommandStore.editable())return false;
        AppOffer.cancel(c);
        return c.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit().putBoolean(KEY,value).commit();
    }
    public static boolean hasPermission(Context c){return Settings.canDrawOverlays(c);}
    public enum Result { REQUESTED, LOCKED, PERMISSION, UNAVAILABLE, FAILED }
    static boolean allowed(boolean optedIn,boolean unlocked,boolean interactive,boolean permission,boolean running,boolean communicating){
        return optedIn&&unlocked&&interactive&&permission&&running&&!communicating;
    }
    static Result request(Context c,String target){
        AppOffer.cancel(c);
        try{
            PowerManager power=c.getSystemService(PowerManager.class);
            if(DeviceActions.locked(c)||power==null||!power.isInteractive())return Result.LOCKED;
            if(!hasPermission(c))return Result.PERMISSION;
            if(!enabled(c)||!WakeService.isForegroundNow()||AudioStateMonitor.isCommunicationMode()||AudioStateMonitor.hasRealCommunicationCapture())return Result.FAILED;
            Intent intent=SystemControl.resolve(c,target);
            if(intent==null)return Result.UNAVAILABLE;
            if(!allowed(enabled(c),!DeviceActions.locked(c),power.isInteractive(),hasPermission(c),WakeService.isForegroundNow(),
                    AudioStateMonitor.isCommunicationMode()||AudioStateMonitor.hasRealCommunicationCapture()))return Result.FAILED;
            c.startActivity(intent);
            // startActivity returning is not proof that the target became visible.
            L.i("SYSTEM_APP_DIRECT_REQUESTED");
            return Result.REQUESTED;
        }catch(Exception e){L.i("SYSTEM_APP_DIRECT_FAILED");return Result.FAILED;}
    }
}
