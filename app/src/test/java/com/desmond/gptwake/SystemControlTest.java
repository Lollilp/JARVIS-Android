package com.desmond.gptwake;
import org.junit.Test;
import static org.junit.Assert.*;
import java.util.List;
public class SystemControlTest {
    @Test public void brightnessTargets(){
        assertEquals(51,SystemControl.target(100,CommandRegistry.Action.BRIGHTNESS_LOW));
        assertEquals(128,SystemControl.target(100,CommandRegistry.Action.BRIGHTNESS_MEDIUM));
        assertEquals(204,SystemControl.target(100,CommandRegistry.Action.BRIGHTNESS_HIGH));
        assertEquals(230,SystemControl.target(220,CommandRegistry.Action.BRIGHTNESS_UP));
        assertEquals(26,SystemControl.target(30,CommandRegistry.Action.BRIGHTNESS_DOWN));
        assertEquals(255,SystemControl.target(255,CommandRegistry.Action.BRIGHTNESS_UP));
    }
    @Test public void appRulesAreTypedAndImportedDisabled(){
        var rule=CommandRegistry.make("app","джарвис открой галерею",CommandRegistry.Action.OPEN_APP,true,"","com.example.gallery");
        assertEquals("com.example.gallery",rule.target);
        var imported=CommandTransfer.prepareImport(List.of(rule)).get(0);
        assertFalse(imported.enabled);assertEquals("",imported.target);
        assertThrows(CommandRegistry.Invalid.class,()->CommandRegistry.make("app","джарвис открой галерею",CommandRegistry.Action.OPEN_APP,true,"",""));
        assertThrows(CommandRegistry.Invalid.class,()->CommandRegistry.make("app","джарвис открой галерею",CommandRegistry.Action.OPEN_APP,true,"","https://example.org"));
        assertThrows(CommandRegistry.Invalid.class,()->CommandRegistry.make("app","джарвис ярче",CommandRegistry.Action.BRIGHTNESS_UP,true,"","com.example.gallery"));
    }
}
