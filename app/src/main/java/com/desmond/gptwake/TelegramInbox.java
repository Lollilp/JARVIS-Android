package com.desmond.gptwake;

import android.app.Notification;
import android.app.NotificationManager;
import android.app.PendingIntent;
import androidx.core.app.Person;
import androidx.core.app.NotificationCompat;
import android.app.RemoteInput;
import android.content.*;
import android.os.*;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import java.util.List;

/** Only a short-lived identifier is retained; no message database or network. */
public final class TelegramInbox {
    private static final long TTL=120000L;
    private static final String PREF="telegram_inbox_v2";
    private static String key;
    private static long posted,deadline;
    private TelegramInbox(){}
    public static boolean enabled(Context c){return c.getSharedPreferences(PREF,0).getBoolean("enabled",false);}
    public static boolean announce(Context c){return c.getSharedPreferences(PREF,0).getBoolean("announce",false);}
    public static boolean setEnabled(Context c,boolean value){
        if(value&&!CommandStore.editable())return false;
        boolean ok=c.getSharedPreferences(PREF,0).edit().putBoolean("enabled",value).commit();
        if(!value){clear();TelegramOffer.cancelInbox(c);}
        return ok;
    }
    public static boolean setAnnounce(Context c,boolean value){
        if(value&&!CommandStore.editable())return false;
        return c.getSharedPreferences(PREF,0).edit().putBoolean("announce",value).commit();
    }
    public static boolean access(Context c){
        try{
            NotificationManager nm=c.getSystemService(NotificationManager.class);
            return nm!=null&&nm.isNotificationListenerAccessGranted(new ComponentName(c,TelegramNotificationListener.class));
        }catch(RuntimeException e){return false;}
    }
    public static void openSettings(Context c){
        c.startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }
    static boolean allowed(Context c){
        PowerManager pm=c.getSystemService(PowerManager.class);
        WakeController ctl=WakeService.controller();
        return enabled(c)&&access(c)&&pm!=null&&pm.isInteractive()&&!DeviceActions.locked(c)
            &&WakeService.isForegroundNow()&&ctl!=null&&ctl.callsAllowed();
    }
    static boolean telegram(String pkg){
        return "org.telegram.messenger".equals(pkg)||"org.telegram.messenger.web".equals(pkg);
    }
    static boolean eligible(StatusBarNotification s){
        if(s==null||!telegram(s.getPackageName())||!android.os.Process.myUserHandle().equals(s.getUser()))return false;
        Notification n=s.getNotification();
        return n!=null&&!s.isOngoing()&&(n.flags&Notification.FLAG_GROUP_SUMMARY)==0
            &&n.visibility!=Notification.VISIBILITY_SECRET&&Notification.CATEGORY_MESSAGE.equals(n.category);
    }
    static synchronized boolean note(String k,long p){
        if(k==null)return false;
        if(k.equals(key)&&p==posted&&SystemClock.elapsedRealtime()<deadline)return false;
        key=k;posted=p;deadline=SystemClock.elapsedRealtime()+TTL;return true;
    }
    static synchronized void removed(String k){if(k!=null&&k.equals(key))clear();}
    static synchronized void clear(){key=null;posted=0;deadline=0;}
    static synchronized boolean fresh(String k,long p){
        if(SystemClock.elapsedRealtime()>=deadline){clear();return false;}
        return key!=null&&key.equals(k)&&posted==p;
    }
    static String clean(CharSequence input,int max){
        if(input==null)return "";
        String s=input.toString().replaceAll("[\\p{Cc}\\p{Cf}]"," ").trim();
        if(s.length()>max){int end=max;if(Character.isHighSurrogate(s.charAt(end-1)))end--;s=s.substring(0,end);}
        return s;
    }
    static final class Message {
        final String key,pkg,sender,text; final long posted,stamp; final boolean replyable;
        final String fingerprint;
        Message(String k,String p,String s,String t,long at,long stamp,boolean canReply){
            key=k;pkg=p;sender=s;text=t;posted=at;this.stamp=stamp;replyable=canReply;fingerprint=digest(s.length()+":"+s+t);
        }
        private Message(Message m){key=m.key;pkg=m.pkg;sender="";text="";posted=m.posted;stamp=m.stamp;replyable=m.replyable;fingerprint=m.fingerprint;}
        Message reference(){return new Message(this);}
        boolean same(Message other){
            return other!=null&&key.equals(other.key)&&pkg.equals(other.pkg)&&posted==other.posted&&stamp==other.stamp
                &&fingerprint.equals(other.fingerprint);
        }
    }
    static Message parse(StatusBarNotification sbn){
        if(!eligible(sbn))return null;
        Notification n=sbn.getNotification();
        if(n.extras==null)return null;
        String sender=clean(n.extras.getCharSequence(Notification.EXTRA_TITLE),100),text="";
        long stamp=0;
        NotificationCompat.MessagingStyle style=NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n);
        if(style!=null){
            List<NotificationCompat.MessagingStyle.Message> messages=style.getMessages();
            if(messages.isEmpty())return null;
            NotificationCompat.MessagingStyle.Message m=messages.get(messages.size()-1);
            Person person=m.getPerson();
            if(person==null)return null;
            sender=clean(person.getName(),80);
            String chat=clean(style.getConversationTitle(),80);
            if(!chat.isEmpty()&&!chat.equals(sender))sender=clean(chat+" / "+sender,120);
            text=clean(m.getText(),2000);stamp=m.getTimestamp();
        }else text=clean(n.extras.getCharSequence(Notification.EXTRA_TEXT),2000);
        if(sender.isEmpty()||text.isEmpty())return null;
        return new Message(sbn.getKey(),sbn.getPackageName(),sender,text,sbn.getPostTime(),stamp,replyAction(sbn)!=null);
    }
    static Notification.Action replyAction(StatusBarNotification s){
        if(!eligible(s)||s.getNotification().actions==null)return null;
        Notification.Action found=null;
        for(Notification.Action a:s.getNotification().actions){
            if(a==null||a.actionIntent==null)continue;
            int semantic=a.getSemanticAction();
            if(semantic!=Notification.Action.SEMANTIC_ACTION_REPLY&&semantic!=Notification.Action.SEMANTIC_ACTION_NONE)continue;
            PendingIntent pi=a.actionIntent;
            if(!s.getPackageName().equals(pi.getCreatorPackage())||!android.os.Process.myUserHandle().equals(pi.getCreatorUserHandle())
                ||pi.isImmutable()||!pi.isBroadcast())continue;
            RemoteInput[] inputs=a.getRemoteInputs();
            if(inputs==null||inputs.length!=1||!inputs[0].getAllowFreeFormInput())continue;
            if(found!=null)return null;
            found=a;
        }
        return found;
    }
    static Message latest(Context c){
        if(!allowed(c))return null;
        String k;long p;
        synchronized(TelegramInbox.class){k=key;p=posted;if(!fresh(k,p))return null;}
        try{
            Message m=parse(TelegramNotificationListener.live(k));
            return m!=null&&m.posted==p&&fresh(k,p)&&allowed(c)?m:null;
        }catch(RuntimeException e){return null;}
    }
    static String digest(String value){
        try{return java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
    static boolean current(Context c,Message m){
        return m!=null&&allowed(c)&&fresh(m.key,m.posted);
    }
    static Message resolve(Context c,Message expected){
        if(!current(c,expected))return null;
        try{Message m=parse(TelegramNotificationListener.live(expected.key));return expected.same(m)&&current(c,expected)?m:null;}
        catch(RuntimeException e){return null;}
    }
    static boolean send(android.app.Activity a,Message expected,String text){
        if(expected==null||!expected.replyable||text==null||text.trim().isEmpty()
            ||text.length()>TelegramTargets.MAX_DRAFT||!a.hasWindowFocus()||!current(a,expected))return false;
        try{
            StatusBarNotification s=TelegramNotificationListener.live(expected.key);
            Message m=parse(s);
            if(!expected.same(m))return false;
            Notification.Action action=replyAction(s);
            if(action==null||!current(a,expected)||!a.hasWindowFocus())return false;
            Intent fill=new Intent();
            Bundle result=new Bundle();
            RemoteInput[] inputs=action.getRemoteInputs();
            result.putCharSequence(inputs[0].getResultKey(),text.trim());
            RemoteInput.addResultsToIntent(inputs,fill,result);
            RemoteInput.setResultsSource(fill,RemoteInput.SOURCE_FREE_FORM_INPUT);
            if(!current(a,expected)||!a.hasWindowFocus())return false;
            action.actionIntent.send(a,0,fill);
            removed(expected.key);
            return true;
        }catch(PendingIntent.CanceledException|RuntimeException e){return false;}
    }
}
