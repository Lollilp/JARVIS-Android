package com.desmond.gptwake;
import org.json.*;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class) @Config(sdk=35)
public class TdInboxTest {
    @Test public void listAndPrivacy()throws Exception{
        JSONObject c=new JSONObject().put("@type","chat").put("id",9).put("type",new JSONObject().put("@type","chatTypePrivate").put("user_id",8)).put("has_protected_content",false).put("message_auto_delete_time",0);
        assertTrue(TdInbox.chatAllowed(c));c.put("has_protected_content",true);assertFalse(TdInbox.chatAllowed(c));
        c.put("has_protected_content",false).put("message_auto_delete_time",10);assertFalse(TdInbox.chatAllowed(c));
        JSONObject main=new JSONObject().put("@type","chatListMain"),archive=new JSONObject().put("@type","chatListArchive");
        JSONArray a=new JSONArray().put(new JSONObject().put("list",main).put("order","0")).put(new JSONObject().put("list",archive).put("order","12"));
        assertEquals(2,TdInbox.positions(a));
    }
    @Test public void regularOtherUserOnly()throws Exception{
        JSONObject u=new JSONObject().put("@type","user").put("id",8).put("have_access",true).put("type",new JSONObject().put("@type","userTypeRegular"));
        assertTrue(TdInbox.userAllowed(u,9));assertFalse(TdInbox.userAllowed(u,8));u.put("type",new JSONObject().put("@type","userTypeBot"));assertFalse(TdInbox.userAllowed(u,9));
    }
    @Test public void equivalentReportsDoNotInterruptAudio(){
        TdInbox.Row r=new TdInbox.Row(7,"Alex",2);
        TdInbox.Snapshot a=new TdInbox.Snapshot(java.util.Collections.singletonList(r),2,true,true,true);
        TdInbox.Snapshot b=new TdInbox.Snapshot(java.util.Collections.singletonList(new TdInbox.Row(7,"Alex",2)),2,true,true,true);
        assertTrue(TdInbox.sameReport(a,b));
        assertFalse(TdInbox.sameReport(a,new TdInbox.Snapshot(java.util.Collections.emptyList(),0,true,true,true)));
        assertFalse(TdInbox.sameReport(a,new TdInbox.Snapshot(b.rows,2,true,false,true)));
    }
    @Test public void speechUsesWholeCountsAndNoLetterFallback(){
        assertEquals("m6",TdInboxSpeech.countKey(6,false));
        assertEquals("c3",TdInboxSpeech.countKey(3,true));
        assertEquals("messages_over",TdInboxSpeech.countKey(101,false));
        assertEquals(TdInboxSpeech.key("александр"),TdInboxSpeech.firstNameKey("Александр Иванов"));
        assertNull(TdInboxSpeech.firstNameKey("A. Иванов"));
        assertNull(TdInboxSpeech.firstNameKey("123"));
    }
    @Test public void safeName(){assertEquals("a b",TdInbox.name("a\nb"));assertEquals("w_430",TdInboxSpeech.key("а"));}
}
