package com.desmond.gptwake;

import android.content.*;
import android.os.Build;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;

/** System-granted notification access; discard non-Telegram before inspecting extras. */
public final class TelegramNotificationListener extends NotificationListenerService {
    private static volatile TelegramNotificationListener connected;
    private final BroadcastReceiver screenOff=new BroadcastReceiver(){
        @Override public void onReceive(Context c,Intent i){
            if(Intent.ACTION_SCREEN_OFF.equals(i.getAction())){
                TelegramInbox.clear();TelegramOffer.cancelInbox(c);
            }
        }
    };
    @Override public void onCreate(){
        super.onCreate();
        IntentFilter filter=new IntentFilter(Intent.ACTION_SCREEN_OFF);
        if(Build.VERSION.SDK_INT>=33)registerReceiver(screenOff,filter,Context.RECEIVER_NOT_EXPORTED);
        else registerReceiver(screenOff,filter);
    }
    @Override public void onListenerConnected(){connected=this;TelegramInbox.clear();}
    @Override public void onListenerDisconnected(){
        if(connected==this)connected=null;
        TelegramInbox.clear();TelegramOffer.cancelInbox(this);
    }
    @Override public void onDestroy(){
        if(connected==this)connected=null;
        TelegramInbox.clear();TelegramOffer.cancelInbox(this);
        unregisterReceiver(screenOff);super.onDestroy();
    }
    static StatusBarNotification live(String key){
        TelegramNotificationListener service=connected;
        if(service==null||key==null)return null;
        try{
            StatusBarNotification[] active=service.getActiveNotifications(new String[]{key});
            if(active!=null)for(StatusBarNotification s:active)
                if(s!=null&&key.equals(s.getKey())&&TelegramInbox.telegram(s.getPackageName()))return s;
        }catch(RuntimeException ignored){}
        return null;
    }
    @Override public void onNotificationPosted(StatusBarNotification s){
        if(s==null||!TelegramInbox.telegram(s.getPackageName()))return;
        if(!TelegramInbox.allowed(this)){TelegramInbox.clear();TelegramOffer.cancelInbox(this);return;}
        if(!TelegramInbox.eligible(s)){TelegramInbox.removed(s.getKey());TelegramOffer.invalidateInbox(this);return;}
        boolean fresh=TelegramInbox.note(s.getKey(),s.getPostTime());
        TelegramOffer.invalidateInbox(this);
        if(fresh&&TelegramInbox.announce(this)){
            WakeController c=WakeService.controller();
            if(c!=null)c.telegramArrival();
        }
    }
    @Override public void onNotificationRemoved(StatusBarNotification s){
        if(s!=null&&TelegramInbox.telegram(s.getPackageName())){
            TelegramInbox.removed(s.getKey());TelegramOffer.invalidateInbox(this);
        }
    }
}
