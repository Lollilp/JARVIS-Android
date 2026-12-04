package com.desmond.gptwake;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class TdMessagesTest {
    @Test public void explicitTargets(){
        assertTrue(TdMessages.username("@friend_123"));assertFalse(TdMessages.username("https://t.me/friend"));assertFalse(TdMessages.username("@a/bcd"));
        assertTrue(TdMessages.draft("hello"));assertFalse(TdMessages.draft(" "));assertFalse(TdMessages.draft("a".repeat(1025)));
    }
    @Test public void filterIncoming()throws Exception{
        JSONObject m=new JSONObject("{\"id\":10,\"chat_id\":22,\"is_outgoing\":false,\"has_protected_content\":false,\"content\":{\"@type\":\"messageText\",\"text\":{\"text\":\"hello\"}}}");
        assertEquals("hello",TdMessages.incoming(m,22));assertNull(TdMessages.incoming(m,23));
        m.put("has_protected_content",true);assertNull(TdMessages.incoming(m,22));
        m.put("has_protected_content",false);m.put("is_outgoing",true);assertNull(TdMessages.incoming(m,22));
        m.put("is_outgoing",false);m.put("auto_delete_in",30);assertNull(TdMessages.incoming(m,22));
    }
}
