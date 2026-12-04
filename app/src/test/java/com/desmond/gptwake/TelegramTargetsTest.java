package com.desmond.gptwake;
import android.content.Intent;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class TelegramTargetsTest {
    @Test public void restrictedTargetsAndDraft(){
        assertEquals("@example_user",TelegramTargets.normalize("@Example_User"));
        assertEquals("+380501234567",TelegramTargets.normalize("+380 (50) 123-45-67"));
        for(String s:List.of("tg://resolve?domain=example","https://t.me/example","@abc?text=evil","@a/bcd","1234567","@ab","@abc de"))assertFalse(TelegramTargets.valid(s));
        Intent i=TelegramTargets.chatIntent("@example_user","@тест & ? = текст","org.telegram.messenger");
        assertEquals(Intent.ACTION_VIEW,i.getAction());assertEquals("org.telegram.messenger",i.getPackage());
        assertEquals("tg",i.getData().getScheme());assertEquals("resolve",i.getData().getAuthority());
        assertEquals("example_user",i.getData().getQueryParameter("domain"));
        assertEquals(" @тест & ? = текст",i.getData().getQueryParameter("text"));
        assertNull(i.getData().getQueryParameter("start"));
        assertEquals("380501234567",TelegramTargets.chatIntent("+380501234567","","org.telegram.messenger.web").getData().getQueryParameter("phone"));
        assertThrows(IllegalArgumentException.class,()->TelegramTargets.chatIntent("@example_user","test","com.example.other"));
    }
    @Test public void staleDictationCannotActivateCapture(){
        TelegramOffer.completeDictation("stale","private text");
        TelegramOffer.cancelDictation("stale");
        assertNull(TelegramOffer.captureId());
    }
    @Test public void transferRedaction(){
        var rule=CommandRegistry.make("t","джарвис напиши другу",CommandRegistry.Action.TELEGRAM_CHAT,true,"","@example_user");
        assertEquals(rule.target,CommandStore.decode(CommandStore.encode(List.of(rule))).get(0).target);
        for(var safe:List.of(CommandTransfer.prepareImport(List.of(rule)),CommandTransfer.prepareExport(List.of(rule)))){
            assertFalse(safe.get(0).enabled);assertEquals("",safe.get(0).target);
        }
        assertThrows(CommandRegistry.Invalid.class,()->CommandRegistry.make("t","джарвис напиши другу",CommandRegistry.Action.TELEGRAM_CHAT,true,"",""));
    }
}
