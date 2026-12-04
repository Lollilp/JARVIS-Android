package com.desmond.gptwake;

import android.content.*;
import android.content.pm.*;
import android.media.AudioManager;
import android.os.*;
import android.provider.AlarmClock;
import android.view.KeyEvent;
import java.util.*;

public final class MediaTimeControl {
    private static final String PREF="timer_control_v1", ENABLED="enabled";
    private static final Map<Integer,Long> recent=new HashMap<>();
    private MediaTimeControl(){}
    public static boolean timerEnabled(Context c){return c.getSharedPreferences(PREF,Context.MODE_PRIVATE).getBoolean(ENABLED,false);}
    public static boolean setTimerEnabled(Context c,boolean value){
        if(Looper.myLooper()!=Looper.getMainLooper()||!CommandStore.editable())return false;
        return c.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit().putBoolean(ENABLED,value).commit();
    }
    public enum Result { REQUESTED, LOCKED, PERMISSION, UNAVAILABLE, DUPLICATE, FAILED }
    private static final String LAB_PREF="media_lab_v1";
    public static boolean labEnabled(Context c){return c.getSharedPreferences(LAB_PREF,Context.MODE_PRIVATE).getBoolean("enabled",false);}
    public static boolean setLabEnabled(Context c,boolean value){
        if(Looper.myLooper()!=Looper.getMainLooper()||!CommandStore.editable())return false;
        return c.getSharedPreferences(LAB_PREF,Context.MODE_PRIVATE).edit().putBoolean("enabled",value).commit();
    }
    public static boolean musicActive(Context c){
        AudioManager am=c.getSystemService(AudioManager.class);
        return am!=null&&am.isMusicActive();
    }
    private static boolean communicating(){return AudioStateMonitor.isCommunicationMode()||AudioStateMonitor.hasRealCommunicationCapture();}
    private static boolean unlocked(Context c){
        PowerManager p=c.getSystemService(PowerManager.class);
        return p!=null&&p.isInteractive()&&!DeviceActions.locked(c);
    }
    static int mediaKey(CommandRegistry.Action a){
        switch(a){
            case MEDIA_PLAY:return KeyEvent.KEYCODE_MEDIA_PLAY;
            case MEDIA_PAUSE:return KeyEvent.KEYCODE_MEDIA_PAUSE;
            case MEDIA_NEXT:return KeyEvent.KEYCODE_MEDIA_NEXT;
            case MEDIA_PREVIOUS:return KeyEvent.KEYCODE_MEDIA_PREVIOUS;
            default:throw new IllegalArgumentException("Not media");
        }
    }
    static Result media(Context c,CommandRegistry.Action action){return dispatch(c,action,false);}
    /** Explicit user tap in the visible editor with listening stopped. */
    public static Result manualMedia(android.app.Activity activity,CommandRegistry.Action action){
        if(activity==null||Looper.myLooper()!=Looper.getMainLooper()||!activity.hasWindowFocus()
            ||!CommandStore.editable()||!labEnabled(activity))return Result.FAILED;
        return dispatch(activity,action,true);
    }
    private static boolean permitted(Context c,boolean manual){
        return manual?c instanceof android.app.Activity&&((android.app.Activity)c).hasWindowFocus()
            &&CommandStore.editable()&&labEnabled(c):WakeService.isForegroundNow();
    }
    private static Result dispatch(Context c,CommandRegistry.Action action,boolean manual){
        try{
            if(!unlocked(c))return Result.LOCKED;
            if(!permitted(c,manual)||communicating())return Result.FAILED;
            AudioManager am=c.getSystemService(AudioManager.class);
            if(am==null)return Result.UNAVAILABLE;
            int key=mediaKey(action);long now=SystemClock.uptimeMillis();
            if(!unlocked(c)||!permitted(c,manual)||communicating())return Result.FAILED;
            am.dispatchMediaKeyEvent(new KeyEvent(now,now,KeyEvent.ACTION_DOWN,key,0));
            am.dispatchMediaKeyEvent(new KeyEvent(now,SystemClock.uptimeMillis(),KeyEvent.ACTION_UP,key,0));
            L.i("MEDIA_KEY_REQUESTED action="+action.name());
            if(manual)L.i("MEDIA_LAB tap="+action.name()+" sent=true");
            return Result.REQUESTED;
        }catch(Exception e){L.i("MEDIA_KEY_FAILED");return Result.FAILED;}
    }
    static Intent timerIntent(int seconds){
        if(!TimerCatalog.validSeconds(seconds))throw new IllegalArgumentException("Duration");
        return new Intent(AlarmClock.ACTION_SET_TIMER).putExtra(AlarmClock.EXTRA_LENGTH,seconds)
            .putExtra(AlarmClock.EXTRA_SKIP_UI,false).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
    }
    static synchronized Result timer(Context c,int seconds){
        try{
            if(!unlocked(c))return Result.LOCKED;
            if(!DirectAppLaunch.hasPermission(c))return Result.PERMISSION;
            if(!timerEnabled(c)||!TimerCatalog.validSeconds(seconds)||!WakeService.isForegroundNow()||communicating())return Result.FAILED;
            long now=SystemClock.elapsedRealtime();
            recent.entrySet().removeIf(e->now-e.getValue()>=10000);
            if(recent.containsKey(seconds))return Result.DUPLICATE;
            Intent intent=timerIntent(seconds);
            PackageManager pm=c.getPackageManager();
            List<ResolveInfo> handlers=pm.queryIntentActivities(intent,PackageManager.MATCH_DEFAULT_ONLY);
            ResolveInfo preferred=pm.resolveActivity(intent,PackageManager.MATCH_DEFAULT_ONLY);
            ResolveInfo selected=null;
            for(ResolveInfo info:handlers){
                if(info.activityInfo==null||!info.activityInfo.exported||!info.activityInfo.enabled||!info.activityInfo.applicationInfo.enabled)continue;
                if(preferred!=null&&preferred.activityInfo!=null&&info.activityInfo.packageName.equals(preferred.activityInfo.packageName)&&info.activityInfo.name.equals(preferred.activityInfo.name)){selected=info;break;}
            }
            if(selected==null){
                if(handlers.size()!=1)return Result.UNAVAILABLE;
                ResolveInfo only=handlers.get(0);
                if(only.activityInfo==null||!only.activityInfo.exported||!only.activityInfo.enabled||!only.activityInfo.applicationInfo.enabled)return Result.UNAVAILABLE;
                selected=only;
            }
            intent.setComponent(new ComponentName(selected.activityInfo.packageName,selected.activityInfo.name));
            if(!unlocked(c)||!DirectAppLaunch.hasPermission(c)||!timerEnabled(c)||!WakeService.isForegroundNow()||communicating())return Result.FAILED;
            recent.put(seconds,now);
            c.startActivity(intent);
            L.i("SYSTEM_TIMER_REQUESTED");return Result.REQUESTED;
        }catch(Exception e){L.i("SYSTEM_TIMER_FAILED");return Result.FAILED;}
    }
}
