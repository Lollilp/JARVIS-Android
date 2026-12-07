package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreAliasAccessTest {
    private static final String TIME = "джарвис скажи точное время";
    private static final String DATE = "джарвис подскажи сегодняшнюю дату";
    @Test public void profileLockAndReservationPolicy() {
        Context c = RuntimeEnvironment.getApplication();
        KeyguardManager kg = c.getSystemService(KeyguardManager.class);
        assertNotNull(kg);
        var lock = shadowOf(kg);
        lock.setIsKeyguardLocked(false);
        lock.setIsDeviceLocked(false);
        var prefs = c.getSharedPreferences("custom_commands_v1", Context.MODE_PRIVATE);
        prefs.edit().clear().commit();
        boolean enabled = BuildConfig.CORE_READONLY_ALIASES && !BuildConfig.TELEGRAM_ENABLED;
        assertEquals(enabled, CoreAliasAccess.permitted(c, TIME));
        assertEquals(enabled, CoreAliasAccess.permitted(c, DATE));
        assertFalse(CoreAliasAccess.permitted(c, "джарвис сообщения"));
        for (boolean active : new boolean[]{false, true}) {
            var rule = CommandRegistry.make("t", TIME, CommandRegistry.Action.TIME, active, "");
            prefs.edit().putString("document", CommandStore.encode(List.of(rule))).commit();
            assertFalse(CoreAliasAccess.permitted(c, TIME));
            assertEquals(enabled, CoreAliasAccess.permitted(c, DATE));
        }
        prefs.edit().putString("document", "{broken").commit();
        assertFalse(CoreAliasAccess.permitted(c, TIME));
        prefs.edit().clear().commit();
        lock.setIsKeyguardLocked(true);
        assertFalse(CoreAliasAccess.permitted(c, TIME));
        lock.setIsKeyguardLocked(false);
        lock.setIsDeviceLocked(true);
        assertFalse(CoreAliasAccess.permitted(c, DATE));
    }
}
