package com.desmond.gptwake;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;
import androidx.core.app.NotificationCompat;
import java.util.UUID;

/** One pending offer, in memory only. Process death invalidates it. */
final class AppOffer {
    private static final int ID=7330;
    private static String token,target;
    private static long deadline;
    private static PendingIntent pending;
    private AppOffer(){}
    static synchronized void cancel(Context c){
        token=null;target=null;deadline=0;
        if(pending!=null){pending.cancel();pending=null;}
        try{NotificationManager nm=c.getSystemService(NotificationManager.class);if(nm!=null)nm.cancel(ID);}catch(Exception ignored){}
    }
    static synchronized boolean offer(Context c,String p){
        cancel(c);
        try{
            if(!WakeService.isForegroundNow()||SystemControl.resolve(c,p)==null)return false;
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            if(nm==null||!nm.areNotificationsEnabled())return false;
            if(android.os.Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)return false;
            NotificationChannel ch=new NotificationChannel("app_offer",c.getString(R.string.system_app_title),NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);nm.createNotificationChannel(ch);
            if(nm.getNotificationChannel("app_offer").getImportance()==NotificationManager.IMPORTANCE_NONE)return false;
            token=UUID.randomUUID().toString();target=p;deadline=SystemClock.elapsedRealtime()+60000;
            Intent intent=new Intent(c,AppConfirmActivity.class).putExtra("token",token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            pending=PendingIntent.getActivity(c,ID,intent,PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
            NotificationCompat.Action action=new NotificationCompat.Action.Builder(0,c.getString(R.string.device_open),pending).setAuthenticationRequired(true).build();
            nm.notify(ID,new NotificationCompat.Builder(c,"app_offer").setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(c.getString(R.string.system_app_title)).setContentText(c.getString(R.string.system_app_offer))
                .setContentIntent(pending).addAction(action).setAutoCancel(true).setSilent(true).setLocalOnly(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setTimeoutAfter(60000).build());
            return true;
        }catch(Exception e){cancel(c);L.i("SYSTEM_APP_OFFER_FAILED");return false;}
    }
    static synchronized String inspect(Context c,String supplied){
        if(AudioStateMonitor.isCommunicationMode()||AudioStateMonitor.hasRealCommunicationCapture()||!WakeService.isForegroundNow()||token==null||!token.equals(supplied)||SystemClock.elapsedRealtime()>=deadline||DeviceActions.locked(c))return null;
        return SystemControl.resolve(c,target)==null?null:target;
    }
    static synchronized boolean launch(Activity a,String supplied){
        String p=inspect(a,supplied);
        if(p==null)return false;
        Intent intent=SystemControl.resolve(a,p);
        cancel(a);
        if(intent==null||DeviceActions.locked(a)||!WakeService.isForegroundNow())return false;
        try{a.startActivity(intent);L.i("SYSTEM_APP_LAUNCH_REQUESTED");return true;}
        catch(Exception e){L.i("SYSTEM_APP_LAUNCH_FAILED");return false;}
    }
}
