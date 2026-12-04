package com.desmond.gptwake;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import android.content.Intent;
import static org.junit.Assert.*;
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class CallTargetsTest {
    @Test public void numbersAndDialOnly(){
        assertEquals("+380501234567",CallTargets.normalize("+380 (50) 123-45-67"));
        for(String s:List.of("112","*123#","1234567;1","1234567,2","tel:1234567","+1234567890123456","1234567\n8"))assertFalse(CallTargets.valid(s));
        Intent i=CallTargets.dialIntent("+380501234567");
        assertEquals(Intent.ACTION_DIAL,i.getAction());assertEquals("tel",i.getData().getScheme());
        assertEquals("+380501234567",i.getData().getSchemeSpecificPart());
        assertThrows(IllegalArgumentException.class,()->CallTargets.dialIntent("*123#"));
    }
    @Test public void storedButNotTransferred(){
        var rule=CommandRegistry.make("a","джарвис позвони другу",CommandRegistry.Action.CALL_CONTACT,true,"","+380501234567");
        assertEquals(rule.target,CommandStore.decode(CommandStore.encode(List.of(rule))).get(0).target);
        for(var safe:List.of(CommandTransfer.prepareImport(List.of(rule)),CommandTransfer.prepareExport(List.of(rule)))){
            assertFalse(safe.get(0).enabled);assertEquals("",safe.get(0).target);
        }
        assertThrows(CommandRegistry.Invalid.class,()->CommandRegistry.make("a","джарвис позвони другу",CommandRegistry.Action.CALL_CONTACT,true,"",""));
    }
}
