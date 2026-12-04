package com.desmond.gptwake;
import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import androidx.core.app.NotificationCompat;
import java.util.*;

/** Private, expiring one-use Telegram chat offer. No automatic sends. */
final class TelegramOffer {
    private static final int ID=7333;
    private static String token,target;
    private static long deadline;
    private static PendingIntent pending;
    private static TelegramInbox.Message inbox;
    private static final Handler expiry=new Handler(Looper.getMainLooper());
    private static Runnable expiryTask;
    static synchronized boolean hasOffer(){return token!=null&&SystemClock.elapsedRealtime()<deadline;}
    static synchronized void cancelInbox(Context c){if(inbox!=null)cancel(c);}
    static synchronized void invalidateInbox(Context c){if(inbox!=null&&!TelegramInbox.current(c,inbox))cancel(c);}
    static synchronized TelegramInbox.Message replyMessage(Context c,String supplied){return inspect(c,supplied)!=null&&inbox!=null?TelegramInbox.resolve(c,inbox):null;}
    // The capture thread reads only this opaque identifier. Text never becomes a wake token.
    private static volatile String captureId;
    private static String dictationId,dictationText;
    private static long dictationDeadline;
    private static boolean dictationDone;
    static String captureId(){return captureId;}
    static synchronized String armDictation(Activity a,String supplied){
        WakeController ctl=WakeService.controller();
        if(inspect(a,supplied)==null||!a.hasWindowFocus()||ctl==null||
            ctl.state()!=WakeController.State.KWS_LISTENING||
            WakeWordStore.read(a).language!=WakeLanguage.RUSSIAN)return null;
        clearDictation();
        dictationId=UUID.randomUUID().toString();
        dictationDeadline=Math.min(deadline,SystemClock.elapsedRealtime()+12000);
        captureId=dictationId;
        return dictationId;
    }
    static synchronized void completeDictation(String id,String text){
        if(id==null||!id.equals(dictationId)||dictationDone)return;
        if(SystemClock.elapsedRealtime()>=dictationDeadline){clearDictation();return;}
        dictationText=text==null?"":text.trim();
        if(dictationText.length()>TelegramTargets.MAX_DRAFT)dictationText="";
        dictationDone=true;captureId=null;
    }
    // null means waiting, empty means expired/cancelled/no speech.
    static synchronized String takeDictation(Activity a,String supplied,String id){
        if(id==null||!id.equals(dictationId))return "";
        if(inspect(a,supplied)==null||!a.hasWindowFocus()||
            SystemClock.elapsedRealtime()>=dictationDeadline){clearDictation();return "";}
        if(!dictationDone)return null;
        String text=dictationText;clearDictation();return text;
    }
    static synchronized void cancelDictation(String id){if(id!=null&&id.equals(dictationId))clearDictation();}
    private static void clearDictation(){
        captureId=null;dictationId=null;dictationText=null;dictationDeadline=0;dictationDone=false;
    }
    private TelegramOffer(){}
    static boolean allowed(Context c){
        PowerManager p=c.getSystemService(PowerManager.class);
        WakeController controller=WakeService.controller();
        return p!=null&&p.isInteractive()&&!DeviceActions.locked(c)&&WakeService.isForegroundNow()
            &&controller!=null&&controller.callsAllowed()&&TelegramTargets.enabled(c);
    }
    private static Intent resolved(Context c,String target,String draft){
        if(!TelegramTargets.valid(target))return null;
        PackageManager pm=c.getPackageManager();
        for(String pkg:TelegramTargets.PACKAGES){
            Intent i=TelegramTargets.chatIntent(target,draft,pkg);
            ResolveInfo r=pm.resolveActivity(i,PackageManager.MATCH_DEFAULT_ONLY);
            if(r!=null&&r.activityInfo!=null&&pkg.equals(r.activityInfo.packageName)&&
                r.activityInfo.exported&&r.activityInfo.enabled&&r.activityInfo.applicationInfo.enabled)
                return i.setComponent(new ComponentName(pkg,r.activityInfo.name));
        }
        return null;
    }
    static synchronized void cancel(Context c){
        if(expiryTask!=null){expiry.removeCallbacks(expiryTask);expiryTask=null;}
        clearDictation();token=null;target=null;inbox=null;deadline=0;
        if(pending!=null){pending.cancel();pending=null;}
        try{NotificationManager nm=c.getSystemService(NotificationManager.class);if(nm!=null)nm.cancel(ID);}catch(RuntimeException ignored){}
    }
    static synchronized boolean offer(Context c,String target){
        cancel(c);
        return publish(c,target,null);
    }
    static synchronized boolean offerReply(Context c,TelegramInbox.Message m){
        cancel(c);
        if(m==null||!m.replyable||!TelegramInbox.current(c,m))return false;
        return publish(c,"",m.reference());
    }
    private static boolean publish(Context c,String target,TelegramInbox.Message message){
        try{
            if(message==null?(!allowed(c)||resolved(c,target,"")==null):!TelegramInbox.current(c,message))return false;
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            if(nm==null||!nm.areNotificationsEnabled())return false;
            if(Build.VERSION.SDK_INT>=33&&c.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED)return false;
            NotificationChannel ch=new NotificationChannel("telegram_offer",c.getString(R.string.telegram_title),NotificationManager.IMPORTANCE_DEFAULT);
            ch.setShowBadge(false);ch.setLockscreenVisibility(Notification.VISIBILITY_SECRET);nm.createNotificationChannel(ch);
            if(nm.getNotificationChannel("telegram_offer").getImportance()==NotificationManager.IMPORTANCE_NONE||(message==null?!allowed(c):!TelegramInbox.current(c,message)))return false;
            token=UUID.randomUUID().toString();TelegramOffer.target=target;inbox=message;deadline=SystemClock.elapsedRealtime()+60000;
            final String issued=token;
            Context app=c.getApplicationContext();
            expiryTask=()->cancelIfCurrent(app,issued);
            expiry.postDelayed(expiryTask,60000);
            Intent i=new Intent(c,TelegramConfirmActivity.class).putExtra("token",token).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            pending=PendingIntent.getActivity(c,ID,i,PendingIntent.FLAG_CANCEL_CURRENT|PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_ONE_SHOT);
            NotificationCompat.Action action=new NotificationCompat.Action.Builder(0,c.getString(R.string.telegram_review),pending).setAuthenticationRequired(true).build();
            nm.notify(ID,new NotificationCompat.Builder(c,"telegram_offer").setSmallIcon(R.drawable.ic_mic)
                .setContentTitle(c.getString(R.string.telegram_title)).setContentText(c.getString(R.string.telegram_offer))
                .setContentIntent(pending).addAction(action).setAutoCancel(true).setSilent(true).setLocalOnly(true)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET).setTimeoutAfter(60000).build());
            L.i("TELEGRAM_OFFER_CREATED");return true;
        }catch(RuntimeException e){cancel(c);L.i("TELEGRAM_OFFER_FAILED");return false;}
    }
    static synchronized String inspect(Context c,String supplied){
        if(token==null||!token.equals(supplied))return null;
        if(SystemClock.elapsedRealtime()>=deadline||(inbox==null?!allowed(c):!TelegramInbox.current(c,inbox))){cancel(c);return null;}
        if(inbox!=null)return "";
        return target;
    }
    static synchronized void cancelIfCurrent(Context c,String supplied){if(token!=null&&token.equals(supplied))cancel(c);}
    static synchronized boolean open(Activity a,String supplied,String draft){
        String n=inspect(a,supplied);
        if(n==null||!a.hasWindowFocus())return false;
        if(inbox!=null){
            TelegramInbox.Message m=inbox;
            cancel(a);
            return TelegramInbox.send(a,m,draft);
        }
        Intent i;
        try{i=resolved(a,n,draft);}catch(RuntimeException e){return false;}
        if(i==null)return false;
        cancel(a);
        if(!allowed(a)||!a.hasWindowFocus())return false;
        try{a.startActivity(i);L.i("TELEGRAM_CHAT_REQUESTED");return true;}
        catch(RuntimeException e){L.i("TELEGRAM_CHAT_FAILED");return false;}
    }
}
