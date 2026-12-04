package com.desmond.gptwake;

import android.content.Context;
import android.content.Intent;
import android.content.ComponentName;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;
import android.net.Uri;
import java.util.*;

public final class SystemControl {
    private SystemControl(){}
    public static final class App {
        public final String packageName,label;
        App(String p,String l){packageName=p;label=l;}
    }
    private static Intent launcher(){return new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);}
    public static List<App> apps(Context c){
        Map<String,App> list=new LinkedHashMap<>();
        try{
            PackageManager pm=c.getPackageManager();
            for(ResolveInfo info:pm.queryIntentActivities(launcher(),0)){
                if(info.activityInfo==null||!info.activityInfo.exported||!info.activityInfo.enabled
                    ||!info.activityInfo.applicationInfo.enabled||info.activityInfo.packageName.equals(c.getPackageName()))continue;
                String p=info.activityInfo.packageName;
                if(p==null)continue;
                CharSequence label=info.loadLabel(pm);
                list.putIfAbsent(p,new App(p,label==null?p:label.toString()));
            }
        }catch(Exception e){L.i("SYSTEM_APP_LIST_FAILED");}
        ArrayList<App> result=new ArrayList<>(list.values());
        result.sort(Comparator.comparing(a->a.label.toLowerCase(Locale.ROOT)));
        return Collections.unmodifiableList(result);
    }
    static Intent resolve(Context c,String target){
        if(target==null||target.isEmpty()||target.equals(c.getPackageName()))return null;
        try{
            Intent request=launcher().setPackage(target);
            for(ResolveInfo info:c.getPackageManager().queryIntentActivities(request,0)){
                if(info.activityInfo!=null&&target.equals(info.activityInfo.packageName)&&info.activityInfo.exported
                    &&info.activityInfo.enabled&&info.activityInfo.applicationInfo.enabled){
                    return launcher().setComponent(new ComponentName(target,info.activityInfo.name))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                }
            }
        }catch(Exception e){L.i("SYSTEM_APP_RESOLVE_FAILED");}
        return null;
    }
    public static boolean brightnessAllowed(Context c){return Settings.System.canWrite(c);}
    public static boolean requestBrightness(Context c){
        try{c.startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,Uri.parse("package:"+c.getPackageName())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));return true;}
        catch(Exception e){return false;}
    }
    public enum Result { OK, LOCKED, PERMISSION, AUTO, FAILED }
    static int target(int before,CommandRegistry.Action action){
        int low=Math.round(255*.10f),high=Math.round(255*.90f);
        int next;
        switch(action){
            case BRIGHTNESS_UP: next=Math.min(high,before+26); if(before>=high)return before;break;
            case BRIGHTNESS_DOWN: next=Math.max(low,before-26); if(before<=low)return before;break;
            case BRIGHTNESS_LOW: next=51;break;
            case BRIGHTNESS_MEDIUM: next=128;break;
            case BRIGHTNESS_HIGH: next=204;break;
            default:throw new IllegalArgumentException("Action");
        }
        return Math.max(low,Math.min(high,next));
    }
    static Result brightness(Context c,CommandRegistry.Action action){
        if(DeviceActions.locked(c))return Result.LOCKED;
        if(!brightnessAllowed(c))return Result.PERMISSION;
        try{
            android.content.ContentResolver cr=c.getContentResolver();
            if(Settings.System.getInt(cr,Settings.System.SCREEN_BRIGHTNESS_MODE)!=Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)return Result.AUTO;
            int before=Settings.System.getInt(cr,Settings.System.SCREEN_BRIGHTNESS);
            if(before<1||before>255)return Result.FAILED;
            int desired=target(before,action);
            if(DeviceActions.locked(c))return Result.LOCKED;
            if(!brightnessAllowed(c))return Result.PERMISSION;
            if(Settings.System.getInt(cr,Settings.System.SCREEN_BRIGHTNESS_MODE)!=Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)return Result.AUTO;
            if(desired!=before&&!Settings.System.putInt(cr,Settings.System.SCREEN_BRIGHTNESS,desired))return Result.FAILED;
            return Settings.System.getInt(cr,Settings.System.SCREEN_BRIGHTNESS)==desired?Result.OK:Result.FAILED;
        }catch(Exception e){L.i("SYSTEM_BRIGHTNESS_FAILED");return Result.FAILED;}
    }
}
