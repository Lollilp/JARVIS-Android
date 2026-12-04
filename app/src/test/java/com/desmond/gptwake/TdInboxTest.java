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
    @Test public void safeName(){assertEquals("a b",TdInbox.name("a\nb"));assertEquals("w_430",TdInboxSpeech.key("а"));}
}
