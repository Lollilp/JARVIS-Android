package com.desmond.gptwake;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import java.util.List;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class CommandStoreTest {
    @Test public void jsonRoundTrip(){
        var r=CommandRegistry.make("stable","джарвис дай свет",CommandRegistry.Action.TORCH_ON,false,"Готово, сэр.");
        var out=CommandStore.decode(CommandStore.encode(List.of(r))).get(0);
        assertEquals(r.id,out.id);assertEquals(r.phrase,out.phrase);assertEquals(r.action,out.action);
        assertEquals(r.reply,out.reply);assertFalse(out.enabled);
    }
    @Test public void v1MigrationAndV2(){
        var old=CommandStore.decode("{\"schemaVersion\":1,\"commands\":[{\"id\":\"x\",\"phrase\":\"джарвис время\",\"actionId\":\"TIME\",\"enabled\":true,\"successReply\":\"\"}]}").get(0);
        assertEquals("",old.target);assertTrue(old.enabled);
        var app=CommandRegistry.make("a","джарвис открой галерею",CommandRegistry.Action.OPEN_APP,true,"","com.example.gallery");
        var round=CommandStore.decode(CommandStore.encode(List.of(app))).get(0);
        assertEquals(app.target,round.target);assertTrue(round.enabled);
    }
    @Test public void invalidData(){
        for(String data:List.of("bad","{\"schemaVersion\":3,\"commands\":[]}","{\"schemaVersion\":1,\"commands\":[{}]}",
                "{\"schemaVersion\":1,\"commands\":[{\"id\":\"a\",\"phrase\":\"джарвис дай свет\",\"actionId\":\"SHELL\",\"enabled\":true,\"successReply\":\"\"}]}"))
            assertThrows(CommandRegistry.Invalid.class,()->CommandStore.decode(data));
    }
}
