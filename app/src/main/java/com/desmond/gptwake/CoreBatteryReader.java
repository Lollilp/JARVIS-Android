package com.desmond.gptwake;

import android.app.KeyguardManager;
import android.content.Context;
import android.os.BatteryManager;
import java.util.OptionalInt;

/** Local read-only battery data. No permission, listener, storage or network.
 *  Caller must independently verify command admission and session before speaking.
 */
final class CoreBatteryReader {
    private CoreBatteryReader() {}

    static OptionalInt read(Context context) {
        if (context == null) return OptionalInt.empty();
        try {
            KeyguardManager keyguard = context.getSystemService(KeyguardManager.class);
            if (keyguard == null || keyguard.isKeyguardLocked() || keyguard.isDeviceLocked()) {
                return OptionalInt.empty();
            }
            BatteryManager battery = context.getSystemService(BatteryManager.class);
            if (battery == null) return OptionalInt.empty();
            int value = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
            if (keyguard.isKeyguardLocked() || keyguard.isDeviceLocked()) {
                return OptionalInt.empty();
            }
            return CoreBatteryStatus.capacity(value);
        } catch (RuntimeException unavailable) {
            return OptionalInt.empty();
        }
    }
}
