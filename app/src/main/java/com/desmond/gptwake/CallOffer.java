package com.desmond.gptwake;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import androidx.core.app.NotificationCompat;
import java.util.*;

/** Private, expiring one-use dialer offer. No automatic calls. */
final class CallOffer {
    private static final int ID=7332;
    private static String token,number;
    private static long deadline;
    private static PendingIntent pending;
    private CallOffer(){}
    static boolean allowed(Context c){
        PowerManager p=c.getSystemService(PowerManager.class);
        WakeController controller=WakeService.controller();
        return p!=null&&p.isInteractive()&&!DeviceActions.locked(c)&&WakeService.isForegroundNow()
            &&controller!=null&&controller.callsAllowed()&&CallTargets.enabled(c);
    }
    private static Intent resolved(Context c,String number){
        if(!CallTargets.valid(number))return null;
        Intent i=CallTargets.dialIntent(number);
        PackageManager pm=c.getPackageManager();
        ResolveInfo preferred=pm.resolveActivity(i,PackageManager.MATCH_DEFAULT_ONLY);
        List<ResolveInfo> valid=new ArrayList<>();
        for(ResolveInfo r:pm.queryIntentActivities(i,PackageManager.MATCH_DEFAULT_ONLY))
            if(r.activityInfo!=null&&r.activityInfo.exported&&r.activityInfo.enabled&&r.activityInfo.applicationInfo.enabled)valid.add(r);
        ResolveInfo selected=null;
        for(ResolveInfo r:valid)if(preferred!=null&&preferred.activityInfo!=null
            &&r.activityInfo.packageName.equals(preferred.activityInfo.packageName)&&r.activityInfo.name.equals(preferred.activityInfo.name)){selected=r;break;}
        if(selected==null&&valid.size()==1)selected=valid.get(0);
        return selected==null?null:i.setComponent(new ComponentName(selected.activityInfo.packageName,selected.activityInfo.name));
    }
    static synchronized void cancel(Context c){
        token=null;number=null;deadline=0;
        if(pending!=null){pending.cancel();pending=null;}
        try{NotificationManager nm=c.getSystemService(NotificationManager.class);if(nm!=null)nm.cancel(ID);}catch(RuntimeException ignored){}
    }
    static synchronized boolean offer(Context c,String target){
        cancel(c);
        try{
            if(!allowed(c)||resolved(c,target)==null)return false;
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            if(nm==null||!nm.areNotificationsEnabled())return false;
            if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false;
            NotificationChannel ch=new NotificationChannel("call_offer",c.getString(R.string.call_title),NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(false);ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);nm.createNotificationChannel(ch);
            if(nm.getNotificationChannel("call_offer").getImportance()==NotificationManager.IMPORTANCE_NONE||!allowed(c))return false;
            token=UUID.randomUUID().toString();number=target;deadline=SystemClock.elapsedRealtime()+60000;
            Intent i=new Intent(c,CallConfirmActivity.class).putExtra("token",token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            pending=PendingIntent.getActivity(c,ID,i,PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
            NotificationCompat.Action action=new NotificationCompat.Action.Builder(0,c.getString(R.string.call_review),pending).setAuthenticationRequired(true).build();
            nm.notify(ID,new NotificationCompat.Builder(c,"call_offer").setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(c.getString(R.string.call_title)).setContentText(c.getString(R.string.call_offer))
                .setContentIntent(pending).addAction(action).setAutoCancel(true).setSilent(true).setLocalOnly(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET).setTimeoutAfter(60000).build());
            L.i("CALL_OFFER_CREATED");return true;
        }catch(RuntimeException e){cancel(c);L.i("CALL_OFFER_FAILED");return false;}
    }
    static synchronized String inspect(Context c,String supplied){
        if(token==null||!token.equals(supplied)||SystemClock.elapsedRealtime()>=deadline||!allowed(c))return null;
        return number;
    }
    static synchronized void cancelIfCurrent(Context c,String supplied){if(token!=null&&token.equals(supplied))cancel(c);}
    static synchronized boolean dial(Activity a,String supplied){
        String n=inspect(a,supplied);
        if(n==null||!a.hasWindowFocus())return false;
        Intent i;
        try{i=resolved(a,n);}catch(RuntimeException e){return false;}
        if(i==null)return false;
        cancel(a);
        if(!allowed(a)||!a.hasWindowFocus())return false;
        try{a.startActivity(i);L.i("CALL_DIALER_REQUESTED");return true;}
        catch(RuntimeException e){L.i("CALL_DIALER_FAILED");return false;}
    }
}
