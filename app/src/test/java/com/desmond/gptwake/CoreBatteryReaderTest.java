package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.BatteryManager;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 32)
public class CoreBatteryReaderTest {
    private final Context context = mock(Context.class);
    private final KeyguardManager keyguard = mock(KeyguardManager.class);
    private final BatteryManager battery = mock(BatteryManager.class);

    private void services() {
        when(context.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        when(context.getSystemService(BatteryManager.class)).thenReturn(battery);
    }

    @Test public void readsValidValues() {
        services();
        for (int n : new int[]{0, 1, 21, 63, 99, 100}) {
            when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(n);
            assertEquals(n, CoreBatteryReader.read(context).orElseThrow());
        }
    }

    @Test public void rejectsInvalidValues() {
        services();
        for (int n : new int[]{Integer.MIN_VALUE, -1, 101, Integer.MAX_VALUE}) {
            when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(n);
            assertTrue(CoreBatteryReader.read(context).isEmpty());
        }
    }

    @Test public void failsClosedWhenLocked() {
        services();
        when(keyguard.isKeyguardLocked()).thenReturn(true);
        assertTrue(CoreBatteryReader.read(context).isEmpty());
        verifyNoInteractions(battery);
        when(keyguard.isKeyguardLocked()).thenReturn(false);
        when(keyguard.isDeviceLocked()).thenReturn(true);
        assertTrue(CoreBatteryReader.read(context).isEmpty());
        verifyNoInteractions(battery);
    }

    @Test public void rejectsLockDuringRead() {
        services();
        when(keyguard.isKeyguardLocked()).thenReturn(false, true);
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).thenReturn(63);
        assertTrue(CoreBatteryReader.read(context).isEmpty());
    }

    @Test public void missingServicesAndNullContext() {
        assertTrue(CoreBatteryReader.read(null).isEmpty());
        assertTrue(CoreBatteryReader.read(context).isEmpty());
        when(context.getSystemService(KeyguardManager.class)).thenReturn(keyguard);
        assertTrue(CoreBatteryReader.read(context).isEmpty());
    }

    @Test public void rejectsServiceFailure() {
        services();
        when(battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
                .thenThrow(new SecurityException("test"));
        assertTrue(CoreBatteryReader.read(context).isEmpty());
    }
}
