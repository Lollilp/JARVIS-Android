package com.desmond.gptwake;
import android.app.Notification;
import android.service.notification.StatusBarNotification;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class TelegramInboxTest {
    private StatusBarNotification item(String pkg,int flags,int visibility){
        Notification n=new Notification();n.flags=flags;n.category=Notification.CATEGORY_MESSAGE;n.visibility=visibility;
        return new StatusBarNotification(pkg,pkg,1,null,10000,0,n,android.os.Process.myUserHandle(),null,1000);
    }
    @Test public void onlyTelegramMessageNotifications(){
        assertTrue(TelegramInbox.eligible(item("org.telegram.messenger",0,Notification.VISIBILITY_PRIVATE)));
        assertFalse(TelegramInbox.eligible(item("other.app",0,Notification.VISIBILITY_PRIVATE)));
        assertFalse(TelegramInbox.eligible(item("org.telegram.messenger",Notification.FLAG_GROUP_SUMMARY,Notification.VISIBILITY_PRIVATE)));
        assertFalse(TelegramInbox.eligible(item("org.telegram.messenger",0,Notification.VISIBILITY_SECRET)));
    }
    @Test public void replacementAndRemovalInvalidate(){
        TelegramInbox.clear();assertTrue(TelegramInbox.note("a",1));assertTrue(TelegramInbox.fresh("a",1));
        assertFalse(TelegramInbox.note("a",1));assertTrue(TelegramInbox.note("b",2));assertFalse(TelegramInbox.fresh("a",1));
        TelegramInbox.removed("b");assertFalse(TelegramInbox.fresh("b",2));
    }
    @Test public void messageIdentityAndSanitization(){
        TelegramInbox.Message a=new TelegramInbox.Message("a","org.telegram.messenger","person","one",1,2,true);
        assertFalse(a.same(new TelegramInbox.Message("a","org.telegram.messenger","person","two",1,2,true)));
        assertEquals("a b",TelegramInbox.clean("a\nb",10));assertEquals("ab",TelegramInbox.clean("abcd",2));
    }
    @Test public void inboxCommandsHaveNoTargetsAndImportsDisarm(){
        var rule=CommandRegistry.make("read","джарвис прочитай сообщение",CommandRegistry.Action.TELEGRAM_READ,true,"","");
        assertFalse(CommandTransfer.prepareImport(java.util.List.of(rule)).get(0).enabled);
        assertThrows(CommandRegistry.Invalid.class,()->CommandRegistry.make("read","джарвис прочитай сообщение",CommandRegistry.Action.TELEGRAM_READ,true,"","@someone"));
    }
}
